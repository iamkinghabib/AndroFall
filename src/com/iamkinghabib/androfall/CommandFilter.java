package com.iamkinghabib.androfall;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Decides what a heard utterance is before anything acts on it.
 *
 * Androfall is always listening, so it hears coughs, filler words and
 * background talk. Those are NOT commands: they are ignored silently and
 * listening continues — no questions, no Gemini round-trip. Only a clear
 * device command acts. Simple commands (home, back, open an app, scroll…)
 * are recognised here too so they can run instantly on the phone.
 */
public final class CommandFilter {

    public enum Kind {
        IGNORE,       // not a command — stay silent, keep listening
        HOME, BACK, RECENTS, APP_DRAWER, SCROLL_UP, SCROLL_DOWN,
        SCROLL_LEFT, SCROLL_RIGHT,
        OPEN_APP,     // argument = app name
        PLAY_MUSIC,   // argument = artist/song to play
        OPEN_SEARCH,  // argument = target\tquery (youtube/google/web, instant)
        FLASHLIGHT,   // argument = on/off
        VOLUME,       // argument = up/down/mute/unmute
        TYPE_TEXT,    // argument = text to type in the focused field
        REPEAT,       // "again" / "a little more" after a scroll
        CONTINUOUS_SCROLL, // argument = down/up/"" (keep last) — repeats until stop
        STOP_ACTION,  // "stop" — stops a continuous action, else pauses
        CURSOR_SPEED, // argument = faster/slower
        STOP_LISTENING, CLOSE,
        LIVE_TRANSLATE, // "live translate this page" — read aloud translated
        GEMINI        // real command that needs screen understanding
    }

    public static final class Verdict {
        public final Kind kind;
        public final String argument;

        Verdict(Kind kind, String argument) {
            this.kind = kind;
            this.argument = argument;
        }
    }

    private static final Set<String> FILLER = new HashSet<String>(Arrays.asList(
            "listening", "cough", "coughing", "sneeze", "sneezing", "laugh", "laughing",
            "hmm", "hm", "uh", "um", "umm", "uhh", "ah", "oh", "ooh", "wow", "hey", "hi",
            "hello", "okay", "ok", "yes", "yeah", "yep", "no", "nope", "thanks", "thank",
            "please", "wait", "what", "why", "how", "when", "where", "who", "really",
            "right", "sure", "fine", "good", "great", "nice", "play", "music", "song",
            "stop", "go", "come", "look", "see", "listen", "talk", "speaking", "testing",
            "test", "check", "checking", "nothing", "something", "anything", "it", "that",
            "this", "there", "here", "now", "then", "again", "more", "one", "two"));

    /** First words that make an utterance a device command. */
    private static final Set<String> COMMAND_VERBS = new HashSet<String>(Arrays.asList(
            "open", "launch", "start", "close", "tap", "click", "press", "scroll", "swipe",
            "type", "write", "send", "search", "find", "show", "go", "turn", "switch",
            "play", "pause", "resume", "stop", "call", "message", "text", "delete",
            "remove", "add", "create", "set", "change", "increase", "decrease", "raise",
            "lower", "zoom", "rotate", "share", "download", "install", "uninstall",
            "read", "check", "look", "bring", "take", "put", "move", "drag", "hold",
            "like", "follow", "subscribe", "reply", "forward", "save", "copy", "paste",
            "select", "choose", "pick", "enter", "exit", "leave", "return", "navigate",
            "dial", "ring", "mute", "unmute", "lock", "unlock", "restart", "refresh",
            "reload", "expand", "collapse", "minimize", "maximize", "pin", "unpin",
            "archive", "block", "unblock", "report", "edit", "rename", "upload",
            "understand", "learn", "explore", "study", "train", "keep", "continue",
            // Spanish/French/German/Portuguese/Turkish/Indonesian/Malay/
            // Italian/Dutch/Polish/Vietnamese command verbs (brain STT).
            "abre", "abrir", "busca", "buscar", "desplaza", "para", "detente",
            "ouvre", "ouvrir", "cherche", "arr\u00eate", "d\u00e9file",
            "\u00f6ffne", "\u00f6ffnen", "suche", "stopp", "anhalten",
            "abra", "procura", "pare", "a\u00e7", "ara", "dur", "kayd\u0131r",
            "buka", "cari", "berhenti", "gulir", "apri", "cerca", "fermati",
            "openen", "zoek", "otw\u00f3rz", "szukaj", "m\u1edf", "d\u1eebng"));

    /** Non-English function words: background TV/game speech, not a command. */
    private static final Set<String> FOREIGN = new HashSet<String>(Arrays.asList(
            "der", "die", "das", "und", "ist", "nicht", "ich", "wlan", "offnen",
            "gira", "llave", "los", "las", "una", "uno", "por", "para", "con",
            "gracias", "hola", "bonjour", "merci", "oui", "non", "les", "des",
            "est", "dans", "sur", "avec", "pour", "que", "qui", "ein", "eine",
            "mit", "auf", "den", "von", "zu", "im", "am", "el", "la", "de",
            "en", "y", "a", "o", "e", "il", "lo", "che", "di", "un", "per"));

    /** Phone things "turn on/off" can legitimately mean. */
    private static final Set<String> PHONE_TOGGLES = new HashSet<String>(Arrays.asList(
            "flashlight", "torch", "wifi", "bluetooth", "airplane", "hotspot",
            "data", "brightness", "volume", "sound", "silent", "vibration",
            "rotation", "location", "nfc", "screen", "display", "dark",
            "disturb", "notifications", "alarm", "camera", "microphone"));

    /** Words that mean "open ..." is a sentence about content on screen,
     *  not "open <app>": determiners/ordinals/prepositions inside the
     *  phrase ("open the fourth photo in December") must route to the
     *  screen agent, never launch an app named by a noun in the sentence. */
    private static final Set<String> OPEN_SENTENCE_WORDS = new HashSet<String>(Arrays.asList(
            "the", "a", "an", "this", "that", "these", "those", "my", "your",
            "first", "second", "third", "fourth", "fifth", "sixth", "seventh",
            "eighth", "ninth", "tenth", "eleventh", "twelfth", "last", "next",
            "in", "on", "at", "from", "for", "with", "inside", "under",
            "one", "two", "three", "four", "five", "six", "seven", "eight",
            "nine", "ten", "eleven", "twelve", "photo", "photos", "picture",
            "pictures", "video", "videos", "message", "messages", "chat",
            "file", "files", "document", "documents", "link", "page",
            "january", "february", "march", "april", "may", "june", "july",
            "august", "september", "october", "november", "december"));

    /** Trailing words that mean he has not finished the sentence yet. */
    private static final Set<String> INCOMPLETE_TAIL = new HashSet<String>(Arrays.asList(
            "the", "a", "an", "this", "that", "these", "those", "my", "your",
            "in", "on", "at", "from", "for", "with", "to", "of", "and", "or",
            "then", "into", "inside", "under", "over", "by", "about",
            "first", "second", "third", "fourth", "fifth", "sixth", "seventh",
            "eighth", "ninth", "tenth", "last", "next",
            "one", "two", "three", "four", "five", "six", "seven", "eight",
            "nine", "ten", "eleven", "twelve", "twenty", "thirty",
            "january", "february", "march", "april", "may", "june", "july",
            "august", "september", "october", "november", "december"));

    private CommandFilter() {
    }

    /**
     * True when the words so far look like an unfinished sentence, so
     * endpointing must wait longer instead of cutting him off mid-thought:
     * ends in an article/preposition/ordinal/number/month, or is an
     * "open the <ordinal> ..." content sentence still being spoken.
     */
    public static boolean looksIncomplete(String heard) {
        String t = normalize(heard);
        if (t.isEmpty()) return false;
        String[] w = t.split(" ");
        if (INCOMPLETE_TAIL.contains(w[w.length - 1])) return true;
        // "open the fourth photo in the ..." — content sentence; give
        // him room to finish even between phrases.
        if ((w[0].equals("open") || w[0].equals("show") || w[0].equals("tap")
                || w[0].equals("click")) && w.length >= 3
                && (w[1].equals("the") || w[1].equals("a") || w[1].equals("my"))) {
            return true;
        }
        return false;
    }

    public static String normalize(String s) {
        if (s == null) return "";
        String t = s.toLowerCase().trim();
        t = t.replaceAll("[\"“”'’]", " ");
        t = t.replaceAll("[^\\p{L}\\p{M}\\p{N} ]", " "); // keep Bangla/Hindi/Urdu/Arabic script
        t = t.replaceAll("\\s+", " ").trim();
        // Strip a leading wake/politeness prefix.
        t = t.replaceFirst("^(hey |okay |ok |please |freefall )+", "");
        t = t.replaceFirst("^(can you|could you|would you|will you) ", "");
        t = t.replaceFirst("^please ", "");
        // Accent/recognizer spellings of well-known apps, heard as two
        // words or sound-alikes — canonicalise before classifying.
        t = t.replace("face book", "facebook")
                .replace("whats app", "whatsapp")
                .replace("tele gram", "telegram")
                .replace("you tube", "youtube")
                .replace("insta gram", "instagram")
                .replace("tik tok", "tiktok")
                .replace("clash of clan ", "clash of clans ")
                .replaceAll("clash of clan$", "clash of clans");
        return t.trim();
    }

    private static Verdict v(Kind k) {
        return new Verdict(k, "");
    }

    public static Verdict classify(String heard) {
        String t = normalize(heard);
        if (t.isEmpty()) return v(Kind.IGNORE);
        String[] words = t.split(" ");

        // --- instant local commands (exact or near-exact phrases) ---
        if (t.equals("home") || t.equals("home screen") || t.equals("go home")
                || t.equals("go to home") || t.equals("go to the home screen")
                || t.equals("go back to home screen") || t.equals("go back to the home screen")
                || t.equals("back to home screen") || t.equals("back to the home screen")
                || t.equals("to the home screen") || t.equals("take me home")
                || t.equals("press home")) {
            return v(Kind.HOME);
        }
        if (t.equals("back") || t.equals("go back") || t.equals("press back")
                || t.equals("take me back")) {
            return v(Kind.BACK);
        }
        // App drawer is its own instant command — never the Drive app.
        // "drawer" is misheard as drive/draw/droor with Master's accent,
        // so drawer-context variants win; Drive only opens on a clear
        // "open Drive / open Google Drive" (handled as OPEN_APP below).
        if (isAppDrawer(t)) {
            return v(Kind.APP_DRAWER);
        }
        if (t.equals("recents") || t.equals("recent apps") || t.equals("show recents")
                || t.equals("open recents") || t.equals("show recent apps")
                || t.equals("open recent apps")) {
            return v(Kind.RECENTS);
        }
        if (t.equals("scroll down") || t.equals("scroll") || t.equals("swipe up")
                || t.equals("page down")) {
            return v(Kind.SCROLL_DOWN);
        }
        if (t.equals("scroll up") || t.equals("swipe down") || t.equals("page up")) {
            return v(Kind.SCROLL_UP);
        }
        // Horizontal: "scroll to the left side" must scroll LEFT
        // locally — it used to fall through to the planner, whose
        // scroll only knew down/up, so it scrolled down instead.
        // Scroll left = content moves left = finger swipes right
        // (same convention as scroll down = swipe up).
        if (t.equals("scroll left") || t.equals("scroll to the left")
                || t.equals("scroll to left") || t.equals("scroll left side")
                || t.equals("scroll to the left side")
                || t.equals("scroll to left side")
                || t.equals("swipe right") || t.equals("page left")) {
            return v(Kind.SCROLL_LEFT);
        }
        if (t.equals("scroll right") || t.equals("scroll to the right")
                || t.equals("scroll to right") || t.equals("scroll right side")
                || t.equals("scroll to the right side")
                || t.equals("scroll to right side")
                || t.equals("swipe left") || t.equals("page right")) {
            return v(Kind.SCROLL_RIGHT);
        }
        // Continuous scrolling: "continue scrolling unless I say stop"
        // must keep scrolling — not one scroll then done. Checked
        // before stop/repeat so the "stop" inside the sentence is
        // part of the instruction, not a stop command.
        {
            String dir = continuousScrollDir(t);
            if (dir != null) return new Verdict(Kind.CONTINUOUS_SCROLL, dir);
        }
        // Bangla / Hindi / Urdu / Arabic instant commands (brain STT
        // transcript, spoken script). Stop first — it must land fast.
        if (t.equals("\u09a5\u09be\u09ae\u09cb") || t.equals("\u09a5\u09be\u09ae\u09c1\u09a8")
                || t.equals("\u09ac\u09a8\u09cd\u09a7 \u0995\u09b0\u09cb")
                || t.equals("\u09ac\u09a8\u09cd\u09a7 \u0995\u09b0\u09c1\u09a8")
                || t.equals("\u0930\u0941\u0915\u094b") || t.equals("\u0930\u094b\u0915 \u0926\u094b")
                || t.equals("\u092c\u0902\u0926 \u0915\u0930\u094b")
                || t.equals("\u0631\u06a9\u0648") || t.equals("\u0631\u0648\u06a9 \u062f\u0648")
                || t.equals("\u0628\u0646\u062f \u06a9\u0631\u0648")
                || t.equals("\u0642\u0641") || t.equals("\u062a\u0648\u0642\u0641")) {
            return v(Kind.STOP_ACTION);
        }
        if (t.equals("\u09a8\u09bf\u099a\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2")
                || t.equals("\u09a8\u09bf\u099a\u09c7 \u09af\u09be\u0993")
                || t.equals("\u0928\u0940\u091a\u0947 \u0938\u094d\u0915\u094d\u0930\u0949\u0932")
                || t.equals("\u0928\u0940\u091a\u0947 \u091c\u093e\u0913")
                || t.equals("\u0646\u06cc\u0686\u06d2 \u0627\u0633\u06a9\u0631\u0648\u0644")
                || t.equals("\u0644\u0623\u0633\u0641\u0644")) {
            return v(Kind.SCROLL_DOWN);
        }
        if (t.equals("\u0989\u09aa\u09b0\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2")
                || t.equals("\u0989\u09aa\u09b0\u09c7 \u09af\u09be\u0993")
                || t.equals("\u090a\u092a\u0930 \u0938\u094d\u0915\u094d\u0930\u0949\u0932")
                || t.equals("\u090a\u092a\u0930 \u091c\u093e\u0913")
                || t.equals("\u0627\u0648\u067e\u0631 \u0627\u0633\u06a9\u0631\u0648\u0644")
                || t.equals("\u0644\u0623\u0639\u0644\u0649")) {
            return v(Kind.SCROLL_UP);
        }
        if (t.equals("\u09ac\u09be\u09ae\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2")
                || t.equals("\u09ac\u09be\u09ae \u09a6\u09bf\u0995\u09c7")
                || t.equals("\u092c\u093e\u090f\u0902 \u0938\u094d\u0915\u094d\u0930\u0949\u0932")
                || t.equals("\u0628\u0627\u0626\u06cc\u06ba \u0627\u0633\u06a9\u0631\u0648\u0644")
                || t.equals("\u064a\u0633\u0627\u0631")) {
            return v(Kind.SCROLL_LEFT);
        }
        if (t.equals("\u09a1\u09be\u09a8\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2")
                || t.equals("\u09a1\u09be\u09a8 \u09a6\u09bf\u0995\u09c7")
                || t.equals("\u0926\u093e\u090f\u0902 \u0938\u094d\u0915\u094d\u0930\u0949\u0932")
                || t.equals("\u062f\u0627\u0626\u06cc\u06ba \u0627\u0633\u06a9\u0631\u0648\u0644")
                || t.equals("\u064a\u0645\u064a\u0646")) {
            return v(Kind.SCROLL_RIGHT);
        }
        if (t.equals("\u09b9\u09cb\u09ae\u09c7 \u09af\u09be\u0993")
                || t.equals("\u0918\u0930 \u091c\u093e\u0913")
                || t.equals("\u06af\u06be\u0631 \u062c\u0627\u0624")) {
            return v(Kind.HOME);
        }
        if (t.equals("\u09aa\u09bf\u099b\u09a8\u09c7 \u09af\u09be\u0993")
                || t.equals("\u092a\u0940\u091b\u0947 \u091c\u093e\u0913")
                || t.equals("\u067e\u06cc\u0686\u06be\u06d2 \u062c\u0627\u0624")) {
            return v(Kind.BACK);
        }
        // Mixed Bangla/Hindi (Roman) + English, as Master actually
        // speaks: "Facebook open karo", "facebook kholo", "thamo".
        // These were IGNORED before ("Facebook open karo" in his log).
        if (t.equals("thamo") || t.equals("thamen") || t.equals("ruko")
                || t.equals("band karo") || t.equals("band koro")
                || t.equals("bondho koro") || t.equals("bondho karo")
                || t.equals("bas karo") || t.equals("ar na")
                || t.equals("hobe na")) {
            return v(Kind.STOP_ACTION);
        }
        if (t.equals("niche scroll") || t.equals("niche jao")
                || t.equals("neeche scroll") || t.equals("neeche jao")) {
            return v(Kind.SCROLL_DOWN);
        }
        if (t.equals("upore scroll") || t.equals("upore jao")
                || t.equals("upar scroll") || t.equals("upar jao")) {
            return v(Kind.SCROLL_UP);
        }
        if (t.equals("home jao") || t.equals("bari jao")
                || t.equals("ghar jao")) {
            return v(Kind.HOME);
        }
        if (t.equals("pichone jao") || t.equals("peeche jao")
                || t.equals("back jao")) {
            return v(Kind.BACK);
        }
        {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "^(?:open|kholo|khol|chalu karo|chalu koro) (.+?)(?: karo| koro| do| dao)?$")
                    .matcher(t.contains(" and ") || t.contains(" then ")
                            ? "" : t);
            if (m.matches()) {
                String app = m.group(1).trim()
                        .replaceFirst("^(the|app) ", "").trim();
                boolean sentence = app.split(" ").length > 3;
                for (String w : app.split(" ")) {
                    if (OPEN_SENTENCE_WORDS.contains(w)
                            && !(app.split(" ").length == 1
                            && (w.equals("photos") || w.equals("photo")))) {
                        sentence = true;
                    }
                    if (w.equals("notification")
                            || w.equals("notifications")) sentence = true;
                }
                if (!sentence && !app.isEmpty() && !FILLER.contains(app)
                        && !app.equals("karo") && !app.equals("koro")) {
                    return new Verdict(Kind.OPEN_APP, app);
                }
                if (sentence) return v(Kind.GEMINI);
            }
            m = java.util.regex.Pattern.compile(
                    "^(.+?) (?:open|kholo|khol)(?: karo| koro| do| dao)?$")
                    .matcher(t);
            if (m.matches()) {
                String app = m.group(1).trim()
                        .replaceFirst("^(the|app) ", "").trim();
                boolean sentence = app.split(" ").length > 3
                        || looksRomanBanglaHindi(app);
                for (String w : app.split(" ")) {
                    if (OPEN_SENTENCE_WORDS.contains(w)
                            || w.equals("notification")
                            || w.equals("notifications")) sentence = true;
                }
                if (!sentence && !app.isEmpty() && !FILLER.contains(app)) {
                    return new Verdict(Kind.OPEN_APP, app);
                }
                if (sentence) return v(Kind.GEMINI);
            }
            // Roman Bangla/Hindi sentence commands go to the brain,
            // never ignored: "prothom notification ta kholo" etc.
            if (looksRomanBanglaHindi(t)) return v(Kind.GEMINI);
        }
        // Stop synonyms — not only exact "stop".
        if (t.equals("stop") || t.equals("cancel") || t.equals("stop it now")
                || t.equals("stop scrolling") || t.equals("stop scroll")
                || t.equals("not anymore") || t.equals("no more")
                || t.equals("enough") || t.equals("thats enough")
                || t.equals("that s enough") || t.equals("that s it")
                || t.equals("that is enough") || t.equals("thats it")
                || t.equals("stop now") || t.equals("quit scrolling")
                || t.equals("stop doing that") || t.equals("dont do that")
                || t.equals("do not do that") || t.equals("para")
                || t.equals("detente") || t.equals("arr\u00eate")
                || t.equals("stopp") || t.equals("pare") || t.equals("dur")
                || t.equals("berhenti") || t.equals("fermati")) {
            return v(Kind.STOP_ACTION);
        }
        if (t.equals("stop everything") || t.equals("cancel everything")
                || t.equals("stop all")) {
            return v(Kind.STOP_LISTENING);
        }
        if (t.equals("cursor faster") || t.equals("faster cursor")
                || t.equals("make cursor faster")) {
            return new Verdict(Kind.CURSOR_SPEED, "faster");
        }
        if (t.equals("cursor slower") || t.equals("slower cursor")
                || t.equals("make cursor slower")) {
            return new Verdict(Kind.CURSOR_SPEED, "slower");
        }
        if (t.equals("again") || t.equals("a little more") || t.equals("more")
                || t.equals("continue")) {
            return v(Kind.REPEAT);
        }
        if (t.startsWith("type ") && t.length() > 5) {
            // Keep the user's own words/case for the typed text.
            String original = heard.trim();
            int sp = original.indexOf(' ');
            String text = sp > 0 ? original.substring(sp + 1).trim() : t.substring(5);
            if (!text.isEmpty()) return new Verdict(Kind.TYPE_TEXT, text);
        }
        if (t.equals("stop listening") || t.equals("pause listening")
                || t.equals("stop freefall") || t.equals("pause freefall")
                || t.equals("be quiet") || t.equals("stop it")) {
            return v(Kind.STOP_LISTENING);
        }
        if (t.equals("close freefall") || t.equals("quit freefall")
                || t.equals("exit freefall") || t.equals("turn off freefall")) {
            return v(Kind.CLOSE);
        }
        if (words[0].equals("play") && words.length >= 2) {
            String what = t.substring(4).trim()
                    .replaceFirst("^(the )?(song|music|track) ", "")
                    .replaceFirst("^music by ", "").trim();
            if (!what.isEmpty() && !FILLER.contains(what)) {
                // Keep his own words/case for the search.
                String original = heard.trim();
                int sp = original.indexOf(' ');
                String arg = sp > 0 ? original.substring(sp + 1).trim() : what;
                arg = arg.replaceAll("[.!?]+$", "").trim();
                if (!arg.isEmpty()) return new Verdict(Kind.PLAY_MUSIC, arg);
            }
            return v(Kind.IGNORE);
        }
        // Instant deep-link search (Tier-0 router): never waits on Gemini.
        {
            java.util.regex.Matcher m;
            m = java.util.regex.Pattern.compile(
                    "^(?:open|launch|start) (youtube|google|chrome|browser) and search (?:for )?(.+)$")
                    .matcher(t);
            if (m.matches()) return new Verdict(Kind.OPEN_SEARCH,
                    m.group(1) + "\t" + m.group(2).trim());
            m = java.util.regex.Pattern.compile(
                    "^search (?:for )?(.+?) on (youtube|google)$").matcher(t);
            if (m.matches()) return new Verdict(Kind.OPEN_SEARCH,
                    m.group(2) + "\t" + m.group(1).trim());
            m = java.util.regex.Pattern.compile("^search (?:for )?(.+)$").matcher(t);
            if (m.matches() && m.group(1).trim().split(" ").length >= 2) {
                return new Verdict(Kind.OPEN_SEARCH, "web\t" + m.group(1).trim());
            }
            if (t.matches("^(turn|switch) (on|off) (the )?(flashlight|torch)$")
                    || t.matches("^(flashlight|torch) (on|off)$")) {
                return new Verdict(Kind.FLASHLIGHT, t.contains("off") ? "off" : "on");
            }
            if (t.equals("volume up") || t.equals("turn volume up")
                    || t.equals("increase volume") || t.equals("louder")) {
                return new Verdict(Kind.VOLUME, "up");
            }
            if (t.equals("volume down") || t.equals("turn volume down")
                    || t.equals("decrease volume") || t.equals("quieter")) {
                return new Verdict(Kind.VOLUME, "down");
            }
            if (t.equals("mute") || t.equals("mute volume")) {
                return new Verdict(Kind.VOLUME, "mute");
            }
            if (t.equals("unmute") || t.equals("unmute volume")) {
                return new Verdict(Kind.VOLUME, "unmute");
            }
        }
        if ((words[0].equals("open") || words[0].equals("launch") || words[0].equals("start"))
                && words.length >= 2) {
            // Instant ONLY when the whole utterance is exactly
            // "open <app name>" and nothing after it. Any determiner,
            // ordinal, preposition, date or content noun inside means
            // it is a sentence about the screen ("open the fourth
            // photo in the December twenty three") — that falls
            // through to GEMINI below and never launches an app
            // matching a noun inside the sentence. A lone leading
            // "the" before a short app name ("open the photos") is
            // still an app; "the" anywhere else is a sentence.
            String app = t.substring(words[0].length()).trim();
            String stripped = app.replaceFirst("^(the|app) ", "")
                    .replaceFirst(" app$", "").trim();
            boolean sentence = words.length > 5
                    || t.contains(" and ") || t.contains(" then ");
            if (!sentence) {
                for (String w : stripped.split(" ")) {
                    // "clash of clans" is an app name, not a sentence.
                    if (w.equals("of") && stripped.equals("clash of clans")) continue;
                    if (OPEN_SENTENCE_WORDS.contains(w) || w.equals("of")) {
                        // Single content word alone can be the app
                        // itself: "open photos", "open camera"-style.
                        if (!(stripped.split(" ").length == 1
                                && (w.equals("photos") || w.equals("photo")))) {
                            sentence = true;
                            break;
                        }
                    }
                }
            }
            if (!sentence && !stripped.isEmpty() && !FILLER.contains(stripped)) {
                return new Verdict(Kind.OPEN_APP, stripped);
            }
            if (!sentence) return v(Kind.IGNORE);
            // sentence: fall through to GEMINI classification below
        }

        // --- not a command: ignore silently ---
        // Non-Latin script (Bangla/Hindi/Urdu/Arabic/Tamil/Chinese/…)
        // can only come from the brain STT — on-device Vosk is English
        // only — so it is his real command: the brain planner
        // understands it in his language.
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch > 0x24F && Character.isLetter(ch)) {
                return v(Kind.GEMINI);
            }
        }
        if (words.length == 1) {
            // A lone word is never enough — "listening", "cough", "play"…
            // (home/back/scroll above are the only single-word commands).
            return v(Kind.IGNORE);
        }
        if (words.length == 2 && FILLER.contains(words[0]) && FILLER.contains(words[1])) {
            return v(Kind.IGNORE);
        }
        // Live translate + read aloud (any language phrasing).
        if (t.contains("live translate") || t.contains("translate this page")
                || t.contains("translate the page")
                || t.contains("translate and read")
                || t.contains("\u09b2\u09be\u0987\u09ad \u0985\u09a8\u09c1\u09ac\u09be\u09a6")
                || t.contains("\u0985\u09a8\u09c1\u09ac\u09be\u09a6 \u0995\u09b0\u09c7 \u09aa\u09a1\u09bc")
                || t.contains("\u098f\u0987 \u09aa\u09c7\u099c \u0985\u09a8\u09c1\u09ac\u09be\u09a6")
                || t.contains("\u0905\u0928\u0941\u0935\u093e\u0926 \u0915\u0930\u0915\u0947 \u092a\u0922\u093c")
                || t.contains("\u062a\u0631\u062c\u0645\u06c1 \u06a9\u0631 \u06a9\u06d2 \u067e\u0691\u06be")
                || t.contains("\u062a\u0631\u062c\u0645 \u0648\u0627\u0642\u0631\u0623")) {
            return v(Kind.LIVE_TRANSLATE);
        }
        // Questions ABOUT the screen / summarise / translate / write
        // go to the brain (vision + reasoning), never ignored.
        if (t.contains("on screen") || t.contains("on the screen")
                || t.startsWith("summarize") || t.startsWith("summarise")
                || t.startsWith("translate") || t.startsWith("explain this")
                || t.startsWith("read this") || t.startsWith("read aloud")
                || t.startsWith("what is this") || t.startsWith("whats this")
                || t.startsWith("what is on") || t.startsWith("which one")
                || t.startsWith("write a") || t.startsWith("write an")
                || t.startsWith("rewrite")) {
            return v(Kind.GEMINI);
        }
        // Real questions (conversational) go to the brain to answer.
        if (words.length >= 4 && (words[0].equals("what")
                || words[0].equals("who") || words[0].equals("when")
                || words[0].equals("where") || words[0].equals("why")
                || words[0].equals("how") || words[0].equals("which")
                || words[0].equals("tell"))) {
            return v(Kind.GEMINI);
        }
        // Questions aimed at a person, not the phone.
        if (t.startsWith("are you") || t.startsWith("do you") || t.startsWith("did you")
                || t.startsWith("what is your") || t.startsWith("how are")
                || t.startsWith("why did") || t.startsWith("who is")) {
            return v(Kind.IGNORE);
        }
        // Foreign/background speech (TV, game audio hallucinated into
        // words) is never a command.
        int foreign = 0;
        for (String w : words) if (FOREIGN.contains(w)) foreign++;
        if (foreign >= 2 || (foreign >= 1 && words.length <= 3)) {
            return v(Kind.IGNORE);
        }
        // "Turn on the porch lights" is a smart-home/TV phrase, not this
        // phone — unless it names a phone toggle (flashlight, wifi…).
        if ((t.startsWith("turn on ") || t.startsWith("turn off ")
                || t.startsWith("switch on ") || t.startsWith("switch off "))) {
            boolean phone = false;
            for (String w : words) if (PHONE_TOGGLES.contains(w)) phone = true;
            if (!phone) return v(Kind.IGNORE);
        }
        // A clear command verb wins before the foreign-speech filter,
        // so Spanish/French/German/Turkish/Indonesian commands heard
        // by the brain STT still reach the planner.
        if (COMMAND_VERBS.contains(words[0])) {
            return v(Kind.GEMINI);
        }
        // "telegram open", "lights off" style trailing commands are rare;
        // anything else is treated as background talk, not a command.
        return v(Kind.IGNORE);
    }

    /**
     * Direction for a continuous-scroll command, "" = keep last
     * direction, null = not continuous. Covers: continue/keep
     * scrolling [down|up] [unless/until I say stop], scroll
     * continuously, keep scroll down, don't stop scrolling,
     * scroll until I say stop, keep swiping up/down.
     */
    static String continuousScrollDir(String t) {
        boolean scrollWord = t.contains("scroll") || t.contains("swiping")
                || t.contains("swipe");
        if (!scrollWord) return null;
        boolean continuous = t.startsWith("continue ")
                || t.startsWith("keep ")
                || t.contains("continuously")
                || t.contains("until i say stop")
                || t.contains("unless i say stop")
                || t.contains("until i tell you")
                || t.contains("dont stop") || t.contains("don't stop")
                || t.contains("do not stop")
                || t.contains("non stop") || t.contains("nonstop");
        if (!continuous) return null;
        // Words allowed around the scroll verb — anything else means
        // a different sentence (e.g. "keep scrolling to the photo").
        String rest = t.replaceAll(
                "\\b(continue|keep|scrolling|scroll|swiping|swipe|"
                        + "continuously|down|up|left|right|side|unless|until|i|say|tell|you|"
                        + "stop|to|dont|do|not|non|please|the|page|going|on)\\b",
                " ").replaceAll("\\s+", " ").trim();
        if (!rest.isEmpty()) return null;
        if (t.contains("scroll left") || t.contains("scrolling left")
                || t.contains("swipe right") || t.contains("swiping right")) {
            return "left";
        }
        if (t.contains("scroll right") || t.contains("scrolling right")
                || t.contains("swipe left") || t.contains("swiping left")) {
            return "right";
        }
        if (t.contains("scroll up") || t.contains("scrolling up")
                || t.contains("swipe down") || t.contains("swiping down")) {
            return "up";
        }
        if (t.contains("scroll down") || t.contains("scrolling down")
                || t.contains("swipe up") || t.contains("swiping up")) {
            return "down";
        }
        return "";
    }

    /** Drawer words as the recognizer produces them for "drawer". */
    private static boolean isDrawerWord(String w) {
        return w.equals("drawer") || w.equals("drawers") || w.equals("droor")
                || w.equals("drawr") || w.equals("drower") || w.equals("draver")
                || w.equals("draw") || w.equals("druer");
    }

    /**
     * True for "go to the app drawer" and its mishears. Rules:
     *  - any drawer word with a go/open/show/take verb (or bare
     *    "app drawer") is the drawer;
     *  - "app drive" / "the app drive" is a drawer mishear, not Drive;
     *  - "go to (the) drive" is a drawer mishear — Drive the app is
     *    opened with "open Drive", never "go to the drive";
     *  - "all apps" phrases mean the drawer.
     * "open drive" and "open google drive" deliberately do NOT match.
     */
    static boolean isAppDrawer(String t) {
        String[] w = t.split(" ");
        if (t.equals("app drawer") || t.equals("the app drawer")
                || t.equals("all apps") || t.equals("show all apps")
                || t.equals("open all apps") || t.equals("show me all apps")
                || t.equals("apps list") || t.equals("show apps")
                || t.equals("open apps")) {
            return true;
        }
        boolean verb = w[0].equals("go") || w[0].equals("open")
                || w[0].equals("show") || w[0].equals("take")
                || w[0].equals("bring") || w[0].equals("launch");
        if (!verb || w.length > 6) return false;
        for (int i = 1; i < w.length; i++) {
            if (isDrawerWord(w[i])) return true;
            // "app drive" = drawer misheard; bare "drive" after
            // go/show/take is too, but "open drive" is the Drive app.
            if (w[i].equals("drive")
                    && (w[i - 1].equals("app") || !w[0].equals("open")
                    && !w[0].equals("launch"))) {
                return true;
            }
        }
        return false;
    }

    private static final java.util.Set<String> ROMAN_BN_HI =
            new java.util.HashSet<String>(java.util.Arrays.asList(
            "karo","koro","kholo","khol","dao","jao","bolo","dekho",
            "dekhao","chalao","bondho","thamo","prothom","ditiyo",
            "ta","te","theke","kore","hobe","chai","lagbe","ekhon",
            "upore","niche","pichone","samne","bame","dane","ghore",
            "kholna","dikhao","batao","chalao","band","upar","neeche",
            "peeche","aage","pehla","dusra","wala","wali","kardo",
            "kijiye","sunao","padho","likho","bhejo","leke","kar"));

    /** Roman-script Bangla/Hindi words present: brain must hear it,
     *  English on-device recognizer output cannot be trusted. */
    public static boolean looksRomanBanglaHindi(String heard) {
        String t = normalize(heard);
        if (t.isEmpty()) return false;
        int hits = 0;
        for (String w : t.split(" ")) {
            if (ROMAN_BN_HI.contains(w)) hits++;
        }
        return hits >= 1 && t.split(" ").length >= 2;
    }

    /**
     * True when an utterance is a clear NEW command (so it must override any
     * pending question instead of being glued onto the old task as an answer).
     */
    public static boolean isClearCommand(String heard) {
        return classify(heard).kind != Kind.IGNORE;
    }
}
