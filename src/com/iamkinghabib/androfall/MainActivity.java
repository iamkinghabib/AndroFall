package com.iamkinghabib.androfall;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Androfall app. Five pages — Home, Setup, Model, Activity, About —
 * get the user from install to speaking
 * commands at the floating cursor. Voice-first — there is no command box and
 * no model-name typing anywhere; the model is picked from a list fetched
 * live from Gemini with the user's own key.
 */
public class MainActivity extends Activity implements LogBook.Listener {

    private final Handler ui = new Handler(Looper.getMainLooper());

    private EditText keyField;
    private TextView keyStatus;
    private TextView modelName;
    private TextView modelSub;
    private Ui.CheckView checkKey, checkAccess, checkOverlay, checkMic, checkNotif;
    private Ui.CheckView checkBattery, checkAutostart;
    private TextView btnAccess, btnOverlay, btnMic, btnNotif;
    private TextView btnBattery, btnAutostart, btnTestKey;
    private boolean testingKey = false;
    private String keyStatusOverride = null;
    private int keyStatusColorOverride = 0;
    private final Runnable autoTestKey = new Runnable() {
        @Override
        public void run() {
            testKey(false);
        }
    };
    private TextView startButton;
    private TextView startHint;
    private TextView stopButton;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 0.0.12: minimal first frame. 0.0.10/0.0.11 died on Master's
        // Redmi (black screen, instantly gone) and the 0.0.11 guards
        // around buildUi() never showed, so the failure is outside
        // that try (window/insets setup, draw pass, class loading).
        // Now: crash handler first, one plain navy screen set
        // synchronously, everything else deferred to the next frame
        // and guarded. No native/Vosk/model work at launch.
        try { AndrofallApp.installCrashHandler(this); } catch (Throwable ignored) { }
        try {
            TextView first = new TextView(this);
            first.setText("Androfall");
            first.setTextColor(0xFFEEF2FF);
            first.setTextSize(30);
            first.setGravity(Gravity.CENTER);
            first.setBackgroundColor(0xFF0A0F2E);
            setContentView(first);
        } catch (Throwable ignored) { }
        final android.os.Handler h = new android.os.Handler(Looper.getMainLooper());
        h.post(new Runnable() {
            @Override public void run() {
                try {
                    Window w = getWindow();
                    try { w.setStatusBarColor(Ui.BG); } catch (Throwable ignored) { }
                    try { w.setNavigationBarColor(Ui.BG); } catch (Throwable ignored) { }
                    buildUi();
                } catch (Throwable t) {
                    AndrofallApp.recordCrash(MainActivity.this, t);
                    try { fallbackUi(t); } catch (Throwable ignored) { }
                }
                try {
                    LogBook.addListener(MainActivity.this);
                    String lastCrash = AndrofallApp.lastCrash(MainActivity.this);
                    if (lastCrash != null) {
                        LogBook.add("Last crash (saved): " + lastCrash);
                    }
                    refresh();
                } catch (Throwable ignored) { }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        try { refresh(); } catch (Throwable t) {
            AndrofallApp.recordCrash(this, t);
        }
        try { maybeFetchModels(false); } catch (Throwable ignored) { }
    }

    @Override
    protected void onDestroy() {
        LogBook.removeListener(this);
        super.onDestroy();
    }

    // ------------------------------------------------------------------- UI

    // ------------------------------------------------------------ pages
    // Real multi-page app: Home / Setup / Model / Activity / About with a
    // bottom nav, animated indicator, page transitions and staggered
    // entrances. Androfall identity throughout.

    // Bottom nav order (Master's): Setup, Activity, Home, Model, About.
    private static final int PAGE_SETUP = 0, PAGE_ACTIVITY = 1,
            PAGE_HOME = 2, PAGE_MODEL = 3, PAGE_ABOUT = 4;
    private static final String[] PAGE_NAMES =
            {"Setup", "Activity", "Home", "Model", "About"};
    private static final int[] PAGE_ICONS = {
            Ui.NavIconView.SETUP, Ui.NavIconView.ACTIVITY,
            Ui.NavIconView.HOME, Ui.NavIconView.MODEL,
            Ui.NavIconView.ABOUT};

    private FrameLayout pageHost;
    private final View[] pages = new View[5];
    private final Ui.NavIconView[] navIcons = new Ui.NavIconView[5];
    private final TextView[] navLabels = new TextView[5];
    private View navIndicator;
    private int currentPage = PAGE_HOME;
    private Ui.BigDropButton homeDrop;
    private TextView homeStatus;
    private TextView lastCommand;
    private TextView homeChips;

    private void buildUi() {
        final LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                try {
                    Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars()
                                    | WindowInsets.Type.displayCutout());
                    root.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                } catch (Throwable ignored) { }
                return WindowInsets.CONSUMED;
            }
        });

        pageHost = new FrameLayout(this);
        root.addView(pageHost, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        pages[PAGE_HOME] = safePage(new PageBuilder() {
            public View build() { return homePage(); } });
        pages[PAGE_SETUP] = safePage(new PageBuilder() {
            public View build() { return setupPage(); } });
        pages[PAGE_MODEL] = safePage(new PageBuilder() {
            public View build() { return modelPage(); } });
        pages[PAGE_ACTIVITY] = safePage(new PageBuilder() {
            public View build() { return activityPage(); } });
        pages[PAGE_ABOUT] = safePage(new PageBuilder() {
            public View build() { return aboutPage(); } });
        for (View page : pages) {
            page.setVisibility(View.GONE);
            pageHost.addView(page, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }
        pages[PAGE_HOME].setVisibility(View.VISIBLE);

        root.addView(bottomNav());
        setContentView(root);
        animateEntrance(pages[PAGE_HOME]);
    }

    private ScrollView pageScroll(LinearLayout content) {
        return pageScroll(content, true);
    }

    private ScrollView pageScroll(LinearLayout content, boolean fill) {
        if (fill) {
            // Flexible spacer + small footer: pages fill the tall screen
            // evenly instead of ending mid-air with a dead bottom half.
            View spacer = new View(this);
            content.addView(spacer, Ui.lp(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            TextView footer = Ui.text(this, "Androfall  ·  Talk, it clicks.",
                    12, Ui.TEXT_3, Ui.font(false));
            footer.setGravity(Gravity.CENTER);
            Ui.margins(footer, 0, Ui.dp(this, 26), 0, 0);
            addFull(content, footer);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content.setPadding(Ui.dp(this, 22), Ui.dp(this, 26),
                Ui.dp(this, 22), Ui.dp(this, 24));
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.MATCH_PARENT));
        return scroll;
    }

    /**
     * Add a block at the full content width. Vertical LinearLayout
     * children default to WRAP_CONTENT, which made the Home card narrow
     * and left-aligned with dead space on the right on tall phones —
     * every top-level block goes through here instead.
     */
    private void addFull(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp;
        if (child.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            lp = (LinearLayout.LayoutParams) child.getLayoutParams();
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
        } else {
            lp = Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        parent.addView(child, lp);
    }

    private LinearLayout pageHeader(String title, String sub) {
        LinearLayout head = Ui.col(this);
        LinearLayout row = Ui.row(this);
        Ui.LogoView logo = new Ui.LogoView(this, false);
        row.addView(logo, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        TextView name = Ui.text(this, "Androfall", 20, Ui.TEXT, Ui.font(true));
        name.setSingleLine(true);
        name.setEllipsize(null);
        name.setIncludeFontPadding(true);
        LinearLayout.LayoutParams nameLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nameLp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        row.addView(name, nameLp);
        addFull(head, row);
        TextView t = Ui.text(this, title, 30, Ui.TEXT, Ui.font(true));
        Ui.margins(t, 0, Ui.dp(this, 20), 0, 0);
        addFull(head, t);
        TextView s = Ui.text(this, sub, 15, Ui.TEXT_2, Ui.font(false));
        s.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(s, 0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        addFull(head, s);
        return head;
    }

    private View homePage() {
        LinearLayout page = Ui.col(this);

        LinearLayout header = Ui.row(this);
        Ui.LogoView logo = new Ui.LogoView(this, false);
        header.addView(logo, Ui.lp(Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout titles = Ui.col(this);
        LinearLayout.LayoutParams titlesLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titlesLp.setMargins(Ui.dp(this, 14), 0, 0, 0);
        TextView appName = Ui.text(this, "Androfall", 30, Ui.TEXT, Ui.font(true));
        appName.setSingleLine(true);
        appName.setEllipsize(null);
        appName.setIncludeFontPadding(true);
        addFull(titles, appName);
        TextView tagline = Ui.text(this, "Talk, it clicks.", 15, Ui.ACCENT,
                Ui.fontMedium());
        Ui.margins(tagline, 0, Ui.dp(this, 2), 0, 0);
        addFull(titles, tagline);
        header.addView(titles, titlesLp);
        addFull(page, header);

        // Shazam-style centre: one big round button, A-mark inside,
        // pulsing rings while listening. Tap it to start/stop.
        View topSpacer = new View(this);
        page.addView(topSpacer, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        homeDrop = new Ui.BigDropButton(this);
        LinearLayout.LayoutParams dropLp = Ui.lp(Ui.dp(this, 300), Ui.dp(this, 300));
        dropLp.gravity = Gravity.CENTER_HORIZONTAL;
        Ui.pressable(homeDrop);
        homeDrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (OverlayService.running) {
                    OverlayService.start(MainActivity.this,
                            OverlayService.ACTION_STOP);
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() { refresh(); }
                    }, 400);
                } else {
                    onStartPressed();
                }
            }
        });
        page.addView(homeDrop, dropLp);
        homeStatus = Ui.text(this, "Ready when you are", 21, Ui.TEXT,
                Ui.font(true));
        homeStatus.setGravity(Gravity.CENTER);
        Ui.margins(homeStatus, 0, Ui.dp(this, 6), 0, 0);
        addFull(page, homeStatus);
        lastCommand = Ui.text(this, "Say \u201cOpen Facebook\u201d or \u201cScroll down\u201d",
                14, Ui.TEXT_2, Ui.font(false));
        lastCommand.setGravity(Gravity.CENTER);
        Ui.margins(lastCommand, 0, Ui.dp(this, 6), 0, 0);
        addFull(page, lastCommand);
        homeChips = Ui.text(this, "", 13, Ui.TEXT_3, Ui.fontMedium());
        homeChips.setGravity(Gravity.CENTER);
        Ui.margins(homeChips, 0, Ui.dp(this, 14), 0, 0);
        addFull(page, homeChips);
        View bottomSpacer = new View(this);
        page.addView(bottomSpacer, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        startButton = Ui.text(this, "Start Androfall", 18, Ui.ON_ACCENT,
                Ui.font(true));
        startButton.setGravity(Gravity.CENTER);
        startButton.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 18));
        startButton.setBackground(Ui.ripple(Ui.accentGradient(20, this),
                0x33FFFFFF));
        Ui.pressable(startButton);
        Ui.margins(startButton, 0, Ui.dp(this, 18), 0, 0);
        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartPressed();
            }
        });
        page.addView(startButton, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        startHint = Ui.text(this, "", 14, Ui.TEXT_2, Ui.font(false));
        startHint.setGravity(Gravity.CENTER);
        Ui.margins(startHint, 0, Ui.dp(this, 10), 0, 0);
        page.addView(startHint);

        stopButton = Ui.text(this, "Stop the cursor", 15, Ui.RED,
                Ui.fontMedium());
        stopButton.setGravity(Gravity.CENTER);
        stopButton.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        stopButton.setBackground(Ui.ripple(
                Ui.rounded(Ui.CARD, Ui.STROKE, 16, this), 0x22FFFFFF));
        Ui.pressable(stopButton);
        Ui.margins(stopButton, 0, Ui.dp(this, 12), 0, 0);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                OverlayService.start(MainActivity.this,
                        OverlayService.ACTION_STOP);
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refresh();
                    }
                }, 400);
            }
        });
        page.addView(stopButton, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView typeInstead = Ui.text(this,
                "Type a command",
                14, Ui.TEXT_3, Ui.font(false));
        typeInstead.setGravity(Gravity.CENTER);
        typeInstead.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        typeInstead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTypeDialog();
            }
        });
        LinearLayout links = Ui.row(this);
        Ui.margins(links, 0, Ui.dp(this, 8), 0, 0);
        links.addView(typeInstead, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(links, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView demo = Ui.text(this, "Try the demo",
                14, Ui.TEXT_3, Ui.font(false));
        demo.setGravity(Gravity.CENTER);
        demo.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        demo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CommandFilter.Verdict verdict =
                        CommandFilter.classify("scroll down");
                LogBook.add("Demo (dry run, nothing was touched): \"scroll down\" "
                        + "is an instant on-phone command (" + verdict.kind
                        + ") — no Gemini call, no key, no network. "
                        + "Instant commands: home, back, scroll, open <app>, "
                        + "type <text>, again, stop. Anything else goes to Gemini.");
                renderLog();
                toast("Demo dry run added to Activity.");
            }
        });
        links.addView(demo, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return pageScroll(page, false);
    }

    private View setupPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Setup",
                "Androfall needs these to hear you, float over apps, and tap "
                        + "for you. Each step ticks itself when done."));
        addFull(page, sectionTitle("Permissions"));
        addFull(page, permissionsCard());
        TextView note = Ui.text(this,
                "On Xiaomi/HyperOS, also allow Autostart and set Battery to "
                        + "“No restrictions”, or the system may kill Androfall "
                        + "in the background.",
                13, Ui.TEXT_3, Ui.font(false));
        note.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(note, Ui.dp(this, 4), Ui.dp(this, 16), 0, 0);
        addFull(page, note);
        return pageScroll(page);
    }

    private View modelPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Model",
                "Your free Gemini key is the brain. It stays on this phone, "
                        + "encrypted. Local commands work even without it."));
        addFull(page, sectionTitle("Gemini brain"));
        addFull(page, brainCard());
        return pageScroll(page);
    }

    private View activityPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Activity",
                "What Androfall heard and did, in plain words."));
        addFull(page, sectionTitle("Log"));
        LinearLayout logCard = card();
        logView = Ui.text(this,
                "Nothing yet. Start Androfall and speak a command.",
                13, Ui.TEXT_2, Ui.font(false));
        logView.setLineSpacing(Ui.dp(this, 3), 1f);
        addFull(logCard, logView);
        addFull(page, logCard);

        LinearLayout logButtons = Ui.row(this);
        Ui.margins(logButtons, 0, Ui.dp(this, 12), 0, 0);
        TextView copyLog = actionButton("Copy log");
        Ui.pressable(copyLog);
        copyLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager)
                        getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(
                            "Androfall log", fullLog()));
                    toast("Log copied — paste it anywhere to send it.");
                }
            }
        });
        logButtons.addView(copyLog, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView shareLog = actionButton("Share log");
        Ui.pressable(shareLog);
        LinearLayout.LayoutParams shareLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        shareLp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        shareLog.setLayoutParams(shareLp);
        shareLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_SUBJECT, "Androfall log");
                send.putExtra(Intent.EXTRA_TEXT, fullLog());
                startActivity(Intent.createChooser(send, "Share Androfall log"));
            }
        });
        logButtons.addView(shareLog);
        addFull(page, logButtons);
        return pageScroll(page);
    }

    private View aboutPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("About",
                "Androfall is a voice and screen agent for Android. It streams "
                        + "your voice, starts acting while you are still "
                        + "talking, and the companion flies to the right spot "
                        + "on screen and does it."));

        // Creator first, prominent.
        addFull(page, sectionTitle("Creator"));
        LinearLayout creator = card();
        LinearLayout creatorRow = Ui.row(this);
        creatorRow.addView(new Ui.LogoView(this, false),
                Ui.lp(Ui.dp(this, 46), Ui.dp(this, 46)));
        LinearLayout creatorTexts = Ui.col(this);
        LinearLayout.LayoutParams ctLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ctLp.setMargins(Ui.dp(this, 14), 0, 0, 0);
        addFull(creatorTexts, Ui.text(this, "Created by Habibur Rahman", 20,
                Ui.TEXT, Ui.font(true)));
        TextView creatorSub = Ui.text(this,
                "Androfall is Habibur Rahman's creation — his idea, his "
                        + "direction, built with Muse for his phone first. "
                        + "github.com/iamkinghabib",
                14, Ui.TEXT_2, Ui.font(false));
        creatorSub.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(creatorSub, 0, Ui.dp(this, 4), 0, 0);
        addFull(creatorTexts, creatorSub);
        creatorRow.addView(creatorTexts, ctLp);
        addFull(creator, creatorRow);
        Ui.pressable(creator);
        creator.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/iamkinghabib")));
                } catch (Exception ignored) {
                }
            }
        });
        addFull(page, creator);

        addFull(page, sectionTitle("How it works"));
        addFull(page, howCard());

        addFull(page, sectionTitle("Credits"));
        LinearLayout credits = card();
        credits.setPadding(Ui.dp(this, 20), Ui.dp(this, 8),
                Ui.dp(this, 20), Ui.dp(this, 8));
        String[][] rows = {
                {"Freefall (upstream)", "Walid Boulanouar — original design, companion idea, "
                        + "companion behaviour (MIT)",
                        "https://github.com/walidboulanouar/freefall"},
                {"Skyfall", "Android-agent ideas: search routing, "
                        + "set-of-mark, key vault (MIT)",
                        "https://github.com/MuhammadAashirAslam/Skyfall"},
                {"SkyPilot", "Android-agent ideas: event-driven settle "
                        + "waits (MIT)",
                        "https://github.com/nawalmnit/SkyPilot"},
                {"Vosk", "On-device speech recognition (Apache-2.0)",
                        "https://alphacephei.com/vosk/"},
                {"Google Gemini", "The planning brain + speech-to-text "
                        + "verification (your own free API key)",
                        "https://aistudio.google.com"},
        };
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) credits.addView(divider());
            credits.addView(creditRow(rows[i][0], rows[i][1], rows[i][2]));
        }
        addFull(page, credits);

        addFull(page, sectionTitle("Androfall"));
        LinearLayout about = card();
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0)
                    .versionName;
        } catch (Exception ignored) {
        }
        addFull(about, Ui.text(this, "Androfall " + version, 16, Ui.TEXT,
                Ui.font(true)));
        TextView aboutBody = Ui.text(this,
                "Open source. Created by Habibur Rahman (github.com/iamkinghabib), built with Muse. Behaviour "
                        + "upstream Freefall project (MIT) — full license in "
                        + "the source; the logo and colours are Androfall's "
                        + "own. Not "
                        + "affiliated with OpenAI or Skydive. Your Gemini "
                        + "key never leaves this phone except to Google's API.",
                14, Ui.TEXT_2, Ui.font(false));
        aboutBody.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(aboutBody, 0, Ui.dp(this, 8), 0, 0);
        addFull(about, aboutBody);
        addFull(page, about);
        return pageScroll(page);
    }

    /** One tappable credit row: name, what we took, opens the link. */
    private LinearLayout creditRow(String name, String what, final String url) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        LinearLayout texts = Ui.col(this);
        addFull(texts, Ui.text(this, name, 16, Ui.TEXT, Ui.fontMedium()));
        TextView sub = Ui.text(this, what, 13, Ui.TEXT_2, Ui.font(false));
        sub.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(sub, 0, Ui.dp(this, 3), Ui.dp(this, 10), 0);
        addFull(texts, sub);
        TextView link = Ui.text(this, url.replace("https://", ""), 12,
                Ui.ACCENT, Ui.font(false));
        Ui.margins(link, 0, Ui.dp(this, 3), 0, 0);
        addFull(texts, link);
        row.addView(texts, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.text(this, "\u203a", 24, Ui.TEXT_3, Ui.font(false)));
        Ui.pressable(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    toast("Could not open " + url);
                }
            }
        });
        // Full-width row inside the card.
        row.setLayoutParams(Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private View bottomNav() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(Ui.BG);
        // Hairline on top.
        View hairline = new View(this);
        hairline.setBackgroundColor(Ui.STROKE);
        wrap.addView(hairline, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1))));

        navIndicator = new View(this);
        navIndicator.setBackground(Ui.rounded(
                android.graphics.Color.parseColor("#232C66"), 0, 18, this));
        FrameLayout.LayoutParams indLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 40));
        indLp.topMargin = Ui.dp(this, 8);
        wrap.addView(navIndicator, indLp);

        LinearLayout bar = Ui.row(this);
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 10));
        for (int i = 0; i < PAGE_NAMES.length; i++) {
            final int index = i;
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            navIcons[i] = new Ui.NavIconView(this, PAGE_ICONS[i]);
            navIcons[i].setSelectedAmount(i == currentPage ? 1f : 0f);
            item.addView(navIcons[i], Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
            navLabels[i] = Ui.text(this, PAGE_NAMES[i], 11,
                    i == currentPage ? Ui.ACCENT : Ui.TEXT_3, Ui.fontMedium());
            Ui.margins(navLabels[i], 0, Ui.dp(this, 3), 0, 0);
            item.addView(navLabels[i]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showPage(index);
                }
            });
            Ui.pressable(item);
            bar.addView(item, Ui.lp(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        wrap.addView(bar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        wrap.post(new Runnable() {
            @Override
            public void run() {
                moveIndicator(currentPage, false);
            }
        });
        return wrap;
    }

    private void moveIndicator(int index, boolean animate) {
        if (navIndicator == null || pageHost == null) return;
        int width = pageHost.getWidth();
        if (width == 0) return;
        float slot = (width - Ui.dp(this, 16)) / 5f;
        float x = Ui.dp(this, 8) + slot * index + (slot - Ui.dp(this, 58)) / 2f;
        if (animate) {
            navIndicator.animate().translationX(x)
                    .setDuration(320)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.6f))
                    .start();
        } else {
            navIndicator.setTranslationX(x);
        }
    }

    private void showPage(final int index) {
        if (index == currentPage) return;
        final View from = pages[currentPage];
        final View to = pages[index];
        final int direction = index > currentPage ? 1 : -1;
        currentPage = index;
        for (int i = 0; i < PAGE_NAMES.length; i++) {
            final Ui.NavIconView icon = navIcons[i];
            final float target = i == index ? 1f : 0f;
            android.animation.ValueAnimator a =
                    android.animation.ValueAnimator.ofFloat(
                            i == index ? 0f : 1f, target);
            a.setDuration(260);
            a.addUpdateListener(new android.animation.ValueAnimator
                    .AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(
                        android.animation.ValueAnimator anim) {
                    icon.setSelectedAmount((Float) anim.getAnimatedValue());
                }
            });
            a.start();
            navLabels[i].setTextColor(i == index ? Ui.ACCENT : Ui.TEXT_3);
        }
        moveIndicator(index, true);
        float shift = Ui.dp(this, 36) * direction;
        to.setVisibility(View.VISIBLE);
        to.setAlpha(0f);
        to.setTranslationX(shift);
        to.animate().alpha(1f).translationX(0f)
                .setDuration(300)
                .setInterpolator(new android.view.animation
                        .DecelerateInterpolator(1.5f))
                .start();
        from.animate().alpha(0f).translationX(-shift * 0.6f)
                .setDuration(220)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        from.setVisibility(View.GONE);
                        from.setAlpha(1f);
                        from.setTranslationX(0f);
                    }
                })
                .start();
        animateEntrance(to);
        refresh();
    }

    /** Staggered fade/rise for the page's top-level blocks. */
    private void animateEntrance(View page) {
        if (!(page instanceof ScrollView)) return;
        View content = ((ScrollView) page).getChildAt(0);
        if (!(content instanceof LinearLayout)) return;
        LinearLayout col = (LinearLayout) content;
        for (int i = 0; i < col.getChildCount(); i++) {
            View child = col.getChildAt(i);
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationY(Ui.dp(this, 18));
            child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(Math.min(i * 55L, 330L))
                    .setDuration(380)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.5f))
                    .start();
        }
    }

    private TextView sectionTitle(String s) {
        TextView t = Ui.text(this, s.toUpperCase(), 13, Ui.TEXT_3, Ui.font(true));
        t.setLetterSpacing(0.12f);
        Ui.margins(t, Ui.dp(this, 4), Ui.dp(this, 28), 0, Ui.dp(this, 10));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = Ui.col(this);
        c.setBackground(Ui.rounded(Ui.CARD, Ui.STROKE, 24, this));
        c.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20));
        return c;
    }

    private LinearLayout brainCard() {
        LinearLayout c = card();

        LinearLayout keyHead = Ui.row(this);
        checkKey = new Ui.CheckView(this);
        keyHead.addView(checkKey, Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        TextView keyTitle = Ui.text(this, "Gemini API key", 16, Ui.TEXT, Ui.fontMedium());
        LinearLayout.LayoutParams keyTitleLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        keyTitleLp.setMargins(Ui.dp(this, 12), 0, 0, 0);
        keyHead.addView(keyTitle, keyTitleLp);
        addFull(c, keyHead);

        TextView keyHelp = Ui.text(this,
                "Free from Google AI Studio (aistudio.google.com → Get API key). "
                        + "Stored only on this phone, sent only to Google.",
                13, Ui.TEXT_2, Ui.font(false));
        keyHelp.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(keyHelp, Ui.dp(this, 36), Ui.dp(this, 6), 0, 0);
        addFull(c, keyHelp);

        keyField = new EditText(this);
        keyField.setHint("Paste your key");
        keyField.setHintTextColor(Ui.TEXT_3);
        keyField.setTextColor(Ui.TEXT);
        keyField.setTextSize(15);
        keyField.setTypeface(Ui.font(false));
        keyField.setSingleLine(true);
        keyField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyField.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 14, this));
        keyField.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        keyField.setText(Store.apiKey(this));
        LinearLayout.LayoutParams keyLp = Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        keyLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 12), 0, 0);
        c.addView(keyField, keyLp);
        keyField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int n) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int n) { }

            @Override
            public void afterTextChanged(Editable s) {
                Store.setApiKey(MainActivity.this, s.toString());
                getSharedPreferences("freefall", MODE_PRIVATE).edit()
                        .putBoolean("models_fetched", false).apply();
                keyStatusOverride = null;
                refresh();
                // Auto-test on save (debounced, so pasting/typing does
                // not fire a request per character).
                ui.removeCallbacks(autoTestKey);
                if (Store.cleanKey(s.toString()).length() >= 20) {
                    ui.postDelayed(autoTestKey, 1000);
                }
            }
        });

        keyStatus = Ui.text(this, "", 13, Ui.GREEN, Ui.fontMedium());
        Ui.margins(keyStatus, Ui.dp(this, 36), Ui.dp(this, 8), 0, 0);
        addFull(c, keyStatus);

        btnTestKey = actionButton("Test key");
        LinearLayout.LayoutParams testLp = Ui.lp(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        testLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 10), 0, 0);
        btnTestKey.setLayoutParams(testLp);
        btnTestKey.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testKey(true);
            }
        });
        c.addView(btnTestKey);

        // Model picker row — selection only, never typing.
        View divider = new View(this);
        divider.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams divLp = Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 16), 0, Ui.dp(this, 16));
        c.addView(divider, divLp);

        LinearLayout modelRow = Ui.row(this);
        modelRow.setPadding(Ui.dp(this, 36), Ui.dp(this, 4), 0, Ui.dp(this, 4));
        modelRow.setBackground(Ui.ripple(Ui.rounded(0x00000000, 0, 14, this), 0x22FFFFFF));
        LinearLayout modelTexts = Ui.col(this);
        TextView modelLabel = Ui.text(this, "MODEL", 11, Ui.TEXT_3, Ui.font(true));
        modelLabel.setLetterSpacing(0.12f);
        modelName = Ui.text(this, Store.modelDisplay(this), 17, Ui.TEXT, Ui.fontMedium());
        Ui.margins(modelName, 0, Ui.dp(this, 3), 0, 0);
        modelSub = Ui.text(this, "Tap to choose", 13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(modelSub, 0, Ui.dp(this, 2), 0, 0);
        addFull(modelTexts, modelLabel);
        addFull(modelTexts, modelName);
        addFull(modelTexts, modelSub);
        modelRow.addView(modelTexts, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView chevron = Ui.text(this, "›", 26, Ui.TEXT_3, Ui.font(false));
        modelRow.addView(chevron);
        modelRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModelPicker();
            }
        });
        addFull(c, modelRow);
        return c;
    }

    private LinearLayout permissionsCard() {
        LinearLayout c = card();
        c.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));

        checkAccess = new Ui.CheckView(this);
        btnAccess = actionButton("Turn on");
        addFull(c, permRow(checkAccess, "Accessibility",
                "Androfall's eyes and hands — sees the screen, taps and types.",
                btnAccess, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        toast("Find Androfall under Installed apps and switch it on.");
                    }
                }));
        c.addView(divider());

        checkOverlay = new Ui.CheckView(this);
        btnOverlay = actionButton("Allow");
        addFull(c, permRow(checkOverlay, "Display over other apps",
                "Lets the cursor float over the app you're using.",
                btnOverlay, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    }
                }));
        c.addView(divider());

        checkMic = new Ui.CheckView(this);
        btnMic = actionButton("Allow");
        addFull(c, permRow(checkMic, "Microphone",
                "So you can command Androfall by speaking.",
                btnMic, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Build.VERSION.SDK_INT >= 31) {
                            requestPermissions(new String[]{
                                    Manifest.permission.RECORD_AUDIO,
                                    Manifest.permission.BLUETOOTH_CONNECT}, 11);
                        } else {
                            requestPermissions(new String[]{
                                    Manifest.permission.RECORD_AUDIO}, 11);
                        }
                    }
                }));
        c.addView(divider());

        checkNotif = new Ui.CheckView(this);
        btnNotif = actionButton("Allow");
        addFull(c, permRow(checkNotif, "Notifications",
                "Shows the Pause / Stop controls while the cursor is on.",
                btnNotif, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 12);
                        }
                    }
                }));
        c.addView(divider());
        // HyperOS survival: without these the system kills the cursor in
        // the background. Battery state is read back from Android;
        // Autostart has no reliable read-back on HyperOS, so after
        // visiting the setting the button becomes "I allowed it" and
        // tapping it (or the circle) ticks the step manually, remembered.
        checkBattery = new Ui.CheckView(this);
        btnBattery = actionButton("Allow");
        addFull(c, permRow(checkBattery, "Battery: no restrictions",
                "Stops HyperOS killing Androfall in the background. "
                        + "Tap the circle if you already allowed it.",
                btnBattery, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (visitedStep("battery") && !batteryDone()) {
                            Store.setManualTick(MainActivity.this, "battery", true);
                            refresh();
                            return;
                        }
                        markVisited("battery");
                        try {
                            Intent i = new Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Exception e) {
                            openAppInfo();
                            toast("Open Battery \u2192 No restrictions.");
                        }
                    }
                }));
        checkBattery.setOnClickListener(manualTickToggle("battery"));
        c.addView(divider());
        checkAutostart = new Ui.CheckView(this);
        btnAutostart = actionButton("Open");
        addFull(c, permRow(checkAutostart, "Autostart (Xiaomi/HyperOS)",
                "Allow Autostart for Androfall, or it may not restart. "
                        + "Tap the circle if you already allowed it.",
                btnAutostart, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (visitedStep("autostart") && !autostartDone()) {
                            Store.setManualTick(MainActivity.this, "autostart", true);
                            refresh();
                            return;
                        }
                        markVisited("autostart");
                        if (!openMiuiAutostart()) {
                            openAppInfo();
                            toast("Turn on Autostart for Androfall.");
                        }
                    }
                }));
        checkAutostart.setOnClickListener(manualTickToggle("autostart"));
        return c;
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams lp = Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        lp.setMargins(Ui.dp(this, 36), 0, 0, 0);
        d.setLayoutParams(lp);
        return d;
    }

    private TextView actionButton(String text) {
        TextView b = Ui.text(this, text, 14, Ui.ACCENT, Ui.fontMedium());
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 9), Ui.dp(this, 16), Ui.dp(this, 9));
        b.setBackground(Ui.ripple(
                Ui.rounded(0x335B6CFF, 0x665B6CFF, 999, this), 0x33FFFFFF));
        return b;
    }

    private LinearLayout permRow(Ui.CheckView check, String title, String sub,
                                 TextView button, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        row.addView(check, Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        LinearLayout texts = Ui.col(this);
        TextView t = Ui.text(this, title, 16, Ui.TEXT, Ui.fontMedium());
        TextView s = Ui.text(this, sub, 13, Ui.TEXT_2, Ui.font(false));
        s.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(s, 0, Ui.dp(this, 3), Ui.dp(this, 10), 0);
        addFull(texts, t);
        addFull(texts, s);
        LinearLayout.LayoutParams textsLp = Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.setMargins(Ui.dp(this, 12), 0, 0, 0);
        row.addView(texts, textsLp);
        button.setOnClickListener(click);
        row.addView(button);
        return row;
    }

    private LinearLayout howCard() {
        LinearLayout c = card();
        String[][] steps = {
                {"1", "Press Start. A small cursor appears over your apps and Androfall starts listening — it stays listening."},
                {"2", "Just speak a command any time — “Open Facebook”, “Scroll down and tap the first video”, “Type hello and send it”. Your words appear live beside the cursor as you talk, and it flies to the spot it taps. Silence is ignored on the phone; only speech is sent to Gemini."},
                {"3", "Watch it work, then it goes back to listening for the next command by itself. If a Gemini model is busy or times out, Androfall switches to another model automatically — you never tap to recover. Tap the cursor only to pause/resume, drag it anywhere, long-press it to close. Say \"stop\" any time."},
        };
        for (int i = 0; i < steps.length; i++) {
            LinearLayout row = Ui.row(this);
            if (i > 0) Ui.margins(row, 0, Ui.dp(this, 16), 0, 0);
            TextView num = Ui.text(this, steps[i][0], 14, Ui.ON_ACCENT, Ui.font(true));
            num.setGravity(Gravity.CENTER);
            num.setBackground(Ui.accentOval());
            row.addView(num, Ui.lp(Ui.dp(this, 28), Ui.dp(this, 28)));
            TextView body = Ui.text(this, steps[i][1], 14, Ui.TEXT_2, Ui.font(false));
            body.setLineSpacing(Ui.dp(this, 3), 1f);
            LinearLayout.LayoutParams bodyLp = Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            bodyLp.setMargins(Ui.dp(this, 14), 0, 0, 0);
            row.addView(body, bodyLp);
            addFull(c, row);
        }
        TextView safety = Ui.text(this,
                "Safety: Androfall stops on password and payment screens, and never types secrets. While the cursor is on the mic stays open (you will see Android's mic indicator) and it uses some battery — long-press the cursor when you are done.",
                13, Ui.TEXT_3, Ui.font(false));
        Ui.margins(safety, Ui.dp(this, 42), Ui.dp(this, 16), 0, 0);
        addFull(c, safety);
        return c;
    }

    // -------------------------------------------------------------- state

    private boolean accessibilityOn() {
        if (AgentService.instance != null) return true;
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName());
    }

    private boolean micOn() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean notifOn() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------- battery / autostart ticks

    private boolean visitedStep(String step) {
        return getSharedPreferences("freefall", MODE_PRIVATE)
                .getBoolean("visited_" + step, false);
    }

    private void markVisited(String step) {
        getSharedPreferences("freefall", MODE_PRIVATE).edit()
                .putBoolean("visited_" + step, true).apply();
    }

    private View.OnClickListener manualTickToggle(final String step) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Store.setManualTick(MainActivity.this, step,
                        !Store.manualTick(MainActivity.this, step));
                refresh();
            }
        };
    }

    private void openAppInfo() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
    }

    /** MIUI/HyperOS autostart screen, when it exists. */
    private boolean openMiuiAutostart() {
        String[][] targets = {
                {"com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity"},
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
                i.setClassName(t[0], t[1]);
                i.putExtra("extra_pkgname", getPackageName());
                startActivity(i);
                return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /** Battery exemption read back from Android, or the manual tick. */
    private boolean batteryDone() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                return true;
            }
        } catch (Exception ignored) {
        }
        return Store.manualTick(this, "battery");
    }

    /**
     * Autostart read-back: HyperOS exposes it only through a hidden
     * AppOps code (10008) on some builds; where that says nothing, the
     * manual "I allowed it" tick is the record. Either way a done step
     * ticks.
     */
    private boolean autostartDone() {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager)
                    getSystemService(Context.APP_OPS_SERVICE);
            if (ops != null) {
                // Hidden int-op overload, via reflection.
                java.lang.reflect.Method m = android.app.AppOpsManager.class
                        .getMethod("checkOpNoThrow", int.class, int.class,
                                String.class);
                int mode = (Integer) m.invoke(ops, 10008,
                        android.os.Process.myUid(), getPackageName());
                if (mode == android.app.AppOpsManager.MODE_ALLOWED) return true;
            }
        } catch (Exception ignored) {
        }
        return Store.manualTick(this, "autostart");
    }

    private String firstMissing() {
        // A missing/bad key no longer blocks starting: on-device local
        // commands work without Gemini. Only permissions block.
        if (!accessibilityOn()) return "Turn on Accessibility for Androfall.";
        if (!Settings.canDrawOverlays(this)) return "Allow “Display over other apps”.";
        if (!micOn()) return "Allow the microphone.";
        return null;
    }

    private interface PageBuilder { View build(); }

    /** One broken page must never stop the app opening. */
    private View safePage(PageBuilder b) {
        try {
            return b.build();
        } catch (Throwable t) {
            AndrofallApp.recordCrash(this, t);
            LinearLayout page = Ui.col(this);
            page.setPadding(Ui.dp(this, 22), Ui.dp(this, 26),
                    Ui.dp(this, 22), Ui.dp(this, 24));
            addFull(page, Ui.text(this, "This page hit a problem",
                    22, Ui.TEXT, Ui.font(true)));
            TextView detail = Ui.text(this, String.valueOf(t),
                    14, Ui.TEXT_2, Ui.font(false));
            Ui.margins(detail, 0, Ui.dp(this, 10), 0, 0);
            addFull(page, detail);
            return pageScroll(page, false);
        }
    }

    /** Minimal screen if the whole UI build fails: app still opens. */
    private void fallbackUi(Throwable t) {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 24), Ui.dp(this, 48),
                Ui.dp(this, 24), Ui.dp(this, 24));
        addFull(root, Ui.text(this, "Androfall", 30, Ui.TEXT, Ui.font(true)));
        TextView msg = Ui.text(this,
                "Androfall hit a problem opening, but it did not crash. "
                        + "Send Master/Muse this error:\n\n" + t,
                15, Ui.TEXT_2, Ui.font(false));
        Ui.margins(msg, 0, Ui.dp(this, 14), 0, 0);
        addFull(root, msg);
        setContentView(root);
    }

    private void refresh() {
        try {
            refreshInner();
        } catch (Throwable t) {
            AndrofallApp.recordCrash(this, t);
        }
    }

    private void refreshInner() {
        String key = Store.apiKey(this);
        boolean hasKey = !key.isEmpty();
        int keyState = KeyGate.state(this, key);
        String shapeWarning = Store.keyShapeWarning(key);
        checkKey.setDone(hasKey && keyState != KeyGate.INVALID
                && shapeWarning == null);
        if (keyStatusOverride != null) {
            keyStatus.setText(keyStatusOverride);
            keyStatus.setTextColor(keyStatusColorOverride);
        } else if (!hasKey) {
            keyStatus.setText("");
        } else if (keyState == KeyGate.INVALID) {
            keyStatus.setText(KeyGate.INVALID_MESSAGE + ". "
                    + "Local commands still work.");
            keyStatus.setTextColor(Ui.RED);
        } else if (shapeWarning != null) {
            keyStatus.setText(shapeWarning);
            keyStatus.setTextColor(Ui.RED);
        } else if (keyState == KeyGate.VALID) {
            keyStatus.setText("Key works ✓ Gemini accepted it");
            keyStatus.setTextColor(Ui.GREEN);
        } else {
            keyStatus.setText("Saved on this phone — tap Test key to check it");
            keyStatus.setTextColor(Ui.TEXT_2);
        }
        btnTestKey.setVisibility(hasKey ? View.VISIBLE : View.GONE);
        btnTestKey.setText(testingKey ? "Testing…" : "Test key");
        modelName.setText(Store.modelDisplay(this));
        modelSub.setText(keyState == KeyGate.VALID
                ? "Tap to choose · loaded from your key"
                : hasKey ? "Tap to choose"
                : "Tap to choose · add a key to load live models");

        boolean access = accessibilityOn();
        checkAccess.setDone(access);
        btnAccess.setVisibility(access ? View.GONE : View.VISIBLE);
        boolean overlay = Settings.canDrawOverlays(this);
        checkOverlay.setDone(overlay);
        btnOverlay.setVisibility(overlay ? View.GONE : View.VISIBLE);
        boolean mic = micOn();
        checkMic.setDone(mic);
        btnMic.setVisibility(mic ? View.GONE : View.VISIBLE);
        boolean notif = notifOn();
        checkNotif.setDone(notif);
        btnNotif.setVisibility(notif ? View.GONE : View.VISIBLE);

        // Re-checked on every resume: returning from Settings ticks
        // the step the moment it is actually done.
        boolean battery = batteryDone();
        checkBattery.setDone(battery);
        btnBattery.setVisibility(battery ? View.GONE : View.VISIBLE);
        btnBattery.setText(visitedStep("battery") ? "I allowed it" : "Allow");
        boolean autostart = autostartDone();
        checkAutostart.setDone(autostart);
        btnAutostart.setVisibility(autostart ? View.GONE : View.VISIBLE);
        btnAutostart.setText(visitedStep("autostart") ? "I allowed it" : "Open");

        String missing = firstMissing();
        boolean ready = missing == null;
        startButton.setAlpha(ready ? 1f : 0.45f);
        if (OverlayService.running) {
            startButton.setVisibility(View.GONE);
            startHint.setText("");
            startHint.setVisibility(View.GONE);
            stopButton.setVisibility(View.VISIBLE);
        } else {
            startButton.setVisibility(View.VISIBLE);
            startButton.setText("Start Androfall");
            String hint = ready
                    ? KeyGate.isInvalid(this, Store.apiKey(this))
                    ? "Gemini key not valid — local commands work; paste a "
                    + "correct key for screen tasks."
                    : ""
                    : missing;
            startHint.setText(hint);
            startHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
            stopButton.setVisibility(View.GONE);
        }
        if (homeDrop != null) {
            homeDrop.setListening(OverlayService.running);
            homeStatus.setText(OverlayService.running
                    ? "Androfall is listening"
                    : ready ? "Tap to start listening"
                    : "A little setup first");
            String keyChip = keyState == KeyGate.VALID ? "Key works \u2713"
                    : keyState == KeyGate.INVALID ? "Key not valid"
                    : hasKey ? "Key saved" : "No key yet";
            homeChips.setText(keyChip + "   ·   "
                    + (ready ? "Permissions done \u2713"
                    : "Permissions needed") + "   ·   "
                    + Store.modelDisplay(this));
        }
        renderLog();
    }

    private void renderLog() {
        List<String> lines = LogBook.lines();
        if (lines.isEmpty()) {
            logView.setText("Nothing yet. Start Androfall and speak a command.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, lines.size() - 10);
        for (int i = from; i < lines.size(); i++) {
            if (i > from) sb.append("\n");
            sb.append(lines.get(i));
        }
        logView.setText(sb.toString());
        if (lastCommand != null) {
            String last = null;
            for (int i = lines.size() - 1; i >= 0; i--) {
                String line = lines.get(i);
                if (line.startsWith("Heard on-device:")
                        || line.startsWith("Gemini heard:")) {
                    last = line;
                    break;
                }
            }
            if (last != null) lastCommand.setText("Last: " + last);
        }
    }

    private String fullLog() {
        StringBuilder sb = new StringBuilder();
        String version = "0.0.9";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0)
                    .versionName;
        } catch (Exception ignored) {
        }
        sb.append("Androfall ").append(version).append(" log\n");
        sb.append("Model: ").append(Store.model(this)).append("\n\n");
        for (String line : LogBook.lines()) sb.append(line).append("\n");
        return sb.toString();
    }

    @Override
    public void onLog(String line) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                renderLog();
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        refresh();
    }

    // -------------------------------------------------------------- actions

    private void onStartPressed() {
        if (OverlayService.running) {
            toast("Androfall is already listening — just speak.");
            moveTaskToBack(true);
            return;
        }
        String missing = firstMissing();
        if (missing != null) {
            toast(missing);
            return;
        }
        OverlayService.start(this, OverlayService.ACTION_START);
        moveTaskToBack(true);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 600);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------- model picker

    private void maybeFetchModels(final boolean force) {
        String key = Store.apiKey(this);
        if (key.isEmpty()) return;
        if (KeyGate.isInvalid(this, key)) {
            if (force) toast(KeyGate.INVALID_MESSAGE + ".");
            return; // known-bad key: no retry spam on every resume
        }
        boolean fetched = getSharedPreferences("freefall", MODE_PRIVATE)
                .getBoolean("models_fetched", false);
        if (fetched && !force) return;
        testKey(force);
    }

    /**
     * Test the saved key with one cheap ListModels call: green when
     * Google accepts it (models load too), red plain words when the key
     * is refused, amber when the network cannot answer. A refused key
     * trips the gate — Gemini stays off until a correct key is saved,
     * and setup says so instead of retrying forever.
     */
    private void testKey(final boolean manual) {
        final String key = Store.apiKey(this);
        if (key.isEmpty() || testingKey) return;
        String shapeWarning = Store.keyShapeWarning(key);
        if (shapeWarning != null && key.length() < 20) {
            keyStatusOverride = shapeWarning;
            keyStatusColorOverride = Ui.RED;
            refresh();
            return;
        }
        if (manual) KeyGate.allowRetest(this, key);
        if (!manual && KeyGate.isInvalid(this, key)) return;
        testingKey = true;
        keyStatusOverride = "Testing key…";
        keyStatusColorOverride = Ui.TEXT_2;
        refresh();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final BrainProvider.ModelsResult res =
                        new GeminiClient(MainActivity.this).listModels(key);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        testingKey = false;
                        if (!key.equals(Store.apiKey(MainActivity.this))) {
                            refresh(); // key changed while testing
                            return;
                        }
                        if (res.models != null && !res.models.isEmpty()) {
                            Store.cacheModels(MainActivity.this, res.models);
                            GeminiClient.setModelChain(res.models);
                            getSharedPreferences("freefall", MODE_PRIVATE).edit()
                                    .putBoolean("models_fetched", true).apply();
                            boolean found = false;
                            for (Store.Model m : res.models) {
                                if (m.id.equals(Store.model(MainActivity.this))) {
                                    found = true;
                                }
                            }
                            if (!found) {
                                Store.Model first = res.models.get(0);
                                Store.setModel(MainActivity.this, first.id,
                                        first.displayName);
                            }
                            keyStatusOverride = "Key works \u2713 Gemini accepted it";
                            keyStatusColorOverride = Ui.GREEN;
                            LogBook.add("Gemini key tested: works \u2713");
                        } else if (res.keyInvalid) {
                            keyStatusOverride = KeyGate.INVALID_MESSAGE + ". "
                                    + "Local commands still work.";
                            keyStatusColorOverride = Ui.RED;
                        } else {
                            keyStatusOverride = "Could not test the key ("
                                    + (res.shortError != null ? res.shortError
                                    : "network problem")
                                    + ") — key saved, tap Test key to retry.";
                            keyStatusColorOverride = Ui.ACCENT;
                        }
                        refresh();
                    }
                });
            }
        }, "freefall-key-test").start();
    }

    private void showModelPicker() {
        maybeFetchModels(true);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = Ui.col(this);
        sheet.setBackground(Ui.rounded(Ui.CARD, Ui.STROKE, 28, this));
        sheet.setPadding(Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 14));

        TextView title = Ui.text(this, "Choose model", 20, Ui.TEXT, Ui.font(true));
        sheet.addView(title);
        TextView sub = Ui.text(this, Store.apiKey(this).isEmpty()
                        ? "Add your API key and Androfall loads the live list from Gemini."
                        : "Live from Gemini for your key. Fast models suit screen control best.",
                13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(sub, 0, Ui.dp(this, 6), 0, Ui.dp(this, 14));
        sheet.addView(sub);

        ScrollView listScroll = new ScrollView(this);
        LinearLayout list = Ui.col(this);
        String selected = Store.model(this);
        for (final Store.Model m : Store.cachedModels(this)) {
            boolean isSel = m.id.equals(selected);
            LinearLayout row = Ui.row(this);
            row.setPadding(Ui.dp(this, 16), Ui.dp(this, 13), Ui.dp(this, 16), Ui.dp(this, 13));
            row.setBackground(Ui.ripple(
                    Ui.rounded(isSel ? 0x335B6CFF : 0x00000000,
                            isSel ? 0x665B6CFF : 0, 16, this), 0x22FFFFFF));
            LinearLayout texts = Ui.col(this);
            texts.addView(Ui.text(this, m.displayName, 16,
                    isSel ? Ui.ACCENT : Ui.TEXT, Ui.fontMedium()));
            TextView id = Ui.text(this, m.id, 12, Ui.TEXT_3, Ui.font(false));
            Ui.margins(id, 0, Ui.dp(this, 2), 0, 0);
            texts.addView(id);
            row.addView(texts, Ui.lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (isSel) row.addView(Ui.text(this, "✓", 18, Ui.ACCENT, Ui.font(true)));
            Ui.margins(row, 0, 0, 0, Ui.dp(this, 6));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Store.setModel(MainActivity.this, m.id, m.displayName);
                    GeminiClient.userPickedModel(m.id);
                    dialog.dismiss();
                    refresh();
                }
            });
            list.addView(row);
        }
        listScroll.addView(list);
        sheet.addView(listScroll, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 380)));

        TextView close = Ui.text(this, "Close", 15, Ui.TEXT_2, Ui.fontMedium());
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 10));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        sheet.addView(close);

        dialog.setContentView(sheet);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
        }
        dialog.show();
    }

    private void showTypeDialog() {
        String missing = firstMissing();
        if (missing != null) {
            toast(missing);
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = Ui.col(this);
        sheet.setBackground(Ui.rounded(Ui.CARD, Ui.STROKE, 28, this));
        sheet.setPadding(Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 18));
        sheet.addView(Ui.text(this, "Type a command", 19, Ui.TEXT, Ui.font(true)));
        TextView sub = Ui.text(this, "Speaking is the main way — this is just a fallback.",
                13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(sub, 0, Ui.dp(this, 6), 0, Ui.dp(this, 14));
        sheet.addView(sub);

        final EditText input = new EditText(this);
        input.setHint("e.g. Open Facebook");
        input.setHintTextColor(Ui.TEXT_3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(16);
        input.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 14, this));
        input.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        sheet.addView(input, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView go = Ui.text(this, "Do it", 16, Ui.ON_ACCENT, Ui.font(true));
        go.setGravity(Gravity.CENTER);
        go.setPadding(0, Ui.dp(this, 15), 0, Ui.dp(this, 15));
        go.setBackground(Ui.ripple(Ui.accentGradient(16, this), 0x33FFFFFF));
        Ui.margins(go, 0, Ui.dp(this, 16), 0, 0);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cmd = input.getText().toString().trim();
                if (cmd.isEmpty()) return;
                dialog.dismiss();
                Intent i = new Intent(MainActivity.this, OverlayService.class)
                        .setAction(OverlayService.ACTION_COMMAND)
                        .putExtra(OverlayService.EXTRA_COMMAND, cmd);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
                moveTaskToBack(true);
            }
        });
        sheet.addView(go, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(sheet);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            win.setAttributes(lp);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
    }
}
