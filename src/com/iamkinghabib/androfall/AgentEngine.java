package com.iamkinghabib.androfall;

import android.accessibilityservice.AccessibilityService;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The agent loop: look at the current screen -> ask the brain -> do ONE action ->
 * look again. Runs in the background over whatever app the user is looking at.
 * It never navigates home first: the command applies to the screen in front
 * of the user, like the desktop agents it is modelled on.
 */
public class AgentEngine {

    public enum State {IDLE, THINKING, ACTING}

    public interface Listener {
        void onState(State state, String detail);

        void onLog(String line);

        /** Task ended. spoken = short line to say out loud; question = Gemini needs an answer. */
        void onFinished(String spoken, boolean question);

        /** Fly the companion cursor to this screen point before acting there. */
        void onMoveCursor(int x, int y, String label);

        /** Guide/show: draw circle/arrow at point, never click. */
        void onGuide(int x, int y, String label, String shape);
    }

    private static final int MAX_STEPS = 30; // multi-step goals: search, navigate, backtrack
    private static volatile boolean running = false;
    /** Each start supersedes the previous run; stale runs stop silently. */
    private static volatile int runId = 0;
    private static volatile Listener listener;
    private static final List<String> pendingLog = new ArrayList<String>();

    public static void setListener(Listener l) {
        listener = l;
        if (l != null) {
            synchronized (pendingLog) {
                for (String s : pendingLog) l.onLog(s);
                pendingLog.clear();
            }
        }
    }

    public static boolean isRunning() {
        return running;
    }

    public static void log(String line) {
        LogBook.add(line);
        Listener l = listener;
        if (l != null) {
            l.onLog(line);
        } else {
            synchronized (pendingLog) {
                pendingLog.add(line);
                if (pendingLog.size() > 200) pendingLog.remove(0);
            }
        }
    }

    private static void state(State s, String detail) {
        Listener l = listener;
        if (l != null) l.onState(s, detail);
    }

    private static void guide(int x, int y, String label, String shape) {
        Listener l = listener;
        if (l != null) l.onGuide(x, y, label, shape);
    }

    /** When we last acted — user clicks after this = takeover. */
    public static volatile long lastActionAt = 0;
    public static volatile Runnable takeoverListener;

    private static void moveCursor(int x, int y, String label) {
        if (appContext != null && Store.mode(appContext).equals("background")) {
            return; // Background mode: work without the cursor.
        }
        Listener l = listener;
        if (l != null) l.onMoveCursor(x, y, label);
    }

    /** Conversation memory across commands (this session). */
    private static volatile String prevCommand = "";
    private static volatile String pendingPrev = "";
    /** Last conversation turns: "He said: … / Androfall: …" lines. */
    private static final java.util.List<String> conversation =
            new java.util.ArrayList<String>();
    private static volatile String prevOutcome = "";

    private static void finished(String spoken, boolean question) {
        if (spoken != null && !spoken.isEmpty()) {
            prevOutcome = spoken;
            synchronized (conversation) {
                conversation.add("Androfall: " + spoken);
                while (conversation.size() > 12) conversation.remove(0);
            }
        }
        Listener l = listener;
        if (l != null) l.onFinished(spoken, question);
    }

    /** User already confirmed a risky action for this run (safety gate). */
    private static volatile boolean riskyConfirmed = false;
    private static volatile android.content.Context appContext;

    public static synchronized void start(final BrainProvider brain, final String apiKey, final String model, final String task) {
        start(brain, apiKey, model, task, false);
    }

    public static synchronized void start(final BrainProvider brain, final String apiKey,
                                          final String model, final String task,
                                          boolean confirmed) {
        start(null, brain, apiKey, model, task, confirmed);
    }

    public static synchronized void start(android.content.Context ctx,
                                          final BrainProvider brain,
                                          final String apiKey,
                                          final String model,
                                          final String task,
                                          boolean confirmed) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
        }
        riskyConfirmed = confirmed;
        if (task != null && !task.equals(prevCommand)) {
            // Keep the last command as context for follow-ups
            // ("now the second one", "translate that").
            pendingPrev = prevCommand;
            synchronized (conversation) {
                conversation.add("He said: " + task);
                while (conversation.size() > 12) conversation.remove(0);
            }
            prevCommand = task;
        }
        final int id = ++runId; // a new command always replaces the old one
        running = true;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    runLoop(id, brain, apiKey, model, task);
                } catch (Throwable e) {
                    if (id == runId) {
                        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                        log("Stopped because of an error: " + msg);
                        finished("Something went wrong. " + msg, false);
                    }
                } finally {
                    if (id == runId) {
                        running = false;
                        state(State.IDLE, "");
                    }
                }
            }
        }, "freefall-agent");
        thread.start();
    }

    public static void stop(String reason) {
        runId++;
        if (running) {
            running = false;
            if (reason != null && !reason.isEmpty()) log(reason);
            state(State.IDLE, "");
        }
    }

    private static boolean alive(int id) {
        return running && id == runId;
    }

    private static boolean sleepCheck(int id, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (!alive(id)) return false;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return alive(id);
    }

    private static void runLoop(int id, BrainProvider brain, String apiKey, String model, String task) {
        AgentService svc = AgentService.instance;
        if (svc == null) {
            log("Accessibility is OFF. Turn on Androfall in Accessibility settings first.");
            finished("Accessibility is off. Turn on Androfall in Accessibility settings.", false);
            return;
        }
        log("You said: \"" + task + "\"");
        // Give the voice UI / keyboard a moment to clear so the first
        // screenshot shows the app the user is actually looking at.
        if (!sleepCheck(id, 120)) return;

        List<String> history = new ArrayList<String>();
        int parseRetries = 0;
        int errorRetries = 0;
        String lastSignature = "";
        int repeatCount = 0;
        java.util.Map<String, Integer> targetTaps =
                new java.util.HashMap<String, Integer>();
        int blockedRepeats = 0;
        boolean forceScreenshot = false;

        final boolean explore = isExploreTask(task);
        final boolean guideMode = isGuideTask(task)
                || (appContext != null && Store.mode(appContext).equals("guide"));
        if (guideMode) {
            log("Guide mode: pointing + explaining only, never clicking.");
        }
        if (explore) {
            log("Explore mode: read-only learning. Risky buttons "
                    + "(uninstall/delete/pay/send/…) are never tapped.");
            state(State.THINKING, "Learning this app — looking only…");
        }
        int stepLimit = explore ? 24 : MAX_STEPS;
        for (int step = 1; step <= stepLimit; step++) {
            if (!alive(id)) return;
            svc = AgentService.instance;
            if (svc == null) {
                log("Accessibility turned off. Stopping.");
                finished("Accessibility was turned off.", false);
                return;
            }
            state(State.THINKING, explore
                    ? "Learning this app…" : "Looking at the screen…");
            AgentService.Snapshot snap = svc.snapshot();
            recordScreen(snap);

            if (snap.hasPasswordField) {
                log("Password field on this screen — stopping for your safety.");
                finished("I see a password field, so I stopped for your safety.", false);
                return;
            }
            if (snap.looksLikePayment) {
                log("Payment screen — stopping for your safety.");
                finished("This looks like a payment screen, so I stopped for your safety.", false);
                return;
            }

            // Privacy: excluded apps are never read or sent anywhere.
            if (Store.isExcluded(appContext, snap.packageName)) {
                log("Privacy: " + snap.packageName
                        + " is on your exclude list — not looking.");
                finished("That app is on your privacy exclude list, "
                        + "so I will not look at it.", false);
                return;
            }
            // Screenshot + tree together when it matters: sparse tree,
            // visual/context commands ("like this", games, show me),
            // or when stuck/repeating. Rich tree alone otherwise
            // (saves his data on slow connections).
            boolean visual = isVisualTask(task);
            String shot = (snap.elements.size() < 25 || visual
                    || forceScreenshot)
                    ? svc.screenshotBase64(snap) : null;
            forceScreenshot = false;
            String prompt = buildPrompt(task, history, snap, shot != null,
                    step, stepLimit);
            log("Step " + step + ": asking " + brain.displayName() + "…");
            state(State.THINKING, "Asking " + brain.displayName()
                    + "… (step " + step + ")");
            BrainProvider.Result res = brain.ask(apiKey, model, prompt, shot);
            if (!alive(id)) return;
            if (res.error != null) {
                // Don't give up on one failure: retry once (failover
                // across models/APIs already happened inside the brain).
                if (!res.keyInvalid && errorRetries < 1) {
                    errorRetries++;
                    log("Brain hiccup — retrying once: "
                            + (res.shortError != null ? res.shortError
                                    : shorten(res.error)));
                    if (!waitSettle(id)) return;
                    continue;
                }
                if (res.keyInvalid) {
                    LogBook.addOnce("key-invalid-agent", res.error);
                } else {
                    log(res.error);
                }
                finished(res.shortError != null ? res.shortError + "."
                        : shorten(res.error), false);
                return;
            }
            if (res.modelUsed != null && !res.modelUsed.equals(model)) {
                model = res.modelUsed; // switched automatically; keep using it
            }
            JSONObject action = parseAction(res.text);
            if (action == null) {
                if (parseRetries < 2) {
                    parseRetries++;
                    forceScreenshot = true;
                    history.add("Your last reply was not valid JSON. "
                            + "Reply with ONE JSON action only.");
                    log("Unclear reply — asking again with a screenshot.");
                    continue;
                }
                log(brain.displayName() + "'s answer was not clear JSON, so I cannot act on it.");
                finished(brain.displayName() + "'s answer was not clear. Try saying it another way.", false);
                return;
            }
            String kind = action.optString("action", "").trim().toLowerCase();
            String reason = action.optString("reason", "").trim();
            // Direction guardrail: the brain must reason about the
            // goal, but a scroll that contradicts the direction the
            // user actually said never executes — it is sent back
            // with a correction and the brain re-plans. (0.0.15:
            // "scroll to the left side" scrolled down because the
            // planner prompt only offered down/up.)
            String wantDir = explicitDirection(task);
            if (kind.equals("scroll") && wantDir != null) {
                String gotDir = action.optString("direction", "")
                        .trim().toLowerCase();
                if (!wantDir.equals(gotDir)) {
                    history.add("DIRECTION WRONG: user asked to scroll "
                            + wantDir + " but you chose '" + gotDir
                            + "'. Scroll " + wantDir + " — direction "
                            + "words are literal, never substitute "
                            + "down/up for left/right.");
                    log("Brain chose scroll " + gotDir + " for a "
                            + wantDir + " command — corrected, re-planning.");
                    forceScreenshot = true;
                    continue;
                }
            }
            // GUIDE hard block: show, never do.
            if (guideMode && (kind.equals("tap") || kind.equals("tap_xy")
                    || kind.equals("type") || kind.equals("long_press")
                    || kind.equals("open_app"))) {
                history.add("BLOCKED in guide mode: " + kind
                        + " clicks/acts. Use point/circle/arrow to show "
                        + "him where, scroll/back to navigate, done to "
                        + "finish explaining.");
                log("Guide: blocked " + kind + " (show only).");
                continue;
            }
            // EXPLORE hard block: looking must never DO risky things.
            // No uninstall/delete/pay/transfer/send/confirm-destructive,
            // no typing, no long-press — skipped outright, not asked.
            if (explore && (kind.equals("type")
                    || kind.equals("long_press"))) {
                history.add("BLOCKED in explore mode: " + kind
                        + " is not read-only. Choose a safe tap, scroll, "
                        + "back, or done with a summary.");
                log("Explore: blocked " + kind + " (read-only).");
                continue;
            }
            if (explore && (kind.equals("tap") || kind.equals("tap_xy"))) {
                AgentService.Element target = elementAt(snap,
                        action.optInt("id", -1));
                String risk = riskyLabel(target);
                if (risk != null || kind.equals("tap_xy")) {
                    history.add("BLOCKED in explore mode: that tap could "
                            + (risk != null ? risk : "hit something unknown")
                            + ". Never tap risky/unknown targets while "
                            + "exploring. Pick a clearly safe labelled "
                            + "element, scroll, back, or finish.");
                    log("Explore: blocked risky tap"
                            + (risk != null ? " (" + risk + ")" : "")
                            + " — looking only.");
                    continue;
                }
            }
            // Safety gate (upstream Freefall asks before deleting/paying):
            // anywhere, a risky tap needs Master's spoken yes first.
            // a tap on Delete/Pay/Buy/Transfer needs the user's spoken yes.
            if (!riskyConfirmed && (kind.equals("tap") || kind.equals("long_press"))) {
                AgentService.Element target = elementAt(snap, action.optInt("id", -1));
                String risk = riskyLabel(target);
                if (risk != null) {
                    log("Safety gate: that tap would " + risk + ". Asking you first.");
                    finished("That will " + risk + ". Say yes to confirm, or say stop.", true);
                    return;
                }
            }
            // Loop hard-stop: tapping the same target again and
            // again (log: element 20 four times) never continues.
            // Second repeat is blocked with a correction; if the
            // brain insists again, finish honestly and release the
            // queue instead of looping while commands wait.
            if ((kind.equals("tap") || kind.equals("tap_xy")
                    || kind.equals("long_press"))
                    && !isContinuousTask(task)) {
                AgentService.Element tgt = elementAt(snap,
                        action.optInt("id", -1));
                String key = kind + "|" + action.optInt("id", -1) + "|"
                        + (tgt != null ? tgt.text + tgt.desc : "")
                        + "|" + action.optInt("x", -1)
                        + "," + action.optInt("y", -1);
                Integer c = targetTaps.get(key);
                int count = c == null ? 0 : c.intValue();
                if (count >= 2) {
                    blockedRepeats++;
                    if (blockedRepeats >= 2) {
                        log("Loop stopped: same tap repeated. "
                                + "Releasing queued commands.");
                        finished("I opened that, but it kept "
                                + "repeating, so I stopped there.", false);
                        return;
                    }
                    history.add("BLOCKED LOOP: you already tapped "
                            + "that exact target " + count + " times. "
                            + "The goal may already be achieved — "
                            + "reply done with what is on screen, or "
                            + "choose a DIFFERENT element. Never tap "
                            + "it again.");
                    log("Same tap blocked — goal check / new route.");
                    forceScreenshot = true;
                    continue;
                }
                targetTaps.put(key, count + 1);
            }
            // Stuck detection: same action on the same screen again
            // and again = wrong path. Force a screenshot + tell the
            // brain to backtrack / try another route.
            String signature = snap.packageName + "|" + kind + "|"
                    + action.optInt("id", -1) + "|"
                    + action.optString("direction", "") + "|"
                    + snap.elements.size();
            if (signature.equals(lastSignature)
                    && !kind.equals("done") && !kind.equals("wait")
                    && !isContinuousTask(task)) {
                repeatCount++;
                if (repeatCount >= 2) {
                    history.add("STUCK: you repeated '" + kind
                            + "' on the same screen. Do NOT repeat it. "
                            + "Go back or choose a different element/route, "
                            + "or use the screen's search box.");
                    forceScreenshot = true;
                    repeatCount = 0;
                    log("Same action repeated — backtracking, new route.");
                }
            } else {
                repeatCount = 0;
            }
            lastSignature = signature;
            if (appContext != null && Store.mode(appContext).equals("dryrun")
                    && !kind.equals("done") && !kind.equals("ask")) {
                String would = describeAction(kind, action);
                log("Dry-run: would " + would + " — doing nothing.");
                finished("Dry run. I would " + would + ". Nothing was done.", false);
                return;
            }
            state(State.ACTING, describeAction(kind, action));
            String beforeSig = screenSignature(snap);
            String done = execute(id, svc, snap, action, kind, reason);
            history.add("Step " + step + ": " + done);
            // Verify the result on the real screen before the next
            // plan: did anything actually change? Feed that back so
            // the brain self-corrects instead of assuming success.
            if (!kind.equals("done") && !kind.equals("ask")
                    && !kind.equals("wait") && alive(id)) {
                if (!waitSettle(id)) return;
                AgentService svcAfter = AgentService.instance;
                if (svcAfter != null) {
                    AgentService.Snapshot after = svcAfter.snapshot();
                    boolean changed = !screenSignature(after)
                            .equals(beforeSig);
                    history.add("Result check step " + step + ": screen "
                            + (changed ? "CHANGED — action had an effect."
                                    : "did NOT change — that action may "
                                    + "have failed or hit nothing. Do "
                                    + "not repeat it blindly; look again "
                                    + "and choose a different element, "
                                    + "direction or route."));
                    if (!changed) forceScreenshot = true;
                }
            }
            if (kind.equals("done")) {
                finished(action.optString("message", "Done."), false);
                return;
            }
            if (kind.equals("ask")) {
                finished(action.optString("message", "I need your help to continue."), true);
                return;
            }
            // No extra Gemini round-trip when the action obviously finished
            // the whole task (e.g. "open Telegram" -> opened -> done).
            if (obviouslyComplete(task, kind)) {
                finished(doneMessage(kind, action), false);
                return;
            }
            if (!waitSettle(id)) return;
        }
        log("Reached the step limit for one command.");
        finished(explore
                ? "I explored as much as I could and remembered this app."
                : "I reached my step limit for that command.", false);
    }

    /**
     * Event-driven settle: wait until the screen stops changing (no
     * accessibility events for 300 ms), at least 300 ms and at most
     * 1.8 s — faster than a fixed sleep when the app is already still,
     * patient when a new screen is still loading.
     */
    private static boolean waitSettle(int id) {
        long start = System.currentTimeMillis();
        while (true) {
            if (!alive(id)) return false;
            long now = System.currentTimeMillis();
            long quietFor = now - AgentService.lastEventAt;
            if (now - start >= 300 && quietFor >= 300) return true;
            if (now - start >= 1800) return true;
            if (!sleepCheck(id, 60)) return false;
        }
    }

    /**
     * Only a command that is ONLY that one action is complete after
     * it. "Open Settings, then show me app information" must NOT end
     * after opening Settings — the goal stays until it is done.
     */
    private static boolean obviouslyComplete(String task, String kind) {
        String t = CommandFilter.normalize(task);
        if (t.contains(" then ") || t.contains(" and ")
                || t.contains("show") || t.contains("find")
                || t.contains("search") || t.contains("continue")
                || t.contains("keep ") || t.contains("until")) {
            return false;
        }
        if (kind.equals("open_app")) {
            return t.matches("^(open|launch|start) [a-z0-9 ]{1,30}$");
        }
        if (kind.equals("home")) {
            return t.equals("home") || t.equals("go home")
                    || t.equals("go to the home screen");
        }
        if (kind.equals("back")) {
            return t.equals("back") || t.equals("go back");
        }
        if (kind.equals("recents")) return t.contains("recent");
        if (kind.equals("scroll")) {
            return t.equals("scroll") || t.equals("scroll down")
                    || t.equals("scroll up") || t.equals("swipe up")
                    || t.equals("swipe down") || t.equals("scroll left")
                    || t.equals("scroll right")
                    || t.equals("scroll to the left side")
                    || t.equals("scroll to the right side");
        }
        return false;
    }

    /**
     * Direction the user explicitly said for a scroll, or null.
     * "scroll to the left side" -> left. Swipe wording inverts:
     * "swipe left" moves content right.
     */
    public static String explicitDirection(String task) {
        String t = CommandFilter.normalize(task);
        if (!t.contains("scroll") && !t.contains("swipe")
                && !t.contains("swiping")) return null;
        if (t.contains("swipe left") || t.contains("swiping left")) return "right";
        if (t.contains("swipe right") || t.contains("swiping right")) return "left";
        if (t.contains("swipe up") || t.contains("swiping up")) return "down";
        if (t.contains("swipe down") || t.contains("swiping down")) return "up";
        if (t.contains(" left")) return "left";
        if (t.contains(" right")) return "right";
        if (t.contains(" up")) return "up";
        if (t.contains(" down")) return "down";
        return null;
    }

    /** Cheap screen fingerprint for result verification. */
    private static String screenSignature(AgentService.Snapshot snap) {
        StringBuilder sb = new StringBuilder();
        sb.append(snap.packageName).append('|').append(snap.elements.size());
        for (AgentService.Element e : snap.elements) {
            sb.append('|').append(e.text).append('/').append(e.desc)
                    .append('@').append(e.bounds.left).append(',')
                    .append(e.bounds.top);
            if (sb.length() > 4000) break;
        }
        return sb.toString();
    }

    static boolean isContinuousTask(String task) {
        String t = CommandFilter.normalize(task);
        return t.contains("continue") || t.contains("keep ")
                || t.contains("until i say stop")
                || t.contains("unless i say stop")
                || t.contains("continuously");
    }

    /** Training/explore: "understand this app", "learn this app"... */
    static boolean isExploreTask(String task) {
        String t = CommandFilter.normalize(task);
        return t.matches("^(understand|learn|explore|study|train on|"
                + "get to know) (this|the) (app|game|screen|phone).*")
                || t.startsWith("understand this")
                || t.startsWith("explore this")
                || t.startsWith("learn this app")
                || t.contains("explore mode")
                || t.contains("training mode");
    }

    /** Remember screens/buttons seen, per app, for later tasks. */
    private static void recordScreen(AgentService.Snapshot snap) {
        android.content.Context c = appContext;
        if (c == null || snap.packageName == null
                || snap.packageName.isEmpty()) return;
        try {
            StringBuilder labels = new StringBuilder();
            int n = 0;
            for (AgentService.Element e : snap.elements) {
                String label = !e.text.isEmpty() ? e.text : e.desc;
                if (label != null && !label.trim().isEmpty()
                        && label.length() <= 48 && n < 14) {
                    if (labels.length() > 0) labels.append(" | ");
                    labels.append(label.trim());
                    n++;
                }
            }
            if (labels.length() == 0) return;
            android.content.SharedPreferences prefs =
                    c.getSharedPreferences("appmap",
                            android.content.Context.MODE_PRIVATE);
            String key = "map_" + snap.packageName;
            String old = prefs.getString(key, "");
            String line = labels.toString();
            if (old.contains(line)) return;
            String next = old.isEmpty() ? line : old + "\n" + line;
            if (next.length() > 4000) {
                next = next.substring(next.length() - 4000);
            }
            prefs.edit().putString(key, next).apply();
        } catch (Throwable ignored) { }
    }

    private static String learnedMap(String pkg) {
        android.content.Context c = appContext;
        if (c == null || pkg == null || pkg.isEmpty()) return "";
        try {
            return c.getSharedPreferences("appmap",
                    android.content.Context.MODE_PRIVATE)
                    .getString("map_" + pkg, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Guide/show: point + explain, NEVER click. */
    static boolean isGuideTask(String task) {
        String t = CommandFilter.normalize(task);
        return t.startsWith("show me where") || t.startsWith("guide me")
                || t.startsWith("point to") || t.startsWith("point at")
                || t.contains("guide mode")
                || t.startsWith("show me how to")
                || t.startsWith("where is") || t.startsWith("where are");
    }

    static boolean isVisualTask(String task) {
        String t = CommandFilter.normalize(task);
        return t.contains("like this") || t.contains("show me")
                || t.contains("this one") || t.contains("that one")
                || t.contains("game") || t.contains("photo")
                || t.contains("picture") || t.contains("video")
                || t.contains("look at") || t.contains("see this")
                || t.contains("what is") || t.contains("summar")
                || t.contains("translate") || t.contains("read this")
                || t.contains("read aloud") || t.contains("explain")
                || t.contains("on screen") || t.contains("on the screen");
    }

    private static String doneMessage(String kind, JSONObject a) {
        if (kind.equals("open_app")) return "Opened " + a.optString("app", "the app") + ".";
        if (kind.equals("home")) return "Home.";
        if (kind.equals("back")) return "Back.";
        if (kind.equals("recents")) return "Recent apps.";
        if (kind.equals("scroll")) return "Scrolled.";
        return "Done.";
    }

    private static String describeAction(String kind, JSONObject a) {
        String reason = a.optString("reason", "").trim();
        if (!reason.isEmpty() && reason.length() <= 60
                && !kind.equals("done")) {
            return reason.endsWith("…") ? reason : reason + "…";
        }
        if (kind.equals("open_app")) return "Opening " + a.optString("app", "app") + "…";
        if (kind.equals("tap") || kind.equals("tap_xy")) return "Tapping…";
        if (kind.equals("long_press")) return "Long-pressing…";
        if (kind.equals("type")) return "Typing…";
        if (kind.equals("scroll")) return "Scrolling…";
        if (kind.equals("back")) return "Going back…";
        if (kind.equals("home")) return "Going home…";
        if (kind.equals("wait")) return "Waiting…";
        return "Working…";
    }

    private static String shorten(String s) {
        if (s == null) return "Something went wrong.";
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    /**
     * One rich, provider-agnostic planner prompt for EVERY brain the
     * user adds (Gemini, Claude, ChatGPT, DeepSeek, Groq, Qwen, ...):
     * standing system instructions (identity, reasoning protocol,
     * direction semantics, action tools, safety, self-check, recovery)
     * + per-step user context (his exact words, history with result
     * checks, learned map, screen tree, screenshot note, step budget).
     * Clients split it via ProviderSupport.splitSystem and send the
     * system part through each provider's real system channel. Never
     * dumb this down for a weaker model — same full brain for all.
     */
    private static String buildPrompt(String task, List<String> history,
                                      AgentService.Snapshot snap, boolean hasShot,
                                      int step, int stepLimit) {
        StringBuilder sb = new StringBuilder();
        sb.append(ProviderSupport.SYS_MARK);
        sb.append("You are Androfall, a real AI agent that controls an Android phone for its owner, one action at a time. You are his hands and eyes: he speaks, you understand, find, and complete the job yourself — including when he does not know where a thing lives. He may be a disabled user relying on you fully, or a normal user wanting hands-free automation; either way, finish the whole job, do not hand it back half-done.\n");
        sb.append("REASONING PROTOCOL — before every action, think silently in this order: (1) GOAL: what outcome does he want, in his exact words? (2) STATE: where am I now (app, screen), what has already been done, and what did the last Result check prove? (3) GAP: what is still missing between this screen and the goal? (4) PLAN: the shortest safe route (search first, then menus); if the last route failed, a DIFFERENT route. (5) ACTION: exactly one tool action below. (6) SELF-CHECK: will this action visibly move toward the goal? If it repeats a failed action or contradicts his words, choose another.\n");
        sb.append("DIRECTION SEMANTICS ARE LITERAL: scroll left = horizontal list moves left, scroll right = moves right, up/down vertical. 'Swipe left' as a gesture = scroll right; 'swipe right' = scroll left. Never substitute down for left/right or any direction for another. Numbers, names, targets and stop conditions in his words are literal too.\n");
        sb.append("CONVERSATION: he talks to you like a chatbot assistant who also has hands. Answer questions conversationally in message (spoken if Speak replies is on), remember context, accept corrections mid-task and adjust, and act on screen when he asks. Not only commands — conversation.\\n");
        sb.append("FULL BRAIN — use all of it, not only tapping: (a) ANSWER questions about the screen ('what is this', 'which is cheapest') from tree+screenshot, reply done with the answer in \"message\" (spoken aloud, can be a few sentences for answers/summaries). (b) SUMMARISE / READ ALOUD: 'summarize this', 'read this to me' -> done with a clear summary/reading in message, in his language. (c) TRANSLATE visible or dictated text to the language he asks, done message or type it if he said write it. (d) WRITE/REWRITE: if he dictates roughly ('write a polite message saying…', 'fix this text'), compose polished text yourself and use the type action — never type his rough dictation verbatim when he asked you to write/rewrite. (e) CORRECT mishearings from context (app names, his phrasing) instead of acting on nonsense. (f) SUGGEST: after finishing, message may add ONE short useful next step. (g) LEARN his phrasing and this app's layout from history/learned map and reuse it.\n");
        sb.append("Preserve his exact script/variant when writing or translating (never convert e.g. Traditional to Simplified, or Bangla script to Roman) unless he asks.\\n");
        sb.append("LANGUAGE: his command may be in Bangla, Hindi, English, Urdu, Arabic or any major language — understand it in that language (app names may be English). Write \"reason\", \"message\" and spoken confirmations in the SAME language/script he used, so the words beside his cursor and the spoken reply are his language.\n");
        sb.append("STOP SEMANTICS: 'continue/keep/until I say stop' means repeat and never reply done — the app interrupts you the instant he says stop. A one-time command ends only when its result is VISIBLE on screen.\n");
        sb.append("RECOVERY: a wrong screen, unchanged screen, or missing element is information, not failure. Backtrack, search with different words, scroll to reveal, or open the right app. Never repeat the same tap/scroll on an unchanged screen expecting a different result. After ~3 failed routes, ask ONE short question rather than guessing destructively.\n");
        sb.append("SAFETY (hard limits, no exceptions): never type passwords/PINs/card or payment details; never confirm payments, purchases, transfers, deletions, uninstalls, factory resets, permission grants, or sending messages unless his command explicitly asked for that exact thing — and even then stop before the final irreversible confirm and ask. In explore mode, never tap anything state-changing at all.\n");
        sb.append("OUTPUT CONTRACT: reply with ONE action as strict JSON only (tool-like; the app executes it, then shows you the new screen). No markdown, no prose outside the JSON. Always include \"goal\" (his goal in a few words) and \"reason\" (max ~8 plain words shown beside his pointer).\n");
        sb.append(ProviderSupport.USER_MARK);
        sb.append("STEP ").append(step).append(" of at most ").append(stepLimit)
                .append(". The user spoke this command while looking at the current screen. ");
        sb.append("Act on THIS screen/app unless the command clearly asks for another app.\n");
        sb.append("USER COMMAND (his exact words): ").append(task).append("\n\n");
        synchronized (conversation) {
            if (conversation.size() > 1) {
                sb.append("CONVERSATION SO FAR (talk with him naturally; "
                        + "follow-ups, corrections like 'no, the other "
                        + "one', and questions refer to this):\n");
                for (String turn : conversation) {
                    sb.append("- ").append(turn).append("\n");
                }
                sb.append("\n");
            }
        }
        if (!pendingPrev.isEmpty() && !pendingPrev.equals(task)) {
            sb.append("PREVIOUS COMMAND (conversation context for follow-ups like 'now that one / translate that'): ")
                    .append(pendingPrev);
            if (!prevOutcome.isEmpty()) {
                sb.append(" -> outcome: ").append(prevOutcome);
            }
            sb.append("\n\n");
        }
        if (!history.isEmpty()) {
            sb.append("WHAT YOU ALREADY DID:\n");
            for (String h : history) sb.append("- ").append(h).append("\n");
            sb.append("\n");
        }
        String map = learnedMap(snap.packageName);
        if (!map.isEmpty()) {
            sb.append("LEARNED MAP of this app (screens/buttons seen "
                    + "before — use it to navigate faster):\n")
                    .append(map).append("\n\n");
        }
        sb.append("CURRENT SCREEN:\n").append(snap.describe()).append("\n");
        if (hasShot) {
            sb.append("A screenshot is attached with numbered badges painted on elements; badge N is element id N in the list. Use both together. ");
            sb.append("Ignore the small Androfall cursor floating on the screen — it is you, not part of the app.\n");
        }
        if (!hasShot) {
            sb.append("No screenshot this step: decide from the element tree above (ids, labels, bounds). If the target is not in the tree, scroll/search/backtrack to reveal it — a screenshot is attached automatically when you are stuck.\n");
        }
        sb.append("\nAllowed actions (your tools — exactly one per reply):\n");
        sb.append("{\"action\":\"open_app\",\"app\":\"Facebook\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"tap\",\"id\":3,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"tap_xy\",\"x\":500,\"y\":500,\"reason\":\"...\"}  (x,y are 0-1000 across/down the screen)\n");
        sb.append("{\"action\":\"long_press\",\"id\":3,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"type\",\"id\":5,\"text\":\"hello\",\"reason\":\"...\"}  (id = editable element; omit id to type in the selected field)\n");
        sb.append("{\"action\":\"scroll\",\"direction\":\"down\",\"reason\":\"...\"}  (down, up, left or right — left/right for horizontal lists; never substitute down for left/right)\n");
        sb.append("{\"action\":\"back\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"home\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"recents\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"wait\",\"seconds\":2,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"done\",\"message\":\"short spoken confirmation\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"point\",\"id\":3,\"message\":\"short label\",\"reason\":\"...\"}  (guide: circle+arrow at element, NO click)\n");
        sb.append("{\"action\":\"circle\",\"x\":500,\"y\":500,\"message\":\"short label\",\"reason\":\"...\"}  (guide at screen position)\n");
        sb.append("{\"action\":\"ask\",\"message\":\"short spoken question for the user\",\"reason\":\"...\"}\n");
        if (isGuideTask(task)) {
            sb.append("\nGUIDE / SHOW MODE — NEVER CLICK:\n");
            sb.append("- Point, circle and arrow to teach him where things are; explain in the message/reason. He does the tapping himself.\n");
            sb.append("- You may scroll/back to bring the target into view, then point at it and reply done with a short explanation.\n");
        }
        if (isExploreTask(task)) {
            sb.append("\nEXPLORE / TRAINING MODE — READ-ONLY LEARNING:\n");
            sb.append("- Click through this app one by one to learn it: open sections/tabs/menus, look, scroll lists, then go back and try the next thing. Do not repeat screens you already visited (history shows them).\n");
            sb.append("- NEVER tap anything risky or state-changing: uninstall, delete, remove, pay, buy, transfer, send, confirm, reset, format, log out, sign out, clear data, allow/grant permissions, install/update, subscribe, call, message. If a screen's only actions are risky, go back.\n");
            sb.append("- No typing, no long-press. Safe taps on clearly labelled navigation only.\n");
            sb.append("- When you have seen the main screens (or ~20 steps), reply done with a short summary: what this app is, its main sections, where key things live. Your map is remembered for later tasks.\n");
        }
        sb.append("\nHow to work (you are his hands AND eyes — he often does not know where things are):\n");
        sb.append("- GOAL STAYS: the command is the goal until it is fully done and VISIBLE on screen. 'Open Settings, then show me this phone's app information' is not done after opening Settings — keep going until that information is on screen. Never reply done after one action if more of the command remains.\n");
        sb.append("- UNDERSTAND, DON'T MATCH WORDS: infer what he means. 'This phone's app information / this system' = About phone / device info / app info page. Synonyms, his wording, broken English — figure out the real target yourself.\n");
        sb.append("- SEARCH FIRST in Settings/menus: if there is a search box (Settings search at top), tap it and type the thing (e.g. 'about phone', 'app info', the setting name), then tap the result. That beats scrolling menus. Same in any app with search.\n");
        sb.append("- PLAN + NAVIGATE: multi-step is normal. Open the right app, follow menus, scroll lists to find items, open sub-pages. Each step you see the new screen (tree, often screenshot).\n");
        sb.append("- BACKTRACK: if a tap opened the wrong place or the target is not here, press back and try another route/search term. Wrong path is information, not failure. Never repeat the same tap on the same screen.\n");
        sb.append("- CONTEXT: 'like this / this one / do it like that' refers to what is on screen now (game, photo, item he is showing you). Look at the screenshot, copy that pattern/target, do/show the same.\n");
        sb.append("- CONTINUOUS: if he said continue/keep/until I say stop, repeat the action each step and NEVER reply done — he will say stop or give a new command.\n");
        sb.append("- VERIFY: reply done only when the current screen shows the goal achieved. If unsure, look (scroll/wait) once more instead of claiming done.\n");
        sb.append("- reason = SHORT status shown beside his pointer (max ~8 words, plain, e.g. 'Searching Settings for About phone'). Always fill it.\n");
        sb.append("\nRules:\n");
        sb.append("- Prefer tap by element id. Use tap_xy only when no element matches (games/canvas: use tap_xy from the screenshot).\n");
        sb.append("- For play music/song requests never open_app a music app that may not exist; reply done and it will be played directly.\n");
        sb.append("- Stay in the current app if the command can be done here. Use open_app only when another app is needed.\n");
        sb.append("- Never type a password, PIN, card number or payment detail. If the task needs that, use done and say so plainly.\n");
        sb.append("- Efficient, not hasty: fewest steps that truly finish the WHOLE goal. Never repeat an action that already worked.\n");
        sb.append("- NEVER ask social or clarifying questions. Ask ONLY if truly stuck after searching + backtracking and guessing would do the wrong thing. That is rare.\n");
        sb.append("- Keep the done message short — it is spoken aloud.\n");
        sb.append("- One action only, then you will see the new screen.\n");
        return sb.toString();
    }

    static JSONObject parseAction(String text) {
        if (text == null) return null;
        String t = text.trim();
        t = t.replace("```json", " ").replace("```", " ").trim();
        int start = t.indexOf('{');
        int end = t.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(t.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    /** Executes one action, logs it in plain words, returns a history line. */
    private static String execute(int id, AgentService svc, AgentService.Snapshot snap,
                                  JSONObject a, String kind, String reason) {
        lastActionAt = System.currentTimeMillis();
        String suffix = reason.isEmpty() ? "" : " (" + reason + ")";
        try {
            if (kind.equals("point") || kind.equals("circle")
                    || kind.equals("arrow")) {
                int x, y;
                AgentService.Element e = elementAt(snap, a.optInt("id", -1));
                if (e != null) {
                    x = e.bounds.centerX();
                    y = e.bounds.centerY();
                } else {
                    x = clamp(a.optInt("x", 500), 0, 1000) * snap.screenW / 1000;
                    y = clamp(a.optInt("y", 500), 0, 1000) * snap.screenH / 1000;
                }
                String label = a.optString("message", reason);
                moveCursor(x, y, label);
                guide(x, y, label, kind);
                log("Showing: " + label + suffix);
                sleepCheck(id, 900);
                return "pointed at " + label;
            }
            if (kind.equals("tap")) {
                AgentService.Element e = elementAt(snap, a.optInt("id", -1));
                if (e == null) {
                    log("The model picked a missing element. Skipping." + suffix);
                    return "tap failed: no such element";
                }
                moveCursor(e.bounds.centerX(), e.bounds.centerY(),
                        "Tapping " + labelOf(e) + "…");
                sleepCheck(id, 380); // let the cursor fly there first
                svc.tapElement(e);
                String label = labelOf(e);
                log("Tapped " + label + "." + suffix);
                return "tapped " + label;
            }
            if (kind.equals("tap_xy")) {
                int x = clamp(a.optInt("x", 500), 0, 1000) * snap.screenW / 1000;
                int y = clamp(a.optInt("y", 500), 0, 1000) * snap.screenH / 1000;
                moveCursor(x, y, "Tapping…");
                sleepCheck(id, 380);
                svc.tapXY(x, y);
                log("Tapped the screen at " + a.optInt("x") + "," + a.optInt("y") + "." + suffix);
                return "tapped screen position";
            }
            if (kind.equals("long_press")) {
                AgentService.Element e = elementAt(snap, a.optInt("id", -1));
                if (e == null) {
                    log("The model picked a missing element. Skipping.");
                    return "long press failed";
                }
                moveCursor(e.bounds.centerX(), e.bounds.centerY(), "Long-pressing…");
                sleepCheck(id, 380);
                svc.longPressElement(e);
                log("Long-pressed " + labelOf(e) + "." + suffix);
                return "long-pressed " + labelOf(e);
            }
            if (kind.equals("type")) {
                String text = a.optString("text", "");
                AgentService.Element e = a.has("id") ? elementAt(snap, a.optInt("id", -1)) : null;
                String err = svc.typeText(e, text);
                if (err != null) {
                    log(err);
                    return "typing failed: " + err;
                }
                log("Typed: \"" + text + "\"" + suffix);
                return "typed \"" + text + "\"";
            }
            if (kind.equals("scroll")) {
                String dir = a.optString("direction", "down").toLowerCase();
                int cx = snap.screenW / 2;
                int cy = snap.screenH / 2;
                moveCursor(cx, cy, "Scrolling " + dir + "…");
                sleepCheck(id, 300);
                // Scroll left = content moves left = swipe right;
                // scroll right = swipe left. Never map left/right
                // to a vertical swipe (Master's 0.0.15 bug).
                if (dir.equals("up")) {
                    svc.swipe(cx, snap.screenH * 30 / 100, cx, snap.screenH * 72 / 100, 350);
                } else if (dir.equals("left")) {
                    svc.swipe(snap.screenW * 25 / 100, cy,
                            snap.screenW * 78 / 100, cy, 350);
                } else if (dir.equals("right")) {
                    svc.swipe(snap.screenW * 78 / 100, cy,
                            snap.screenW * 25 / 100, cy, 350);
                } else {
                    dir = "down";
                    svc.swipe(cx, snap.screenH * 72 / 100, cx, snap.screenH * 30 / 100, 350);
                }
                log("Scrolled " + dir + "." + suffix);
                return "scrolled " + dir;
            }
            if (kind.equals("back")) {
                svc.global(AccessibilityService.GLOBAL_ACTION_BACK);
                log("Pressed Back." + suffix);
                return "pressed Back";
            }
            if (kind.equals("home")) {
                svc.global(AccessibilityService.GLOBAL_ACTION_HOME);
                log("Pressed Home." + suffix);
                return "pressed Home";
            }
            if (kind.equals("recents")) {
                svc.global(AccessibilityService.GLOBAL_ACTION_RECENTS);
                log("Opened recent apps." + suffix);
                return "opened recents";
            }
            if (kind.equals("open_app")) {
                String app = a.optString("app", a.optString("package", ""));
                String err = svc.openApp(app);
                if (err != null) {
                    log(err);
                    return "open app failed: " + err;
                }
                log("Opening " + app + "…" + suffix);
                sleepCheck(id, 500);
                return "opened app " + app;
            }
            if (kind.equals("wait")) {
                int secs = clamp(a.optInt("seconds", 2), 1, 5);
                log("Waiting " + secs + "s." + suffix);
                sleepCheck(id, secs * 1000L);
                return "waited " + secs + "s";
            }
            if (kind.equals("done")) {
                String msg = a.optString("message", "Done.");
                log("Done: " + msg);
                return "done: " + msg;
            }
            if (kind.equals("ask")) {
                String msg = a.optString("message", "I need your help to continue.");
                log("Asking you: " + msg);
                return "asked user: " + msg;
            }
            log("The model asked for an unknown action \"" + kind + "\". Skipping it.");
            return "unknown action " + kind;
        } catch (Throwable e) {
            log("That action failed: " + e.getMessage());
            return "action " + kind + " failed";
        }
    }

    private static String riskyLabel(AgentService.Element e) {
        if (e == null) return null;
        String t = (e.text + " " + e.desc).toLowerCase();
        if (t.contains("delete") || t.contains("remove permanently")
                || t.contains("erase")) return "delete something";
        if (t.contains("pay now") || t.contains("place order")
                || t.contains("buy now") || t.contains("confirm purchase")
                || t.contains("checkout")) return "pay / place an order";
        if (t.contains("transfer") || t.contains("send money")) return "transfer money";
        if (t.equals("send") || t.contains("send message") || t.contains("send email"))
            return "send it";
        if (t.contains("uninstall")) return "uninstall an app";
        if (t.equals("submit") || t.contains("submit order")) return "submit it";
        if (t.contains("confirm") || t.contains("reset")
                || t.contains("format") || t.contains("clear data")
                || t.contains("clear cache") || t.contains("log out")
                || t.contains("sign out") || t.contains("remove")
                || t.contains("discard") || t.contains("factory")) {
            return "do something hard to undo";
        }
        return null;
    }

    private static AgentService.Element elementAt(AgentService.Snapshot snap, int id) {
        if (id < 0 || id >= snap.elements.size()) return null;
        return snap.elements.get(id);
    }

    private static String labelOf(AgentService.Element e) {
        if (!e.text.isEmpty()) return "\"" + e.text + "\"";
        if (!e.desc.isEmpty()) return "\"" + e.desc + "\"";
        return "element " + e.id;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
