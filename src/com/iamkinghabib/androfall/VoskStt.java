package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * On-device speech recognition (Vosk, Apache-2.0; the larger
 * en-us-0.22-lgraph model bundled in the APK — size is no constraint,
 * hearing Master's accent right is). This is the primary ears: partial
 * words appear beside the cursor instantly with zero network.
 *
 * Two recognizers share the one model:
 *  - a GRAMMAR recognizer constrained to command phrases + every
 *    installed app name, so "open <app>" can only hear a real app;
 *  - a FREE recognizer for everything else (screen tasks, dictation).
 * Grammar words win when they form a command; free words are the
 * fallback transcript. Gemini transcription then verifies non-trivial
 * commands (see OverlayService) — the pair together, not either alone.
 */
public final class VoskStt {

    public static final class Result {
        public final String text;
        /** Mean word confidence 0..1, or -1 when unknown. */
        public final double confidence;
        /** True when the text came from the grammar recognizer. */
        public final boolean grammar;

        Result(String text, double confidence, boolean grammar) {
            this.text = text;
            this.confidence = confidence;
            this.grammar = grammar;
        }
    }

    private static final String ASSET_DIR = "model-en";
    private static final String MARKER = ".unpacked-v2-lgraph";

    /** Command phrases the grammar recognizer is allowed to hear. */
    private static final String[] COMMAND_PHRASES = {
            "home", "home screen", "go home", "go to home",
            "go to the home screen", "go back to the home screen",
            "back to the home screen", "take me home", "press home",
            "back", "go back", "press back", "take me back",
            "recents", "recent apps", "show recents", "open recents",
            "show recent apps", "open recent apps",
            // App drawer phrases, so the grammar hears "drawer" right
            // instead of collapsing it to the Drive app name.
            "app drawer", "the app drawer", "go to the app drawer",
            "go to app drawer", "open the app drawer", "open app drawer",
            "show the app drawer", "show app drawer", "take me to the app drawer",
            "all apps", "show all apps", "open all apps",
            "open drive", "open google drive",
            "scroll down", "scroll up", "scroll", "swipe up", "swipe down",
            "scroll left", "scroll right", "scroll to the left side",
            "scroll to the right side", "swipe left", "swipe right",
            "page down", "page up", "again", "a little more", "more",
            "keep scrolling", "continue",
            "stop", "stop listening", "pause listening", "stop freefall",
            "pause freefall", "be quiet", "stop it", "cancel",
            "close freefall", "quit freefall", "exit freefall",
            "turn on the flashlight", "turn off the flashlight",
            "turn on flashlight", "turn off flashlight",
            "flashlight on", "flashlight off", "torch on", "torch off",
            "volume up", "volume down", "turn volume up", "turn volume down",
            "increase volume", "decrease volume", "louder", "quieter",
            "mute", "unmute", "mute volume", "unmute volume",
            "yes", "confirm", "do it", "yes do it", "no",
            // Open-ended tails: verb is constrained, the rest is free.
            "play [unk]", "search [unk]", "type [unk]", "tap [unk]",
            "click [unk]", "press [unk]", "open [unk]", "close [unk]",
            "call [unk]", "message [unk]", "send [unk]", "find [unk]",
            "show [unk]", "turn on [unk]", "turn off [unk]",
            "go to [unk]", "scroll to [unk]",
            "[unk]",
    };

    private final Context context;
    private volatile Model model;
    private volatile Recognizer freeRecognizer;
    private volatile Recognizer grammarRecognizer;
    private volatile boolean failed = false;
    private String lastPartial = "";

    public VoskStt(Context context) {
        this.context = context.getApplicationContext();
    }

    private static VoskStt shared;

    /** One model in memory, pre-warmed from MainActivity so it is
     *  ready by the time Start is pressed (first-run unpack is slow;
     *  speaking before ready used to lose the command entirely). */
    public static synchronized VoskStt get(Context c) {
        if (shared == null) shared = new VoskStt(c);
        return shared;
    }

    public boolean isReady() {
        return freeRecognizer != null;
    }

    public boolean isFailed() {
        return failed;
    }

    /**
     * Unpack the bundled model (first run) and load it, off the UI
     * thread. appPhrases are "open <installed app>" grammar phrases so
     * the grammar recognizer can only hear apps that exist.
     */
    public void initAsync(final List<String> appPhrases) {
        if (freeRecognizer != null || failed) return;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(context.getFilesDir(), ASSET_DIR);
                    if (!new File(dir, MARKER).exists()) {
                        unpackAssets(ASSET_DIR, dir);
                        OutputStream os = new FileOutputStream(new File(dir, MARKER));
                        os.write(1);
                        os.close();
                    }
                    model = new Model(dir.getAbsolutePath());
                    Recognizer free = new Recognizer(model, 16000.0f);
                    free.setWords(true);
                    freeRecognizer = free;
                    try {
                        Recognizer grammar = new Recognizer(model, 16000.0f,
                                grammarJson(appPhrases));
                        grammar.setWords(true);
                        grammarRecognizer = grammar;
                    } catch (Throwable e) {
                        // Grammar is an accuracy boost, not a requirement:
                        // free recognition alone still works.
                        LogBook.addOnce("vosk-grammar",
                                "Command grammar unavailable (" + e.getMessage()
                                        + "); using free on-device recognition.");
                    }
                    LogBook.add("On-device speech ready (Vosk lgraph English, "
                            + "offline, command grammar on).");
                } catch (Throwable e) {
                    failed = true;
                    LogBook.add("On-device speech unavailable ("
                            + e.getMessage() + "); using Gemini transcription.");
                }
            }
        }, "freefall-vosk-init");
        t.setDaemon(true);
        t.start();
    }

    static String grammarJson(List<String> appPhrases) {
        LinkedHashSet<String> phrases = new LinkedHashSet<String>();
        for (String p : COMMAND_PHRASES) phrases.add(p);
        if (appPhrases != null) phrases.addAll(appPhrases);
        JSONArray arr = new JSONArray();
        for (String p : phrases) arr.put(p);
        return arr.toString();
    }

    private void unpackAssets(String assetPath, File outDir) throws Exception {
        AssetManager am = context.getAssets();
        String[] children = am.list(assetPath);
        if (children == null || children.length == 0) {
            File parent = outDir.getParentFile();
            if (parent != null) parent.mkdirs();
            InputStream in = am.open(assetPath);
            OutputStream out = new FileOutputStream(outDir);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
            return;
        }
        outDir.mkdirs();
        for (String child : children) {
            unpackAssets(assetPath + "/" + child, new File(outDir, child));
        }
    }

    public synchronized void begin() {
        lastPartial = "";
        resetQuietly(freeRecognizer);
        resetQuietly(grammarRecognizer);
    }

    private static void resetQuietly(Recognizer r) {
        if (r != null) {
            try {
                r.reset();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Feed one PCM frame (16 kHz mono) to both recognizers. Returns the
     * new partial transcript when it changed, else null. Grammar words
     * win when they are forming a command — they are the constrained,
     * accent-resistant hearing.
     */
    public synchronized String feed(byte[] pcm) {
        if (pcm == null || pcm.length == 0) return null;
        String grammarPartial = feedOne(grammarRecognizer, pcm);
        String freePartial = feedOne(freeRecognizer, pcm);
        String partial = pickPartial(grammarPartial, freePartial);
        if (partial != null && !partial.isEmpty() && !partial.equals(lastPartial)) {
            lastPartial = partial;
            return partial;
        }
        return null;
    }

    private static String feedOne(Recognizer r, byte[] pcm) {
        if (r == null) return null;
        try {
            r.acceptWaveForm(pcm, pcm.length);
            JSONObject json = new JSONObject(r.getPartialResult());
            String partial = json.optString("partial", "").trim();
            return partial.isEmpty() ? null : partial;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String pickPartial(String grammar, String free) {
        if (grammar != null && !grammar.contains("[unk]")
                && CommandFilter.classify(grammar).kind != CommandFilter.Kind.IGNORE) {
            return grammar;
        }
        if (free != null) return free;
        return grammar;
    }

    /**
     * Final transcript for the utterance. A grammar result that forms a
     * command wins; otherwise the free transcript stands. Confidence is
     * the mean word confidence of whichever recognizer won.
     */
    public synchronized Result finish() {
        Result grammar = finalOf(grammarRecognizer, true);
        Result free = finalOf(freeRecognizer, false);
        lastPartial = "";
        if (!grammar.text.isEmpty() && !grammar.text.contains("[unk]")
                && CommandFilter.classify(grammar.text).kind
                != CommandFilter.Kind.IGNORE) {
            return grammar;
        }
        if (!free.text.isEmpty()) return free;
        return grammar;
    }

    private static Result finalOf(Recognizer r, boolean grammar) {
        if (r == null) return new Result("", -1, grammar);
        try {
            JSONObject json = new JSONObject(r.getFinalResult());
            String text = json.optString("text", "").trim();
            double conf = -1;
            JSONArray words = json.optJSONArray("result");
            if (words != null && words.length() > 0) {
                double sum = 0;
                int n = 0;
                for (int i = 0; i < words.length(); i++) {
                    JSONObject w = words.optJSONObject(i);
                    if (w != null && w.has("conf")) {
                        sum += w.optDouble("conf", 0);
                        n++;
                    }
                }
                if (n > 0) conf = sum / n;
            }
            return new Result(text, conf, grammar);
        } catch (Throwable e) {
            return new Result("", -1, grammar);
        }
    }

    /** App grammar phrases for the installed apps (see AppMatcher). */
    public static List<String> appPhrases(Context c) {
        List<String> phrases = new ArrayList<String>();
        try {
            phrases.addAll(AppMatcher.grammarAppPhrases(InstalledApps.list(c)));
        } catch (Exception ignored) {
        }
        return phrases;
    }
}
