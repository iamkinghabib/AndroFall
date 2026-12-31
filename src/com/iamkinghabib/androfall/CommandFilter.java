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
            "understand", "learn", "explore", "study", "train", "keep", "continue"));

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
        t = t.replaceAll("[^a-z0-9 ]", " ");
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
        // Continuous scrolling: "continue scrolling unless I say stop"
        // must keep scrolling — not one scroll then done. Checked
        // before stop/repeat so the "stop" inside the sentence is
        // part of the instruction, not a stop command.
        {
            String dir = continuousScrollDir(t);
            if (dir != null) return new Verdict(Kind.CONTINUOUS_SCROLL, dir);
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
                || t.equals("do not do that")) {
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
        if (words.length == 1) {
            // A lone word is never enough — "listening", "cough", "play"…
            // (home/back/scroll above are the only single-word commands).
            return v(Kind.IGNORE);
        }
        if (words.length == 2 && FILLER.contains(words[0]) && FILLER.contains(words[1])) {
            return v(Kind.IGNORE);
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
        // A clear command starts with an imperative verb.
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
                        + "continuously|down|up|unless|until|i|say|tell|you|"
                        + "stop|to|dont|do|not|non|please|the|page|going|on)\\b",
                " ").replaceAll("\\s+", " ").trim();
        if (!rest.isEmpty()) return null;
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

    /**
     * True when an utterance is a clear NEW command (so it must override any
     * pending question instead of being glued onto the old task as an answer).
     */
    public static boolean isClearCommand(String heard) {
        return classify(heard).kind != Kind.IGNORE;
    }
}
