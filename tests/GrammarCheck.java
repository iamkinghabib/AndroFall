import com.iamkinghabib.androfall.AppMatcher;
import com.iamkinghabib.androfall.AgentEngine;
import com.iamkinghabib.androfall.CommandFilter;
import com.iamkinghabib.androfall.ProviderSupport;

import java.util.Arrays;
import java.util.List;

/**
 * JVM grammar/matcher checks with Master's exact log phrases.
 * Run: javac -encoding UTF-8 -cp src -d /tmp/fftest src/com/iamkinghabib/androfall/CommandFilter.java
 *      src/com/iamkinghabib/androfall/AppMatcher.java src/com/iamkinghabib/androfall/AgentEngine.java tests/GrammarCheck.java
 *      && java -cp /tmp/fftest GrammarCheck
 */
public class GrammarCheck {

    private static int passed = 0;
    private static int failed = 0;

    private static void kind(String heard, CommandFilter.Kind want) {
        CommandFilter.Kind got = CommandFilter.classify(heard).kind;
        check(heard + " -> " + got, got == want);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    public static void main(String[] args) {
        List<AppMatcher.App> apps = Arrays.asList(
                new AppMatcher.App("Facebook", "com.facebook.katana", "Main"),
                new AppMatcher.App("Messenger", "com.facebook.orca", "Main"),
                new AppMatcher.App("WhatsApp", "com.whatsapp", "Main"),
                new AppMatcher.App("Telegram", "org.telegram.messenger", "Main"),
                new AppMatcher.App("YouTube", "com.google.android.youtube", "Main"),
                new AppMatcher.App("Instagram", "com.instagram.android", "Main"),
                new AppMatcher.App("Clash of Clans", "com.supercell.clashofclans", "Main"),
                new AppMatcher.App("Chrome", "com.android.chrome", "Main"),
                new AppMatcher.App("Settings", "com.android.settings", "Main"),
                new AppMatcher.App("Camera", "com.android.camera", "Main"),
                new AppMatcher.App("Files", "com.android.documentsui", "Main"),
                new AppMatcher.App("Gmail", "com.google.android.gm", "Main"),
                new AppMatcher.App("Drive", "com.google.android.apps.docs", "Main"),
                new AppMatcher.App("Photos", "com.google.android.apps.photos", "Main"));

        // Master's log phrases: real commands act, noise is ignored.
        kind("open facebook", CommandFilter.Kind.OPEN_APP);
        kind("open face book", CommandFilter.Kind.OPEN_APP);
        kind("go to the home screen", CommandFilter.Kind.HOME);
        // Drawer vs Drive (Master's 0.0.13 mishear): drawer is an
        // instant local command, Drive only on a clear "open Drive".
        kind("go to the app drawer", CommandFilter.Kind.APP_DRAWER);
        kind("open app drawer", CommandFilter.Kind.APP_DRAWER);
        kind("open the app drawer", CommandFilter.Kind.APP_DRAWER);
        kind("app drawer", CommandFilter.Kind.APP_DRAWER);
        kind("show all apps", CommandFilter.Kind.APP_DRAWER);
        kind("go to the app drive", CommandFilter.Kind.APP_DRAWER);
        kind("go to the app droor", CommandFilter.Kind.APP_DRAWER);
        kind("go to the drive", CommandFilter.Kind.APP_DRAWER);
        kind("open drive", CommandFilter.Kind.OPEN_APP);
        kind("open google drive", CommandFilter.Kind.OPEN_APP);
        check("open drive arg", CommandFilter.classify("open drive")
                .argument.equals("drive"));
        check("drawer never matches Drive",
                AppMatcher.match("drawer", apps) == null);
        check("app drawer never matches Drive",
                AppMatcher.match("app drawer", apps) == null);
        check("drive exact", matchLabel("drive", apps).equals("Drive"));
        check("google drive alias",
                matchLabel("google drive", apps).equals("Drive"));
        kind("open clash of clans", CommandFilter.Kind.OPEN_APP);
        kind("listening", CommandFilter.Kind.IGNORE);
        kind("cough", CommandFilter.Kind.IGNORE);
        kind("play", CommandFilter.Kind.IGNORE);
        kind("turn on the porch lights", CommandFilter.Kind.IGNORE);
        kind("wlan offnen", CommandFilter.Kind.IGNORE);
        kind("gira la llave", CommandFilter.Kind.IGNORE);
        kind("klockton house", CommandFilter.Kind.IGNORE);
        kind("play the pretenders", CommandFilter.Kind.PLAY_MUSIC);
        kind("scroll down", CommandFilter.Kind.SCROLL_DOWN);
        // 0.0.15: full sentence first. "open <app>" instant only when
        // that is the whole utterance; a content sentence routes to
        // the screen agent, never to an app named inside it.
        kind("open photos", CommandFilter.Kind.OPEN_APP);
        kind("open the photos", CommandFilter.Kind.OPEN_APP);
        kind("open the fourth photo in the december twenty three",
                CommandFilter.Kind.GEMINI);
        kind("open the fourth photo", CommandFilter.Kind.GEMINI);
        kind("open photo in gallery", CommandFilter.Kind.GEMINI);
        kind("open the first video", CommandFilter.Kind.GEMINI);
        kind("open facebook and tap the first post",
                CommandFilter.Kind.GEMINI);
        kind("go to the home screen and open facebook",
                CommandFilter.Kind.GEMINI);
        check("fourth photo never OPEN_APP",
                CommandFilter.classify(
                        "open the fourth photo in the december twenty three")
                        .kind != CommandFilter.Kind.OPEN_APP);
        // Adaptive endpointing: unfinished sentences wait longer.
        check("incomplete: in the",
                CommandFilter.looksIncomplete(
                        "open the fourth photo in the"));
        check("incomplete: december",
                CommandFilter.looksIncomplete(
                        "open the fourth photo in the december"));
        check("incomplete: twenty three tail",
                CommandFilter.looksIncomplete(
                        "open the fourth photo in the december twenty"));
        check("complete: open photos",
                !CommandFilter.looksIncomplete("open photos"));
        check("complete: home screen",
                !CommandFilter.looksIncomplete("go to the home screen"));
        kind("stop listening", CommandFilter.Kind.STOP_LISTENING);
        // Mixed Bangla/Hindi + English (Master log 2027-01-01).
        kind("facebook open karo", CommandFilter.Kind.OPEN_APP);
        kind("facebook kholo", CommandFilter.Kind.OPEN_APP);
        kind("open facebook karo", CommandFilter.Kind.OPEN_APP);
        check("facebook open karo arg", CommandFilter.classify(
                "facebook open karo").argument.equals("facebook"));
        kind("thamo", CommandFilter.Kind.STOP_ACTION);
        kind("band karo", CommandFilter.Kind.STOP_ACTION);
        kind("niche scroll", CommandFilter.Kind.SCROLL_DOWN);
        kind("prothom notification ta kholo", CommandFilter.Kind.GEMINI);
        kind("open the first notification", CommandFilter.Kind.GEMINI);
        check("roman bn/hi detected",
                CommandFilter.looksRomanBanglaHindi("facebook open karo"));
        check("english not roman bn/hi",
                !CommandFilter.looksRomanBanglaHindi("open facebook"));

        // App matching: exact, alias, accent mishears confident;
        // "fiscal" (his log mishear) must open NOTHING.
        check("facebook exact", matchLabel("facebook", apps).equals("Facebook"));
        check("face book alias", matchLabel("face book", apps).equals("Facebook"));
        check("facebok mishear", matchLabel("facebok", apps).equals("Facebook"));
        check("whatsap mishear", matchLabel("whatsap", apps).equals("WhatsApp"));
        check("telegrm mishear", matchLabel("telegrm", apps).equals("Telegram"));
        check("clash of clan", matchLabel("clash of clan", apps).equals("Clash of Clans"));
        check("fiscal opens nothing", AppMatcher.match("fiscal", apps) == null);
        check("unknown opens nothing", AppMatcher.match("zebra", apps) == null);
        check("facebook isExact", AppMatcher.isExact("facebook", apps));
        check("facebok not exact", !AppMatcher.isExact("facebok", apps));

        // Grammar phrases include every installed app + aliases.
        List<String> phrases = AppMatcher.grammarAppPhrases(apps);
        check("grammar has open facebook", phrases.contains("open facebook"));
        check("grammar has open clash of clans",
                phrases.contains("open clash of clans"));
        check("grammar has open face book", phrases.contains("open face book"));

        // Continuous actions: keep going until stop.
        kind("continue scrolling unless I say stop",
                CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("keep scrolling", CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("continue scrolling down",
                CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("keep scrolling up", CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("scroll continuously", CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("scroll until I say stop",
                CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("keep swiping up", CommandFilter.Kind.CONTINUOUS_SCROLL);
        check("continuous dir up", CommandFilter.classify(
                "keep scrolling up").argument.equals("up"));
        check("continuous dir down", CommandFilter.classify(
                "continue scrolling down unless I say stop")
                .argument.equals("down"));
        check("continuous swipe up = scroll down",
                CommandFilter.classify("keep swiping up")
                        .argument.equals("down"));
        kind("stop", CommandFilter.Kind.STOP_ACTION);
        kind("stop scrolling", CommandFilter.Kind.STOP_ACTION);
        kind("scroll down", CommandFilter.Kind.SCROLL_DOWN);
        // Multi-step goal must not be one-and-done.
        kind("open settings then show me this phone app information",
                CommandFilter.Kind.GEMINI);

        kind("not anymore", CommandFilter.Kind.STOP_ACTION);
        kind("enough", CommandFilter.Kind.STOP_ACTION);
        kind("that's enough", CommandFilter.Kind.STOP_ACTION);
        kind("no more", CommandFilter.Kind.STOP_ACTION);
        kind("understand this app", CommandFilter.Kind.GEMINI);
        kind("learn this app", CommandFilter.Kind.GEMINI);


        // Broad command-path self-test (Master 0.0.15 feedback):
        // scroll 4 directions, stop mid-task, queue words, exact
        // app vs sentence, settings find, continue/stop.
        kind("scroll down", CommandFilter.Kind.SCROLL_DOWN);
        kind("scroll up", CommandFilter.Kind.SCROLL_UP);
        kind("scroll left", CommandFilter.Kind.SCROLL_LEFT);
        kind("scroll right", CommandFilter.Kind.SCROLL_RIGHT);
        kind("scroll to the left side", CommandFilter.Kind.SCROLL_LEFT);
        kind("scroll to the right side", CommandFilter.Kind.SCROLL_RIGHT);
        kind("scroll to the left", CommandFilter.Kind.SCROLL_LEFT);
        kind("swipe left", CommandFilter.Kind.SCROLL_RIGHT);
        kind("swipe right", CommandFilter.Kind.SCROLL_LEFT);
        kind("swipe up", CommandFilter.Kind.SCROLL_DOWN);
        kind("swipe down", CommandFilter.Kind.SCROLL_UP);
        check("left never DOWN", CommandFilter.classify(
                "scroll to the left side").kind
                != CommandFilter.Kind.SCROLL_DOWN);
        kind("keep scrolling left", CommandFilter.Kind.CONTINUOUS_SCROLL);
        check("continuous left dir", CommandFilter.classify(
                "keep scrolling left").argument.equals("left"));
        check("continuous right dir", CommandFilter.classify(
                "continue scrolling right unless I say stop")
                .argument.equals("right"));
        // Longer scroll sentence = brain, not local shortcut.
        kind("scroll left and tap the first video",
                CommandFilter.Kind.GEMINI);
        kind("scroll down and tap the first post",
                CommandFilter.Kind.GEMINI);
        // Stop synonyms interrupt any task.
        kind("stop", CommandFilter.Kind.STOP_ACTION);
        kind("cancel", CommandFilter.Kind.STOP_ACTION);
        kind("stop it now", CommandFilter.Kind.STOP_ACTION);
        kind("not anymore", CommandFilter.Kind.STOP_ACTION);
        kind("enough", CommandFilter.Kind.STOP_ACTION);
        // Exact app vs content sentence.
        kind("open facebook", CommandFilter.Kind.OPEN_APP);
        kind("open the fourth photo in the december twenty three",
                CommandFilter.Kind.GEMINI);
        // Settings find = brain multi-step.
        kind("open settings then show me this phone app information",
                CommandFilter.Kind.GEMINI);
        kind("find app information in settings",
                CommandFilter.Kind.GEMINI);
        // Continue/stop pair.
        kind("continue scrolling unless I say stop",
                CommandFilter.Kind.CONTINUOUS_SCROLL);
        kind("stop scrolling", CommandFilter.Kind.STOP_ACTION);
        // Planner direction guardrail mapping.
        check("explicit left", "left".equals(
                AgentEngine.explicitDirection("scroll to the left side")));
        check("explicit right", "right".equals(
                AgentEngine.explicitDirection("scroll right please")));
        check("explicit swipe left = right", "right".equals(
                AgentEngine.explicitDirection("swipe left")));
        check("explicit down", "down".equals(
                AgentEngine.explicitDirection("scroll down and tap it")));
        check("explicit none", AgentEngine.explicitDirection(
                "open facebook") == null);

        // Languages: Bangla/Hindi/Urdu/Arabic local + brain route
        kind("\u09a5\u09be\u09ae\u09cb", CommandFilter.Kind.STOP_ACTION);
        kind("\u09ac\u09a8\u09cd\u09a7 \u0995\u09b0\u09cb", CommandFilter.Kind.STOP_ACTION);
        kind("\u0930\u0941\u0915\u094b", CommandFilter.Kind.STOP_ACTION);
        kind("\u0631\u06a9\u0648", CommandFilter.Kind.STOP_ACTION);
        kind("\u0642\u0641", CommandFilter.Kind.STOP_ACTION);
        kind("\u09a8\u09bf\u099a\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2", CommandFilter.Kind.SCROLL_DOWN);
        kind("\u09ac\u09be\u09ae\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2", CommandFilter.Kind.SCROLL_LEFT);
        kind("\u09a1\u09be\u09a8\u09c7 \u09b8\u09cd\u0995\u09cd\u09b0\u09b2", CommandFilter.Kind.SCROLL_RIGHT);
        kind("\u0926\u093e\u090f\u0902 \u0938\u094d\u0915\u094d\u0930\u0949\u0932", CommandFilter.Kind.SCROLL_RIGHT);
        kind("\u09b9\u09cb\u09ae\u09c7 \u09af\u09be\u0993", CommandFilter.Kind.HOME);
        kind("\u09b8\u09c7\u099f\u09bf\u0982\u09b8 \u0996\u09cb\u09b2\u09cb", CommandFilter.Kind.GEMINI);
        kind("\u0938\u0947\u091f\u093f\u0902\u0917\u094d\u0938 \u0916\u094b\u0932\u094b", CommandFilter.Kind.GEMINI);
        kind("abre ajustes", CommandFilter.Kind.GEMINI);
        kind("para", CommandFilter.Kind.STOP_ACTION);

        kind("what is on the screen", CommandFilter.Kind.GEMINI);
        kind("summarize this page", CommandFilter.Kind.GEMINI);
        kind("translate this to bangla", CommandFilter.Kind.GEMINI);
        kind("read this aloud", CommandFilter.Kind.GEMINI);

        kind("live translate this page", CommandFilter.Kind.LIVE_TRANSLATE);
        kind("translate this page", CommandFilter.Kind.LIVE_TRANSLATE);

        kind("what is the capital of bangladesh", CommandFilter.Kind.GEMINI);
        kind("tell me about this phone", CommandFilter.Kind.GEMINI);

        // Provider-agnostic brain prompt: system/user split for all APIs
        String[] sp = ProviderSupport.splitSystem(
                ProviderSupport.SYS_MARK + "SYS" + ProviderSupport.USER_MARK + "USER");
        check("split system", "SYS".equals(sp[0]) && "USER".equals(sp[1]));
        String[] sp2 = ProviderSupport.splitSystem("plain prompt");
        check("split plain", sp2[0] == null && "plain prompt".equals(sp2[1]));

        System.out.println(passed + "/" + (passed + failed) + " grammar checks pass");
        if (failed > 0) System.exit(1);
    }

    private static String matchLabel(String heard, List<AppMatcher.App> apps) {
        AppMatcher.App m = AppMatcher.match(heard, apps);
        return m == null ? "" : m.label;
    }
}
