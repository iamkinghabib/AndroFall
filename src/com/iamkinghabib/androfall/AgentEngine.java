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
    }

    private static final int MAX_STEPS = 12;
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

    private static void moveCursor(int x, int y, String label) {
        Listener l = listener;
        if (l != null) l.onMoveCursor(x, y, label);
    }

    private static void finished(String spoken, boolean question) {
        Listener l = listener;
        if (l != null) l.onFinished(spoken, question);
    }

    /** User already confirmed a risky action for this run (safety gate). */
    private static volatile boolean riskyConfirmed = false;

    public static synchronized void start(final BrainProvider brain, final String apiKey, final String model, final String task) {
        start(brain, apiKey, model, task, false);
    }

    public static synchronized void start(final BrainProvider brain, final String apiKey,
                                          final String model, final String task,
                                          boolean confirmed) {
        riskyConfirmed = confirmed;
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

        for (int step = 1; step <= MAX_STEPS; step++) {
            if (!alive(id)) return;
            svc = AgentService.instance;
            if (svc == null) {
                log("Accessibility turned off. Stopping.");
                finished("Accessibility was turned off.", false);
                return;
            }
            state(State.THINKING, "Looking at the screen…");
            AgentService.Snapshot snap = svc.snapshot();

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

            // Slow 4G: the element list is usually enough. Only upload a
            // screenshot when accessibility gives us almost nothing.
            String shot = snap.elements.size() < 10 ? svc.screenshotBase64(snap) : null;
            if (shot == null && snap.elements.size() >= 10) {
                log("Using the element list only (no screenshot upload — saves data).");
            }
            String prompt = buildPrompt(task, history, snap, shot != null);
            log("Step " + step + ": asking " + brain.displayName() + "…");
            state(State.THINKING, "Asking " + brain.displayName()
                    + "… (step " + step + ")");
            BrainProvider.Result res = brain.ask(apiKey, model, prompt, shot);
            if (!alive(id)) return;
            if (res.error != null) {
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
                log(brain.displayName() + "'s answer was not clear JSON, so I cannot act on it.");
                finished(brain.displayName() + "'s answer was not clear. Try saying it another way.", false);
                return;
            }
            String kind = action.optString("action", "").trim().toLowerCase();
            String reason = action.optString("reason", "").trim();
            // Safety gate (upstream Freefall asks before deleting/paying):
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
            state(State.ACTING, describeAction(kind, action));
            String done = execute(id, svc, snap, action, kind, reason);
            history.add("Step " + step + ": " + done);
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
        log("Reached the " + MAX_STEPS + "-step limit for one command.");
        finished("I reached my step limit for that command.", false);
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

    private static boolean obviouslyComplete(String task, String kind) {
        String t = CommandFilter.normalize(task);
        if (kind.equals("open_app")) {
            return t.startsWith("open ") || t.startsWith("launch ") || t.startsWith("start ");
        }
        if (kind.equals("home")) return t.contains("home");
        if (kind.equals("back")) return t.contains("back");
        if (kind.equals("recents")) return t.contains("recent");
        if (kind.equals("scroll")) return t.startsWith("scroll") || t.startsWith("swipe");
        return false;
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

    private static String buildPrompt(String task, List<String> history,
                                      AgentService.Snapshot snap, boolean hasShot) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are Androfall, an agent that controls an Android phone for the user, one action at a time.\n");
        sb.append("The user spoke this command while looking at the current screen. ");
        sb.append("Act on THIS screen/app unless the command clearly asks for another app.\n");
        sb.append("USER COMMAND: ").append(task).append("\n\n");
        if (!history.isEmpty()) {
            sb.append("WHAT YOU ALREADY DID:\n");
            for (String h : history) sb.append("- ").append(h).append("\n");
            sb.append("\n");
        }
        sb.append("CURRENT SCREEN:\n").append(snap.describe()).append("\n");
        if (hasShot) {
            sb.append("A screenshot is attached with numbered badges painted on elements; badge N is element id N in the list. Use both together. ");
            sb.append("Ignore the small Androfall cursor floating on the screen — it is you, not part of the app.\n");
        }
        sb.append("\nReply with ONE action as strict JSON only. No markdown, no extra words.\n");
        sb.append("Allowed actions:\n");
        sb.append("{\"action\":\"open_app\",\"app\":\"Facebook\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"tap\",\"id\":3,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"tap_xy\",\"x\":500,\"y\":500,\"reason\":\"...\"}  (x,y are 0-1000 across/down the screen)\n");
        sb.append("{\"action\":\"long_press\",\"id\":3,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"type\",\"id\":5,\"text\":\"hello\",\"reason\":\"...\"}  (id = editable element; omit id to type in the selected field)\n");
        sb.append("{\"action\":\"scroll\",\"direction\":\"down\",\"reason\":\"...\"}  (down or up)\n");
        sb.append("{\"action\":\"back\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"home\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"recents\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"wait\",\"seconds\":2,\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"done\",\"message\":\"short spoken confirmation\",\"reason\":\"...\"}\n");
        sb.append("{\"action\":\"ask\",\"message\":\"short spoken question for the user\",\"reason\":\"...\"}\n");
        sb.append("\nRules:\n");
        sb.append("- Prefer tap by element id. Use tap_xy only when no element matches.\n");
        sb.append("- For play music/song requests never open_app a music app that may not exist; reply done and it will be played directly.\n");
        sb.append("- Stay in the current app if the command can be done here. Use open_app only when another app is needed.\n");
        sb.append("- Never type a password, PIN, card number or payment detail. If the task needs that, use done and say so plainly.\n");
        sb.append("- Finish in as FEW steps as possible. If the screen already shows the task is done, reply done immediately — never repeat an action that already worked (e.g. pressing Home twice).\n");
        sb.append("- NEVER ask social or clarifying questions. Not 'are you okay', not 'what would you like to play'. If the command cannot be done on this phone, reply done with a short plain reason.\n");
        sb.append("- Use ask ONLY when a real command is missing a target you cannot infer from the screen and guessing would do the wrong thing. That is rare.\n");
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
        String suffix = reason.isEmpty() ? "" : " (" + reason + ")";
        try {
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
                moveCursor(cx, snap.screenH / 2, "Scrolling " + dir + "…");
                sleepCheck(id, 300);
                if (dir.equals("up")) {
                    svc.swipe(cx, snap.screenH * 30 / 100, cx, snap.screenH * 72 / 100, 350);
                } else {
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
