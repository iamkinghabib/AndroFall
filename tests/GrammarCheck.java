import com.iamkinghabib.androfall.AppMatcher;
import com.iamkinghabib.androfall.CommandFilter;

import java.util.Arrays;
import java.util.List;

/**
 * JVM grammar/matcher checks with Master's exact log phrases.
 * Run: javac -encoding UTF-8 -cp src -d /tmp/fftest src/com/iamkinghabib/androfall/CommandFilter.java
 *      src/com/iamkinghabib/androfall/AppMatcher.java tests/GrammarCheck.java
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
                new AppMatcher.App("Drive", "com.google.android.apps.docs", "Main"));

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
        kind("stop listening", CommandFilter.Kind.STOP_LISTENING);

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

        System.out.println(passed + "/" + (passed + failed) + " grammar checks pass");
        if (failed > 0) System.exit(1);
    }

    private static String matchLabel(String heard, List<AppMatcher.App> apps) {
        AppMatcher.App m = AppMatcher.match(heard, apps);
        return m == null ? "" : m.label;
    }
}
