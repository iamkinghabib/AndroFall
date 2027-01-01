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
    private TextView btnBattery, btnAutostart;
    private Craft.ProgressButton btnTestKey;
    private Craft.Skeleton apiSkeleton;
    private Craft.SquashToggle toggleBattery, toggleAutostart;
    private Ui.CheckView checkSetupKey;
    private TextView btnSetupKey, setupKeySub, btnStartNoKey;
    private boolean testingKey = false;
    private String keyStatusOverride = null;
    private int keyStatusColorOverride = 0;
    private final Runnable autoTestKey = new Runnable() {
        @Override
        public void run() {
            addApi(false);
        }
    };
    private TextView startButton;
    private TextView startHint;
    private TextView stopButton;
    private TextView bankButton;
    private LinearLayout apiList;
    private EditText baseUrlField;
    private String apiListSig = "";
    /** Last known setup-complete state; null until first refresh. */
    private Boolean setupCompleteState = null;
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
                    // Pre-warm on-device speech while he does setup.
                    VoskStt.get(MainActivity.this)
                            .initAsync(VoskStt.appPhrases(MainActivity.this));
                } catch (Throwable ignored) { }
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

    // Bottom nav order (Master's): Setup, Activity, Home, Model, Options.
    private static final int PAGE_SETUP = 0, PAGE_ACTIVITY = 1,
            PAGE_HOME = 2, PAGE_MODEL = 3, PAGE_OPTIONS = 4;
    private static final String[] PAGE_NAMES =
            {"Setup", "Activity", "Home", "Model", "Options"};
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
        pages[PAGE_OPTIONS] = safePage(new PageBuilder() {
            public View build() { return optionsPage(); } });
        for (View page : pages) {
            page.setVisibility(View.GONE);
            pageHost.addView(page, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }
        // Fresh setup: land on Setup (key + permissions in order),
        // not Home, so nothing is skipped.
        int first = firstMissing() != null ? PAGE_SETUP : PAGE_HOME;
        currentPage = first;
        pages[first].setVisibility(View.VISIBLE);

        root.addView(bottomNav());
        setContentView(root);
        animateEntrance(pages[first]);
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
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 24),
                Ui.dp(this, 20), Ui.dp(this, 24));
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
        t.setLetterSpacing(-0.015f);
        Ui.margins(t, 0, Ui.dp(this, 20), 0, 0);
        addFull(head, t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 15, Ui.TEXT_2, Ui.font(false));
            s.setLineSpacing(Ui.dp(this, 3), 1f);
            Ui.margins(s, 0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            addFull(head, s);
        }
        return head;
    }

    private View homePage() {
        LinearLayout page = Ui.col(this);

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
        View bottomSpacer = new View(this);
        page.addView(bottomSpacer, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        startButton = Ui.text(this, "Start", 18, Ui.ON_ACCENT,
                Ui.font(true));
        startButton.setGravity(Gravity.CENTER);
        startButton.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 18));
        startButton.setBackground(Ui.ripple(Ui.accentGradient(20, this),
                0x33FFFFFF));
        Ui.pressable(startButton);
        startButton.setMinHeight(Ui.dp(this, 58));
        Ui.margins(startButton, 0, Ui.dp(this, 16), 0, Ui.dp(this, 4));
        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartPressed();
            }
        });
        page.addView(startButton, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        stopButton = Ui.text(this, "Stop the cursor", 15, Ui.RED,
                Ui.fontMedium());
        stopButton.setGravity(Gravity.CENTER);
        stopButton.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        stopButton.setBackground(Ui.ripple(
                Ui.rounded(Ui.CARD, Ui.STROKE, 16, this), 0x22FFFFFF));
        Ui.pressable(stopButton);
        stopButton.setMinHeight(Ui.dp(this, 54));
        Ui.margins(stopButton, 0, Ui.dp(this, 16), 0, Ui.dp(this, 4));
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

        return pageScroll(page, false);
    }

    private View setupPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Setup", ""));
        addFull(page, setupKeyCard());
        LinearLayout permWrap = Ui.col(this);
        Ui.margins(permWrap, 0, Ui.dp(this, 16), 0, 0);
        addFull(permWrap, permissionsCard());
        addFull(page, permWrap);
        btnStartNoKey = Ui.text(this, "Start without API key (local commands)",
                15, Ui.ACCENT, Ui.fontMedium());
        btnStartNoKey.setGravity(Gravity.CENTER);
        btnStartNoKey.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        btnStartNoKey.setBackground(Ui.ripple(
                Ui.rounded(Ui.CARD, Ui.STROKE, 16, this), 0x22FFFFFF));
        Ui.pressable(btnStartNoKey);
        Ui.margins(btnStartNoKey, 0, Ui.dp(this, 16), 0, 0);
        btnStartNoKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startWithoutKey(); }
        });
        addFull(page, btnStartNoKey);
        return pageScroll(page);
    }

    /**
     * For disabled / hands-free users + own-work automation:
     * assistive tolerance, spoken status, high contrast, custom
     * shortcut phrases, privacy exclude list. Reduced motion follows
     * the system setting automatically.
     */
    private LinearLayout accessibilityCard() {
        LinearLayout c = card();
        addFull(c, Ui.text(this, "Hands-free & accessibility", 16,
                Ui.TEXT, Ui.fontMedium()));
        TextView help = Ui.text(this,
                "Voice-only start/stop, steadier pointer, spoken status. "
                        + "Reduced motion follows your phone setting.",
                13, Ui.TEXT_2, Ui.font(false));
        help.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(help, 0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        addFull(c, help);
        final TextView langBtn = actionButton(
                "Speaking language: " + Store.languageDisplay(this));
        langBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String[] names = new String[Store.LANGUAGES.length];
                int sel = 0;
                for (int i = 0; i < Store.LANGUAGES.length; i++) {
                    names[i] = Store.LANGUAGES[i][1];
                    if (Store.LANGUAGES[i][0].equals(
                            Store.language(MainActivity.this))) sel = i;
                }
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("Speaking language")
                        .setSingleChoiceItems(names, sel,
                                new android.content.DialogInterface
                                        .OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                Store.setLanguage(MainActivity.this,
                                        Store.LANGUAGES[w][0]);
                                langBtn.setText("Speaking language: "
                                        + Store.LANGUAGES[w][1]);
                                d.dismiss();
                            }
                        }).show();
            }
        });
        addFull(c, langBtn);
        TextView langHelp = Ui.text(this,
                "Bangla, Hindi, English and many more. On-device "
                        + "listening is English only; other languages "
                        + "are heard by your AI brain (needs its key).",
                13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(langHelp, 0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        addFull(c, langHelp);
        final TextView onlyBtn = actionButton(
                "I will only speak: " + Store.languagesSetDisplay(this));
        onlyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final int n = Store.LANGUAGES.length - 1; // skip auto
                final String[] names = new String[n + 1];
                final boolean[] checked = new boolean[n + 1];
                names[0] = "Select all languages";
                java.util.List<String> set =
                        Store.languagesSet(MainActivity.this);
                checked[0] = set.size() >= n;
                for (int i = 0; i < n; i++) {
                    names[i + 1] = Store.LANGUAGES[i + 1][1];
                    checked[i + 1] = set.contains(Store.LANGUAGES[i + 1][0]);
                }
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("I will only speak these languages")
                        .setMultiChoiceItems(names, checked,
                                new android.content.DialogInterface
                                        .OnMultiChoiceClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d,
                                    int w, boolean on) {
                                checked[w] = on;
                                if (w == 0) {
                                    for (int i = 1; i < checked.length; i++) {
                                        checked[i] = on;
                                        ((android.app.AlertDialog) d)
                                                .getListView()
                                                .setItemChecked(i, on);
                                    }
                                }
                            }
                        })
                        .setPositiveButton("Save",
                                new android.content.DialogInterface
                                        .OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                java.util.List<String> codes =
                                        new java.util.ArrayList<String>();
                                for (int i = 1; i < checked.length; i++) {
                                    if (checked[i]) {
                                        codes.add(Store.LANGUAGES[i][0]);
                                    }
                                }
                                // All selected = auto-detect any.
                                if (codes.size() >= n) codes.clear();
                                Store.setLanguagesSet(MainActivity.this, codes);
                                onlyBtn.setText("I will only speak: "
                                        + Store.languagesSetDisplay(
                                                MainActivity.this));
                                langBtn.setText("Speaking language: "
                                        + Store.languageDisplay(
                                                MainActivity.this));
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });
        addFull(c, onlyBtn);
        addFull(c, toggleRow("Steady pointer (tremor-friendly)",
                "Longer pauses, slower continuous actions — drift "
                        + "never cancels your command.",
                "assistive_tolerance"));
        addFull(c, toggleRow("High contrast labels",
                "Stronger label contrast beside the pointer.",
                "high_contrast"));

        TextView scLabel = Ui.text(this, "SHORTCUT PHRASE = WORKFLOW",
                11, Ui.TEXT_3, Ui.font(true));
        scLabel.setLetterSpacing(0.12f);
        Ui.margins(scLabel, 0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        addFull(c, scLabel);
        final EditText phrase = field("Short phrase, e.g. morning routine");
        addFull(c, phrase);
        final EditText workflow = field(
                "Workflow, e.g. open Gmail then show unread mail");
        Ui.margins(workflow, 0, Ui.dp(this, 8), 0, 0);
        addFull(c, workflow);
        final TextView scList = Ui.text(this, shortcutListText(), 13,
                Ui.TEXT_2, Ui.font(false));
        TextView addSc = actionButton("Save shortcut");
        Ui.margins(addSc, 0, Ui.dp(this, 10), 0, 0);
        addSc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = phrase.getText().toString().trim();
                String w = workflow.getText().toString().trim();
                if (p.isEmpty() || w.isEmpty()) {
                    toast("Type a phrase and its workflow.");
                    return;
                }
                Store.addShortcut(MainActivity.this, p, w);
                phrase.setText("");
                workflow.setText("");
                scList.setText(shortcutListText());
                toast("Shortcut saved — just say \"" + p + "\".");
            }
        });
        addFull(c, addSc);
        Ui.margins(scList, 0, Ui.dp(this, 8), 0, 0);
        addFull(c, scList);

        TextView exLabel = Ui.text(this, "PRIVACY — NEVER LOOK AT THESE APPS",
                11, Ui.TEXT_3, Ui.font(true));
        exLabel.setLetterSpacing(0.12f);
        Ui.margins(exLabel, 0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        addFull(c, exLabel);
        final EditText excluded = field(
                "App package fragments, comma separated, e.g. bank, hsbc");
        excluded.setText(Store.excludedApps(this));
        addFull(c, excluded);
        TextView saveEx = actionButton("Save exclude list");
        Ui.margins(saveEx, 0, Ui.dp(this, 10), 0, 0);
        saveEx.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Store.setExcludedApps(MainActivity.this,
                        excluded.getText().toString());
                toast("Exclude list saved. Those apps are never read.");
            }
        });
        addFull(c, saveEx);
        return c;
    }

    private String shortcutListText() {
        java.util.Map<String, String> map = Store.shortcuts(this);
        if (map.isEmpty()) return "No shortcuts yet.";
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("“").append(e.getKey()).append("” → ")
                    .append(e.getValue());
        }
        return sb.toString();
    }

    private EditText field(String hint) {
        EditText f = new EditText(this);
        f.setHint(hint);
        f.setHintTextColor(Ui.TEXT_3);
        f.setTextColor(Ui.TEXT);
        f.setTextSize(14);
        f.setTypeface(Ui.font(false));
        f.setSingleLine(true);
        f.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 14, this));
        f.setPadding(Ui.dp(this, 16), Ui.dp(this, 12),
                Ui.dp(this, 16), Ui.dp(this, 12));
        return f;
    }

    private LinearLayout toggleRow(String title, String sub,
                                   final String prefKey) {
        return toggleRow(title, sub, prefKey, false);
    }

    private LinearLayout toggleRow(String title, String sub,
                                   final String prefKey, boolean def) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        LinearLayout texts = Ui.col(this);
        addFull(texts, Ui.text(this, title, 15, Ui.TEXT,
                Ui.fontMedium()));
        TextView s = Ui.text(this, sub, 13, Ui.TEXT_2, Ui.font(false));
        s.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(s, 0, Ui.dp(this, 2), Ui.dp(this, 10), 0);
        addFull(texts, s);
        row.addView(texts, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final Craft.SquashToggle toggle = new Craft.SquashToggle(this);
        toggle.setOn(Store.prefBool(this, prefKey, def), false);
        toggle.setOnToggle(new Runnable() {
            @Override public void run() {
                Store.setPrefBool(MainActivity.this, prefKey,
                        toggle.isOn());
            }
        });
        row.addView(toggle, Ui.lp(Ui.dp(this, 52), Ui.dp(this, 30)));
        return row;
    }

    /** Gemini key is step one of fresh setup, not a hidden extra. */
    private LinearLayout setupKeyCard() {
        LinearLayout c = card();
        c.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));
        checkSetupKey = new Ui.CheckView(this);
        btnSetupKey = actionButton("Add key");
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        row.addView(checkSetupKey, Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        LinearLayout texts = Ui.col(this);
        addFull(texts, Ui.text(this, "API key", 16, Ui.TEXT, Ui.fontMedium()));
        setupKeySub = Ui.text(this, "Paste any API key — Androfall detects it.",
                13, Ui.TEXT_2, Ui.font(false));
        setupKeySub.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(setupKeySub, 0, Ui.dp(this, 3), Ui.dp(this, 10), 0);
        addFull(texts, setupKeySub);
        LinearLayout.LayoutParams textsLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.setMargins(Ui.dp(this, 12), 0, 0, 0);
        row.addView(texts, textsLp);
        btnSetupKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPage(PAGE_MODEL); }
        });
        row.addView(btnSetupKey);
        addFull(c, row);
        return c;
    }

    private View modelPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Model", ""));
        addFull(page, brainCard());
        return pageScroll(page);
    }

    private View activityPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Activity", ""));
        LinearLayout logCard = card();
        logView = Ui.text(this,
                "Nothing yet.",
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

    private View optionsPage() {
        LinearLayout page = Ui.col(this);
        addFull(page, pageHeader("Options", ""));
        LinearLayout c = card();
        final TextView bank = actionButton("Pause for banking");
        bank.setMinHeight(Ui.dp(this, 54));
        bank.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pauseForBanking(); }
        });
        addFull(c, bank);
        TextView bankHelp = Ui.text(this,
                "Stops cursor + listening and turns Accessibility off "
                        + "so your banking app can open.",
                13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(bankHelp, 0, Ui.dp(this, 6), 0, Ui.dp(this, 14));
        addFull(c, bankHelp);
        final TextView modeBtn = actionButton("Mode: " + modeLabel());
        modeBtn.setMinHeight(Ui.dp(this, 54));
        modeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String[] modes = {"drive", "guide", "dryrun", "background"};
                final String[] names = {"Drive — do it for me",
                        "Guide — show me, never click",
                        "Dry-run — say what you would do, do nothing",
                        "Background — work without the cursor"};
                int sel = 0;
                for (int i = 0; i < modes.length; i++) {
                    if (modes[i].equals(Store.mode(MainActivity.this))) sel = i;
                }
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("Mode")
                        .setSingleChoiceItems(names, sel,
                                new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                Store.setMode(MainActivity.this, modes[w]);
                                modeBtn.setText("Mode: " + modeLabel());
                                d.dismiss();
                            }
                        }).show();
            }
        });
        addFull(c, modeBtn);
        Ui.margins(modeBtn, 0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        addFull(c, toggleRow("Speak replies",
                "Replies spoken aloud on-device. Live translate "
                        + "always speaks when you command it.",
                "speak_replies", true));
        addFull(c, toggleRow("Speak status aloud",
                "Queued / guide status spoken, not only shown.",
                "speak_status"));
        addFull(page, c);
        LinearLayout a11yWrap = Ui.col(this);
        Ui.margins(a11yWrap, 0, Ui.dp(this, 16), 0, 0);
        addFull(a11yWrap, accessibilityCard());
        addFull(page, a11yWrap);
        LinearLayout aboutHead = Ui.col(this);
        Ui.margins(aboutHead, 0, Ui.dp(this, 22), 0, 0);
        addFull(aboutHead, pageHeader("About", ""));
        addFull(page, aboutHead);
        aboutContent(page);
        return pageScroll(page);
    }

    private String modeLabel() {
        String m = Store.mode(this);
        if (m.equals("guide")) return "Guide";
        if (m.equals("dryrun")) return "Dry-run";
        if (m.equals("background")) return "Background";
        return "Drive";
    }

    private void aboutContent(LinearLayout page) {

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
                "Built with Muse · github.com/iamkinghabib",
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

        addFull(page, sectionTitle("Credits"));
        LinearLayout credits = card();
        credits.setPadding(Ui.dp(this, 20), Ui.dp(this, 8),
                Ui.dp(this, 20), Ui.dp(this, 8));
        String[][] rows = {
                {"Freefall (upstream)", "Walid Boulanouar — original design, companion idea, "
                        + "companion behaviour (MIT)",
                        "https://github.com/walidboulanouar/freefall"},
                {"Skydive (OpenAI)", "Voice cursor companion concept "
                        + "Androfall brings to Android",
                        "https://openai.com"},
                {"Google Voice Access", "Hands-free accessibility "
                        + "lessons: instant local commands, clear "
                        + "listening feedback",
                        "https://play.google.com/store/apps/details?id=com.google.android.apps.accessibility.voiceaccess"},
                {"Material 3 (Google)", "Spacing, touch targets, "
                        + "typography and elevation guidance",
                        "https://m3.material.io"},
                {"Skyfall", "Android-agent ideas: search routing, "
                        + "set-of-mark, key vault (MIT)",
                        "https://github.com/MuhammadAashirAslam/Skyfall"},
                {"SkyPilot", "Android-agent ideas: event-driven settle "
                        + "waits (MIT)",
                        "https://github.com/nawalmnit/SkyPilot"},
                {"Vosk", "On-device speech recognition (Apache-2.0)",
                        "https://alphacephei.com/vosk/"},
                {"Google Gemini", "Planning brain + speech-to-text "
                        + "verification (your own API key)",
                        "https://aistudio.google.com"},
                {"OpenAI", "ChatGPT API brain (your own API key)",
                        "https://platform.openai.com"},
                {"Anthropic Claude", "Claude API brain (your own API key)",
                        "https://console.anthropic.com"},
                {"DeepSeek · OpenRouter · Groq · Mistral · xAI Grok · "
                        + "Together · Qwen · Kimi",
                        "More API brains, auto-detected from your key",
                        "https://openrouter.ai"},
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
                "Open source (MIT). Not affiliated with OpenAI, Anthropic, Google, or Skydive.",
                14, Ui.TEXT_2, Ui.font(false));
        aboutBody.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(aboutBody, 0, Ui.dp(this, 8), 0, 0);
        addFull(about, aboutBody);
        addFull(page, about);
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
            item.setMinimumHeight(Ui.dp(this, 56));
            item.addView(navIcons[i], Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
            navLabels[i] = Ui.text(this, PAGE_NAMES[i], 12,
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
            // 4. Tap pill glide: pill springs to the tapped tab,
            // stretching mid-flight, settling with a soft overshoot.
            Craft.haptic(navIndicator);
            navIndicator.animate().translationX(x)
                    .scaleX(1.35f)
                    .setDuration(300)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.8f))
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            navIndicator.animate().scaleX(1f)
                                    .setDuration(240)
                                    .setInterpolator(new android.view.animation
                                            .OvershootInterpolator(2.4f))
                                    .start();
                        }
                    })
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
        c.setBackground(Ui.rounded(Ui.CARD, Ui.STROKE, 20, this));
        c.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20));
        c.setElevation(Ui.dp(this, 3)); // M3 elevated card, soft depth
        return c;
    }

    private LinearLayout brainCard() {
        LinearLayout c = card();

        LinearLayout keyHead = Ui.row(this);
        checkKey = new Ui.CheckView(this);
        keyHead.addView(checkKey, Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        TextView keyTitle = Ui.text(this, "Saved APIs", 16, Ui.TEXT,
                Ui.fontMedium());
        LinearLayout.LayoutParams keyTitleLp = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        keyTitleLp.setMargins(Ui.dp(this, 12), 0, 0, 0);
        keyHead.addView(keyTitle, keyTitleLp);
        addFull(c, keyHead);

        TextView keyHelp = Ui.text(this,
                "Working APIs only, best first. If one stops working, "
                        + "another takes over by itself. Speech check "
                        + "stays Gemini/on-device.",
                13, Ui.TEXT_2, Ui.font(false));
        keyHelp.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(keyHelp, Ui.dp(this, 36), Ui.dp(this, 6), 0, 0);
        addFull(c, keyHelp);

        // 5. Skeleton handoff: shimmer rows in the API rows' layout
        // while a key is being checked, then real rows take their place.
        apiSkeleton = new Craft.Skeleton(this, 2);
        apiSkeleton.setVisibility(View.GONE);
        LinearLayout.LayoutParams skLp = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 112));
        skLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 10), 0, 0);
        c.addView(apiSkeleton, skLp);
        apiList = Ui.col(this);
        Ui.margins(apiList, Ui.dp(this, 36), Ui.dp(this, 10), 0, 0);
        addFull(c, apiList);

        // Add an API: paste any key, Androfall scans + detects it.
        TextView addLabel = Ui.text(this, "ADD API KEY", 11, Ui.TEXT_3,
                Ui.font(true));
        addLabel.setLetterSpacing(0.12f);
        Ui.margins(addLabel, Ui.dp(this, 36), Ui.dp(this, 18), 0, 0);
        addFull(c, addLabel);
        TextView addHelp = Ui.text(this,
                "Paste a Gemini, OpenAI, Claude, DeepSeek, OpenRouter, "
                        + "Groq, Mistral, Grok, Together, Qwen or Kimi key. "
                        + "It is tested first — models show only after it "
                        + "works, only what your key unlocks.",
                13, Ui.TEXT_2, Ui.font(false));
        addHelp.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(addHelp, Ui.dp(this, 36), Ui.dp(this, 6), 0, 0);
        addFull(c, addHelp);

        keyField = new EditText(this);
        keyField.setHint("Paste API key");
        keyField.setHintTextColor(Ui.TEXT_3);
        keyField.setTextColor(Ui.TEXT);
        keyField.setTextSize(15);
        keyField.setTypeface(Ui.font(false));
        keyField.setSingleLine(true);
        keyField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyField.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 14, this));
        keyField.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout.LayoutParams keyLp = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        keyLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 12), 0, 0);
        c.addView(keyField, keyLp);
        keyField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int n) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int n) { }
            @Override
            public void afterTextChanged(Editable s) {
                keyStatusOverride = null;
                ui.removeCallbacks(autoTestKey);
                if (Store.cleanKey(s.toString()).length() >= 20) {
                    ui.postDelayed(autoTestKey, 1200);
                }
            }
        });

        baseUrlField = new EditText(this);
        baseUrlField.setHint("Custom base URL (optional, OpenAI-compatible)");
        baseUrlField.setHintTextColor(Ui.TEXT_3);
        baseUrlField.setTextColor(Ui.TEXT);
        baseUrlField.setTextSize(14);
        baseUrlField.setTypeface(Ui.font(false));
        baseUrlField.setSingleLine(true);
        baseUrlField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        baseUrlField.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 14, this));
        baseUrlField.setPadding(Ui.dp(this, 16), Ui.dp(this, 12),
                Ui.dp(this, 16), Ui.dp(this, 12));
        LinearLayout.LayoutParams baseLp = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        baseLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 10), 0, 0);
        c.addView(baseUrlField, baseLp);

        keyStatus = Ui.text(this, "", 13, Ui.GREEN, Ui.fontMedium());
        keyStatus.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(keyStatus, Ui.dp(this, 36), Ui.dp(this, 8), 0, 0);
        addFull(c, keyStatus);

        btnTestKey = new Craft.ProgressButton(this, "Test + add API");
        Ui.pressable(btnTestKey);
        LinearLayout.LayoutParams testLp = Ui.lp(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        testLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 10), 0, 0);
        btnTestKey.setLayoutParams(testLp);
        btnTestKey.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addApi(true);
            }
        });
        c.addView(btnTestKey);

        // Get a free API key of your OWN from the official pages.
        // Androfall never bundles or grabs other people's keys.
        TextView freeLabel = Ui.text(this, "GET A FREE API KEY (YOUR OWN)",
                11, Ui.TEXT_3, Ui.font(true));
        freeLabel.setLetterSpacing(0.12f);
        Ui.margins(freeLabel, Ui.dp(this, 36), Ui.dp(this, 18), 0, 0);
        addFull(c, freeLabel);
        TextView freeHelp = Ui.text(this,
                "Tap one, create your own free key there, paste it above. "
                        + "Keys must be your own — shared/leaked keys are "
                        + "never used.",
                13, Ui.TEXT_2, Ui.font(false));
        freeHelp.setLineSpacing(Ui.dp(this, 3), 1f);
        Ui.margins(freeHelp, Ui.dp(this, 36), Ui.dp(this, 6), 0, 0);
        addFull(c, freeHelp);
        String[][] freeLinks = {
                {"Google Gemini — AI Studio", "https://aistudio.google.com/apikey"},
                {"Groq — free key", "https://console.groq.com/keys"},
                {"OpenRouter — free models", "https://openrouter.ai/settings/keys"},
                {"Mistral — free tier", "https://console.mistral.ai/api-keys"},
                {"DeepSeek — API keys", "https://platform.deepseek.com/api_keys"},
        };
        for (final String[] link : freeLinks) {
            TextView row = Ui.text(this, link[0] + "  ›", 14, Ui.ACCENT,
                    Ui.fontMedium());
            row.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
            Ui.margins(row, Ui.dp(this, 36), 0, 0, 0);
            Ui.pressable(row);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse(link[1])));
                    } catch (Exception e) {
                        toast("Could not open " + link[1]);
                    }
                }
            });
            addFull(c, row);
        }

        View divider = new View(this);
        divider.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams divLp = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divLp.setMargins(Ui.dp(this, 36), Ui.dp(this, 16), 0, Ui.dp(this, 16));
        c.addView(divider, divLp);

        LinearLayout modelRow = Ui.row(this);
        modelRow.setPadding(Ui.dp(this, 36), Ui.dp(this, 4), 0, Ui.dp(this, 4));
        modelRow.setBackground(Ui.ripple(
                Ui.rounded(0x00000000, 0, 14, this), 0x22FFFFFF));
        LinearLayout modelTexts = Ui.col(this);
        TextView modelLabel = Ui.text(this, "ACTIVE API + MODEL", 11,
                Ui.TEXT_3, Ui.font(true));
        modelLabel.setLetterSpacing(0.12f);
        modelName = Ui.text(this, "No API yet", 17, Ui.TEXT, Ui.fontMedium());
        Ui.margins(modelName, 0, Ui.dp(this, 3), 0, 0);
        modelSub = Ui.text(this, "Add a key above", 13, Ui.TEXT_2,
                Ui.font(false));
        Ui.margins(modelSub, 0, Ui.dp(this, 2), 0, 0);
        addFull(modelTexts, modelLabel);
        addFull(modelTexts, modelName);
        addFull(modelTexts, modelSub);
        modelRow.addView(modelTexts, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        modelRow.addView(Ui.text(this, "›", 26, Ui.TEXT_3, Ui.font(false)));
        modelRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Store.ApiEntry e = Store.activeEntry(MainActivity.this);
                if (e != null && Store.entryModelsUnlocked(MainActivity.this, e)) {
                    showModelPicker(e);
                } else {
                    toast("Add an API key first — models show after it works.");
                }
            }
        });
        addFull(c, modelRow);
        return c;
    }

    /** Rebuild saved-API list: working only, ranked best first. */
    private void rebuildApiList() {
        if (apiList == null) return;
        java.util.List<Store.ApiEntry> working =
                Health.rankedWorkingEntries(this);
        java.util.List<Store.ApiEntry> all = Store.apiEntries(this);
        Store.ApiEntry active = Store.activeEntry(this);
        StringBuilder sig = new StringBuilder();
        for (Store.ApiEntry e : working) {
            sig.append(e.id).append(e.provider).append(e.model)
                    .append(active != null && e.id.equals(active.id))
                    .append(Health.healthLabel(this, e)).append(';');
        }
        sig.append("all=").append(all.size());
        if (sig.toString().equals(apiListSig)) return;
        apiListSig = sig.toString();
        apiList.removeAllViews();
        if (working.isEmpty()) {
            TextView none = Ui.text(this, all.isEmpty()
                    ? "No API saved yet."
                    : "No working API right now.",
                    14, Ui.TEXT_2, Ui.font(false));
            addFull(apiList, none);
        }
        for (final Store.ApiEntry e : working) {
            boolean isActive = active != null && e.id.equals(active.id);
            LinearLayout row = Ui.col(this);
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                    Ui.dp(this, 14), Ui.dp(this, 12));
            row.setBackground(Ui.rounded(isActive ? 0x335B6CFF : Ui.BG,
                    isActive ? 0x665B6CFF : Ui.STROKE, 16, this));
            Ui.margins(row, 0, 0, 0, Ui.dp(this, 8));
            String key = Store.entryKey(this, e.id);
            String masked = key.length() > 4
                    ? "••••" + key.substring(key.length() - 4) : "••••";
            addFull(row, Ui.text(this,
                    Store.providerDisplay(e.provider)
                            + (isActive ? "  ✓ active" : ""),
                    16, isActive ? Ui.ACCENT : Ui.TEXT, Ui.fontMedium()));
            TextView sub = Ui.text(this,
                    (e.modelDisplay == null || e.modelDisplay.isEmpty()
                            ? e.model : e.modelDisplay)
                            + " · " + masked + " · "
                            + Health.healthLabel(this, e) + " · "
                            + (Store.visionCapable(e.provider, e.model)
                                    ? "vision" : "text only"),
                    13, Ui.TEXT_2, Ui.font(false));
            sub.setLineSpacing(Ui.dp(this, 3), 1f);
            Ui.margins(sub, 0, Ui.dp(this, 3), 0, 0);
            addFull(row, sub);
            // 7. Origin-aware menu: one ... button; the menu grows
            // out of that exact spot. Remove inside is hold-to-confirm.
            LinearLayout buttons = Ui.row(this);
            buttons.setGravity(Gravity.END);
            Ui.margins(buttons, 0, Ui.dp(this, 4), 0, 0);
            final TextView dots = Ui.text(this, "•••", 18, Ui.TEXT_2,
                    Ui.font(true));
            dots.setGravity(Gravity.CENTER);
            dots.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                    Ui.dp(this, 14), Ui.dp(this, 6));
            dots.setBackground(Ui.ripple(
                    Ui.rounded(0x335B6CFF, 0, 999, this), 0x33FFFFFF));
            Ui.pressable(dots);
            dots.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showApiMenu(e, isActive, dots);
                }
            });
            buttons.addView(dots);
            addFull(row, buttons);
            addFull(apiList, row);
        }
        if (all.size() > working.size()) {
            TextView retestHidden = actionButton("Retest hidden APIs");
            retestHidden.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    for (Store.ApiEntry e : Store.apiEntries(MainActivity.this)) {
                        if (Health.entryDead(MainActivity.this, e)) {
                            retestEntry(e, false);
                        }
                    }
                }
            });
            addFull(apiList, retestHidden);
        }
    }


    /** Menu that grows from the tapped ... button's origin. */
    private void showApiMenu(final Store.ApiEntry e, boolean isActive,
                             final View anchor) {
        LinearLayout menu = Ui.col(this);
        menu.setBackground(Ui.rounded(Ui.CARD_2, Ui.STROKE, 20, this));
        menu.setPadding(Ui.dp(this, 10), Ui.dp(this, 10),
                Ui.dp(this, 10), Ui.dp(this, 10));
        menu.setElevation(Ui.dp(this, 12));
        final android.widget.PopupWindow pop =
                new android.widget.PopupWindow(menu,
                        Ui.dp(this, 220),
                        LinearLayout.LayoutParams.WRAP_CONTENT, true);
        pop.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pop.setOutsideTouchable(true);
        String[][] items = isActive
                ? new String[][]{{"Models", "models"}, {"Retest", "retest"}}
                : new String[][]{{"Use this API", "use"},
                        {"Models", "models"}, {"Retest", "retest"}};
        for (final String[] item : items) {
            TextView row = Ui.text(this, item[0], 15, Ui.TEXT,
                    Ui.fontMedium());
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 11),
                    Ui.dp(this, 14), Ui.dp(this, 11));
            row.setBackground(Ui.ripple(
                    Ui.rounded(0x00000000, 0, 14, this), 0x22FFFFFF));
            Ui.pressable(row);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    pop.dismiss();
                    if (item[1].equals("use")) {
                        Store.setActiveEntry(MainActivity.this, e.id);
                        apiListSig = "";
                        refresh();
                    } else if (item[1].equals("models")) {
                        showModelPicker(e);
                    } else {
                        retestEntry(e, true);
                    }
                }
            });
            addFull(menu, row);
        }
        // 2. Hold to confirm: destructive remove needs a full hold;
        // releasing early cancels. No accidental tap deletes a key.
        Craft.HoldButton remove = new Craft.HoldButton(this,
                "Hold to remove");
        Ui.margins(remove, Ui.dp(this, 6), Ui.dp(this, 8),
                Ui.dp(this, 6), Ui.dp(this, 4));
        remove.setOnConfirm(new Runnable() {
            @Override public void run() {
                pop.dismiss();
                Store.removeEntry(MainActivity.this, e.id);
                apiListSig = "";
                toast(Store.providerDisplay(e.provider) + " removed.");
                refresh();
            }
        });
        addFull(menu, remove);
        // Grow from the ... button: pivot at its corner, spring scale.
        menu.setPivotX(Ui.dp(this, 220));
        menu.setPivotY(0f);
        menu.setScaleX(0.4f);
        menu.setScaleY(0.4f);
        menu.setAlpha(0f);
        pop.showAsDropDown(anchor, -Ui.dp(this, 170), Ui.dp(this, 4));
        menu.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(300)
                .setInterpolator(new android.view.animation
                        .OvershootInterpolator(1.4f))
                .start();
        Craft.haptic(anchor);
    }

    private LinearLayout permissionsCard() {
        LinearLayout c = card();
        c.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));

        checkAccess = new Ui.CheckView(this);
        btnAccess = actionButton("Turn on");
        addFull(c, permRow(checkAccess, "Accessibility",
                "Sees the screen, taps and types.",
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
                "Cursor floats over apps.",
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
                "Hear your voice commands.",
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
                "Pause / Stop controls.",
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
        toggleBattery = new Craft.SquashToggle(this);
        toggleBattery.setOnToggle(new Runnable() {
            @Override public void run() {
                Store.setManualTick(MainActivity.this, "battery",
                        toggleBattery.isOn());
                refresh();
            }
        });
        addFull(c, permRow(checkBattery, "Battery: no restrictions",
                "No restrictions.",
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
                }, toggleBattery));
        checkBattery.setOnClickListener(manualTickToggle("battery"));
        c.addView(divider());
        checkAutostart = new Ui.CheckView(this);
        btnAutostart = actionButton("Open");
        toggleAutostart = new Craft.SquashToggle(this);
        toggleAutostart.setOnToggle(new Runnable() {
            @Override public void run() {
                Store.setManualTick(MainActivity.this, "autostart",
                        toggleAutostart.isOn());
                refresh();
            }
        });
        addFull(c, permRow(checkAutostart, "Autostart (Xiaomi/HyperOS)",
                "Allow Autostart.",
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
                }, toggleAutostart));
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
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        b.setMinHeight(Ui.dp(this, 48)); // M3 minimum touch target
        b.setBackground(Ui.ripple(
                Ui.rounded(0x335B6CFF, 0x665B6CFF, 999, this), 0x33FFFFFF));
        Ui.pressable(b); // magnetic lean + haptic
        return b;
    }

    private LinearLayout permRow(Ui.CheckView check, String title, String sub,
                                 TextView button, View.OnClickListener click) {
        return permRow(check, title, sub, button, click, null);
    }

    private LinearLayout permRow(Ui.CheckView check, String title, String sub,
                                 TextView button, View.OnClickListener click,
                                 Craft.SquashToggle toggle) {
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
        if (toggle != null) {
            // 1. Toggle squash on the manual HyperOS steps.
            LinearLayout.LayoutParams tLp = Ui.lp(Ui.dp(this, 52),
                    Ui.dp(this, 30));
            tLp.setMargins(0, 0, Ui.dp(this, 10), 0);
            row.addView(toggle, tLp);
        }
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

    private String firstMissingPermission() {
        if (!accessibilityOn()) return "Turn on Accessibility for Androfall.";
        if (!Settings.canDrawOverlays(this)) return "Allow Display over other apps.";
        if (!micOn()) return "Allow the microphone.";
        return null;
    }

    private String firstMissing() {
        String perm = firstMissingPermission();
        if (perm != null) return perm;
        if (Store.apiEntries(this).isEmpty()) {
            return "Add an API key in Setup.";
        }
        if (Health.rankedWorkingEntries(this).isEmpty()) {
            return "No working API — retest it in Model.";
        }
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
        Ui.margins(msg, 0, Ui.dp(this, 16), 0, 0);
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

    // onResume fires before the posted buildUi() runs, and a page that
    // failed to build (safePage fallback) leaves its views null — so
    // every page view here is null-guarded. 0.0.15 crashed exactly
    // there: checkKey.setDone on null at refreshInner from onResume.
    private void refreshInner() {
        java.util.List<Store.ApiEntry> working =
                Health.rankedWorkingEntries(this);
        Store.ApiEntry active = Store.activeEntry(this);
        boolean hasKey = !working.isEmpty();
        if (checkKey != null) checkKey.setDone(hasKey);
        if (keyStatus != null) {
            if (keyStatusOverride != null) {
                keyStatus.setText(keyStatusOverride);
                keyStatus.setTextColor(keyStatusColorOverride);
            } else {
                keyStatus.setText("");
            }
        }
        if (btnTestKey != null) btnTestKey.setVisibility(View.VISIBLE);
        if (apiSkeleton != null) {
            apiSkeleton.setVisibility(testingKey ? View.VISIBLE : View.GONE);
        }
        if (active != null && hasKey) {
            if (modelName != null) modelName.setText(Store.providerDisplay(active.provider) + " · "
                    + (active.modelDisplay == null
                            || active.modelDisplay.isEmpty()
                            ? active.model : active.modelDisplay));
            if (modelSub != null) modelSub.setText("Tap to choose model · "
                    + Health.healthLabel(this, active) + " · "
                    + (Store.visionCapable(active.provider, active.model)
                            ? "vision" : "text only"));
        } else {
            if (modelName != null) modelName.setText("No working API yet");
            if (modelSub != null) modelSub.setText(
                    "Paste a key above — models show after it works");
        }
        rebuildApiList();

        boolean access = accessibilityOn();
        if (checkAccess != null) checkAccess.setDone(access);
        if (btnAccess != null) btnAccess.setVisibility(access ? View.GONE : View.VISIBLE);
        boolean overlay = Settings.canDrawOverlays(this);
        if (checkOverlay != null) checkOverlay.setDone(overlay);
        if (btnOverlay != null) btnOverlay.setVisibility(overlay ? View.GONE : View.VISIBLE);
        boolean mic = micOn();
        if (checkMic != null) checkMic.setDone(mic);
        if (btnMic != null) btnMic.setVisibility(mic ? View.GONE : View.VISIBLE);
        boolean notif = notifOn();
        if (checkNotif != null) checkNotif.setDone(notif);
        if (btnNotif != null) btnNotif.setVisibility(notif ? View.GONE : View.VISIBLE);

        // Re-checked on every resume: returning from Settings ticks
        // the step the moment it is actually done.
        boolean battery = batteryDone();
        if (checkBattery != null) checkBattery.setDone(battery);
        if (btnBattery != null) {
            btnBattery.setVisibility(battery ? View.GONE : View.VISIBLE);
            btnBattery.setText(visitedStep("battery") ? "I allowed it" : "Allow");
        }
        if (toggleBattery != null) toggleBattery.setOn(battery, false);
        boolean autostart = autostartDone();
        if (toggleAutostart != null) {
            toggleAutostart.setOn(autostart, false);
        }
        if (checkAutostart != null) checkAutostart.setDone(autostart);
        if (btnAutostart != null) {
            btnAutostart.setVisibility(autostart ? View.GONE : View.VISIBLE);
            btnAutostart.setText(visitedStep("autostart") ? "I allowed it" : "Open");
        }

        String missing = firstMissing();
        boolean ready = missing == null;
        if (startButton != null) {
            startButton.setAlpha(ready ? 1f : 0.45f);
            if (OverlayService.running) {
                startButton.setVisibility(View.GONE);
            } else {
                startButton.setVisibility(View.VISIBLE);
                startButton.setText("Start");
            }
        }
        if (stopButton != null) {
            stopButton.setVisibility(OverlayService.running
                    ? View.VISIBLE : View.GONE);
        }
        if (homeDrop != null) {
            homeDrop.setListening(OverlayService.running);
            if (homeStatus != null) homeStatus.setText(OverlayService.running
                    ? "Androfall is listening"
                    : ready ? "Tap to start"
                    : "Setup first");
        }
        if (checkSetupKey != null) {
            checkSetupKey.setDone(hasKey);
            if (btnSetupKey != null) {
                btnSetupKey.setText(hasKey ? "Change" : "Add key");
            }
            if (setupKeySub != null) setupKeySub.setText(!hasKey
                    ? "Paste any API key — Androfall detects it, then "
                            + "shows its models."
                    : Store.providerDisplay(active.provider) + " works · "
                            + working.size() + " working API"
                            + (working.size() == 1 ? "" : "s") + " saved.");
        }
        if (bankButton != null) {
            bankButton.setVisibility(access ? View.VISIBLE : View.GONE);
        }
        if (btnStartNoKey != null) {
            btnStartNoKey.setVisibility(firstMissingPermission() == null
                    && firstMissing() != null ? View.VISIBLE : View.GONE);
        }
        // Setup just became complete (key + every permission, incl.
        // returning from system Settings or a key test): go Home by
        // itself, once, instead of leaving him sitting on Setup.
        // Only on the incomplete -> complete transition, and only
        // from Setup/Model — if he opens Setup later by hand while
        // already complete, nothing fights him.
        boolean complete = firstMissing() == null;
        if (setupCompleteState == null) {
            setupCompleteState = complete;
        } else if (!setupCompleteState && complete) {
            setupCompleteState = true;
            if (currentPage == PAGE_SETUP || currentPage == PAGE_MODEL) {
                LogBook.add("Setup complete — going Home.");
                toast("Setup complete");
                ui.post(new Runnable() {
                    @Override public void run() { showPage(PAGE_HOME); }
                });
            }
        } else {
            setupCompleteState = complete;
        }
        renderLog();
    }

    private void renderLog() {
        if (logView == null) return;
        List<String> lines = LogBook.lines();
        if (lines.isEmpty()) {
            logView.setText("Nothing yet.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, lines.size() - 10);
        for (int i = from; i < lines.size(); i++) {
            if (i > from) sb.append("\n");
            sb.append(lines.get(i));
        }
        logView.setText(sb.toString());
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
        Store.ApiEntry ae = Store.activeEntry(this);
        sb.append("API: ").append(ae == null ? "none"
                : Store.providerDisplay(ae.provider) + " / " + ae.model)
                .append("\n\n");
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
            // First install (new package = permissions reset): take
            // him to Setup to set it up himself. Before, Start only
            // toasted this and returned — the service never started,
            // so no pointer and no listening at all.
            LogBook.add("Start pressed — setup incomplete: " + missing
                    + " Opened Setup.");
            // Key step goes straight to key entry; permissions to Setup.
            showPage(firstMissingPermission() == null ? PAGE_MODEL : PAGE_SETUP);
            toast(missing);
            return;
        }
        LogBook.add("Start pressed — setup complete, starting pointer + listening.");
        OverlayService.start(this, OverlayService.ACTION_START);
        moveTaskToBack(true);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 600);
    }

    /** Local commands + listening without a Gemini key, by choice. */
    private void startWithoutKey() {
        String perm = firstMissingPermission();
        if (perm != null) { showPage(PAGE_SETUP); toast(perm); return; }
        LogBook.add("Start pressed without API key - local commands + listening.");
        OverlayService.start(this, OverlayService.ACTION_START);
        moveTaskToBack(true);
    }

    /**
     * One tap: stop cursor/listening, then disable our own
     * Accessibility service. Plain status; nothing is hidden from
     * the bank — Androfall is genuinely off until Master turns
     * Accessibility back on in Setup (Start routes him there).
     */
    private void pauseForBanking() {
        if (OverlayService.running) {
            OverlayService.start(this, OverlayService.ACTION_STOP);
        }
        boolean off = AgentService.pauseForBanking();
        LogBook.add(off
                ? "Paused for banking — cursor stopped, Accessibility off. "
                        + "Open your bank app. To resume: Start, then turn "
                        + "Accessibility back on in Setup."
                : "Pause for banking: Accessibility was already off.");
        toast(off
                ? "Paused for banking. Accessibility is off — open your bank app."
                : "Accessibility is already off.");
        ui.postDelayed(new Runnable() {
            @Override
            public void run() { refresh(); }
        }, 600);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------- model picker

    private void maybeFetchModels(final boolean force) {
        Store.ApiEntry e = Store.activeEntry(this);
        if (e != null && !Store.entryModelsUnlocked(this, e)) {
            retestEntry(e, false);
        }
    }

    /**
     * Paste a key -> scan it against every provider endpoint ->
     * category detected -> only that provider's models (whatever the
     * key unlocks) are shown, ranked. Wrong key: plain error, nothing
     * saved, no fake list. Models never show before a key validates.
     */
    private void addApi(final boolean manual) {
        if (testingKey || keyField == null) return;
        final String key = Store.cleanKey(keyField.getText().toString());
        final String baseUrl = baseUrlField == null ? ""
                : baseUrlField.getText().toString().trim();
        if (key.isEmpty()) {
            if (manual) toast("Paste an API key first.");
            return;
        }
        if (key.length() < 20) {
            keyStatusOverride = "That key looks short — copy the whole key.";
            keyStatusColorOverride = Ui.RED;
            refresh();
            return;
        }
        testingKey = true;
        if (btnTestKey != null) btnTestKey.setProgress(0.02f, "Checking");
        keyStatusOverride = "Checking which API this key belongs to…";
        keyStatusColorOverride = Ui.TEXT_2;
        refresh();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Providers.Detection d = Providers.detect(
                        MainActivity.this, key, baseUrl,
                        new Providers.Progress() {
                    @Override public void onStage(final int done,
                            final int total, final String provider) {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (btnTestKey != null && testingKey) {
                                    btnTestKey.setProgress(
                                            total == 0 ? 0f
                                                    : (float) done / total,
                                            "Checking " + Store
                                                    .providerDisplay(provider));
                                }
                            }
                        });
                    }
                });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        testingKey = false;
                        if (d.provider == null) {
                            if (btnTestKey != null) {
                                btnTestKey.setResult("Key not accepted ✕",
                                        false);
                            }
                            keyStatusOverride = d.plainError;
                            keyStatusColorOverride = Ui.RED;
                            LogBook.add("API key check failed: " + d.plainError);
                            refresh();
                            return;
                        }
                        String entryBase = Store.PROVIDER_CUSTOM.equals(d.provider)
                                ? baseUrl : Store.presetBase(d.provider);
                        Store.ApiEntry e = Store.addEntry(MainActivity.this,
                                d.provider, entryBase, key, d.result.models);
                        Store.setActiveEntry(MainActivity.this, e.id);
                        Health.recordEntry(MainActivity.this, e.id, true);
                        ProviderSupport.setModelChain(e.id, d.result.models);
                        if (Store.PROVIDER_GEMINI.equals(d.provider)) {
                            GeminiClient.setModelChain(d.result.models);
                            Store.cacheModels(MainActivity.this, d.result.models);
                        }
                        // Pick best ranked working model if current not in list.
                        java.util.List<Store.Model> ranked =
                                Health.rankedWorkingModels(MainActivity.this, e);
                        boolean found = false;
                        for (Store.Model m : ranked) {
                            if (m.id.equals(e.model)) found = true;
                        }
                        if (!found && !ranked.isEmpty()) {
                            Store.setEntryModel(MainActivity.this, e.id,
                                    ranked.get(0).id, ranked.get(0).displayName);
                            e = Store.activeEntry(MainActivity.this);
                        }
                        if (keyField != null) keyField.setText("");
                        if (baseUrlField != null) baseUrlField.setText("");
                        if (btnTestKey != null) {
                            btnTestKey.setResult("Key works ✓ "
                                    + Store.providerDisplay(d.provider),
                                    true);
                        }
                        keyStatusOverride = "Key works ✓ This is "
                                + Store.providerDisplay(d.provider) + ".";
                        keyStatusColorOverride = Ui.GREEN;
                        LogBook.add(Store.providerDisplay(d.provider)
                                + " key tested: works ✓ "
                                + d.result.models.size() + " models unlocked.");
                        apiListSig = "";
                        refresh();
                        // Show only this provider's models, ranked.
                        showModelPicker(e);
                        if (firstMissingPermission() != null) {
                            toast("Key works. Now finish Setup.");
                        }
                    }
                });
            }
        }, "freefall-key-detect").start();
    }

    /** Retest one saved API; success unhides it, failure hides it. */
    private void retestEntry(final Store.ApiEntry entry,
                             final boolean showPicker) {
        if (testingKey) return;
        final String key = Store.entryKey(this, entry.id);
        if (key.isEmpty()) return;
        KeyGate.allowRetest(this, entry.provider, key);
        testingKey = true;
        keyStatusOverride = "Retesting " + Store.providerDisplay(entry.provider) + "…";
        keyStatusColorOverride = Ui.TEXT_2;
        refresh();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final BrainProvider.ModelsResult res =
                        Providers.client(MainActivity.this, entry).listModels(key);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        testingKey = false;
                        if (res.models != null && !res.models.isEmpty()) {
                            Store.cacheEntryModels(MainActivity.this, entry.id,
                                    res.models, key);
                            Health.recordEntry(MainActivity.this, entry.id, true);
                            ProviderSupport.setModelChain(entry.id, res.models);
                            keyStatusOverride = Store.providerDisplay(entry.provider)
                                    + " works ✓";
                            keyStatusColorOverride = Ui.GREEN;
                            apiListSig = "";
                            refresh();
                            if (showPicker) showModelPicker(entry);
                        } else {
                            Health.recordEntry(MainActivity.this, entry.id, false);
                            keyStatusOverride = res.shortError != null
                                    ? res.shortError : "Retest failed.";
                            keyStatusColorOverride = Ui.RED;
                            apiListSig = "";
                            refresh();
                        }
                    }
                });
            }
        }, "freefall-key-retest").start();
    }

    /** Only this entry's working models, ranked best first. */
    private void showModelPicker(final Store.ApiEntry entry) {
        if (entry == null || !Store.entryModelsUnlocked(this, entry)) {
            toast("Models show after the key works.");
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = Ui.col(this);
        sheet.setBackground(Ui.rounded(Ui.CARD, Ui.STROKE, 28, this));
        sheet.setPadding(Ui.dp(this, 22), Ui.dp(this, 22),
                Ui.dp(this, 22), Ui.dp(this, 14));
        sheet.setElevation(Ui.dp(this, 12));

        // Title row + 8. search expand: magnifier grows into a field.
        LinearLayout titleRow = Ui.row(this);
        TextView title = Ui.text(this,
                Store.providerDisplay(entry.provider) + " models",
                20, Ui.TEXT, Ui.font(true));
        title.setLetterSpacing(-0.015f);
        titleRow.addView(title, Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final EditText search = new EditText(this);
        search.setHint("Search models");
        search.setHintTextColor(Ui.TEXT_3);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(14);
        search.setSingleLine(true);
        search.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 999, this));
        search.setPadding(Ui.dp(this, 14), Ui.dp(this, 8),
                Ui.dp(this, 14), Ui.dp(this, 8));
        search.setVisibility(View.GONE);
        final TextView searchIcon = Ui.text(this, "⌕", 22, Ui.ACCENT,
                Ui.font(true));
        searchIcon.setGravity(Gravity.CENTER);
        searchIcon.setPadding(Ui.dp(this, 12), Ui.dp(this, 4),
                Ui.dp(this, 12), Ui.dp(this, 4));
        Ui.pressable(searchIcon);
        titleRow.addView(search);
        titleRow.addView(searchIcon);
        sheet.addView(titleRow);
        TextView sub = Ui.text(this,
                "Only working models your key unlocks, best first.",
                13, Ui.TEXT_2, Ui.font(false));
        Ui.margins(sub, 0, Ui.dp(this, 6), 0, Ui.dp(this, 12));
        sheet.addView(sub);

        // 4. Tap pill glide: All / Vision / Text segmented control,
        // pill glides + stretches between options.
        final String[] cats = {"All", "Vision", "Text"};
        final int[] catSel = {0};
        FrameLayout segWrap = new FrameLayout(this);
        segWrap.setBackground(Ui.rounded(Ui.BG, Ui.STROKE, 999, this));
        final View segPill = new View(this);
        segPill.setBackground(Ui.rounded(0x445B6CFF, 0x665B6CFF, 999, this));
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 92), Ui.dp(this, 34));
        pillLp.topMargin = Ui.dp(this, 4);
        pillLp.leftMargin = Ui.dp(this, 4);
        segWrap.addView(segPill, pillLp);
        LinearLayout segRow = Ui.row(this);
        segRow.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));
        final TextView[] segLabels = new TextView[3];
        for (int i = 0; i < 3; i++) {
            segLabels[i] = Ui.text(this, cats[i], 14,
                    i == 0 ? Ui.TEXT : Ui.TEXT_3, Ui.fontMedium());
            segLabels[i].setGravity(Gravity.CENTER);
            segLabels[i].setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            segRow.addView(segLabels[i], Ui.lp(Ui.dp(this, 92),
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        segWrap.addView(segRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout segOuter = Ui.row(this);
        segOuter.addView(segWrap);
        Ui.margins(segOuter, 0, 0, 0, Ui.dp(this, 12));
        sheet.addView(segOuter);

        ScrollView listScroll = new ScrollView(this);
        final LinearLayout list = Ui.col(this);
        final java.util.List<Store.Model> ranked =
                Health.rankedWorkingModels(this, entry);
        final Runnable rebuild = new Runnable() {
            @Override public void run() {
                list.removeAllViews();
                String q = search.getText().toString().trim()
                        .toLowerCase();
                int shown = 0;
                for (final Store.Model m : ranked) {
                    boolean vision = Store.visionCapable(
                            entry.provider, m.id);
                    if (catSel[0] == 1 && !vision) continue;
                    if (catSel[0] == 2 && vision) continue;
                    if (!q.isEmpty()
                            && !m.id.toLowerCase().contains(q)
                            && !m.displayName.toLowerCase().contains(q)) {
                        continue;
                    }
                    shown++;
                    boolean isSel = m.id.equals(entry.model);
                    LinearLayout row = Ui.row(MainActivity.this);
                    row.setPadding(Ui.dp(MainActivity.this, 16), Ui.dp(MainActivity.this, 13),
                            Ui.dp(MainActivity.this, 16), Ui.dp(MainActivity.this, 13));
                    row.setBackground(Ui.ripple(
                            Ui.rounded(isSel ? 0x335B6CFF : 0x00000000,
                                    isSel ? 0x665B6CFF : 0, 16, MainActivity.this),
                            0x22FFFFFF));
                    LinearLayout texts = Ui.col(MainActivity.this);
                    texts.addView(Ui.text(MainActivity.this, m.displayName, 16,
                            isSel ? Ui.ACCENT : Ui.TEXT, Ui.fontMedium()));
                    texts.addView(Ui.text(MainActivity.this, m.id + " · "
                            + (vision ? "vision" : "text only"),
                            12, Ui.TEXT_3, Ui.font(false)));
                    row.addView(texts, Ui.lp(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    if (isSel) {
                        row.addView(Ui.text(MainActivity.this, "✓", 18, Ui.ACCENT,
                                Ui.font(true)));
                    }
                    Ui.margins(row, 0, 0, 0, Ui.dp(MainActivity.this, 6));
                    Ui.pressable(row);
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            Craft.haptic(v);
                            Store.setEntryModel(MainActivity.this,
                                    entry.id, m.id, m.displayName);
                            Store.setActiveEntry(MainActivity.this,
                                    entry.id);
                            if (Store.PROVIDER_GEMINI.equals(
                                    entry.provider)) {
                                GeminiClient.userPickedModel(m.id);
                            } else {
                                ProviderSupport.userPickedModel(
                                        entry.id, m.id);
                            }
                            apiListSig = "";
                            dialog.dismiss();
                            refresh();
                        }
                    });
                    // Skeleton handoff landing: rows fade/rise in.
                    row.setAlpha(0f);
                    row.setTranslationY(Ui.dp(MainActivity.this, 10));
                    row.animate().alpha(1f).translationY(0f)
                            .setStartDelay(Math.min(shown * 35L, 280L))
                            .setDuration(300).start();
                    list.addView(row);
                }
                if (shown == 0) {
                    list.addView(Ui.text(MainActivity.this, ranked.isEmpty()
                            ? "No working model right now — retest this API."
                            : "No model matches.",
                            14, Ui.TEXT_2, Ui.font(false)));
                }
            }
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            segLabels[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    catSel[0] = idx;
                    Craft.haptic(v);
                    for (int j = 0; j < 3; j++) {
                        segLabels[j].setTextColor(j == idx
                                ? Ui.TEXT : Ui.TEXT_3);
                    }
                    segPill.animate()
                            .translationX(idx * Ui.dp(MainActivity.this, 92))
                            .scaleX(1.18f).setDuration(280)
                            .setInterpolator(new android.view.animation
                                    .DecelerateInterpolator(1.8f))
                            .withEndAction(new Runnable() {
                                @Override public void run() {
                                    segPill.animate().scaleX(1f)
                                            .setDuration(220)
                                            .setInterpolator(
                                                    new android.view.animation
                                                            .OvershootInterpolator(2.4f))
                                            .start();
                                }
                            }).start();
                    rebuild.run();
                }
            });
        }
        searchIcon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Craft.haptic(v);
                if (search.getVisibility() == View.VISIBLE) {
                    search.setText("");
                    search.setVisibility(View.GONE);
                    rebuild.run();
                    return;
                }
                search.setVisibility(View.VISIBLE);
                LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(
                        MainActivity.this, 44),
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                search.setLayoutParams(lp);
                search.setAlpha(0f);
                android.animation.ValueAnimator a =
                        android.animation.ValueAnimator.ofInt(
                                Ui.dp(MainActivity.this, 44),
                                Ui.dp(MainActivity.this, 190));
                a.setDuration(320);
                a.setInterpolator(new android.view.animation
                        .DecelerateInterpolator(1.6f));
                a.addUpdateListener(new android.animation.ValueAnimator
                        .AnimatorUpdateListener() {
                    @Override public void onAnimationUpdate(
                            android.animation.ValueAnimator anim) {
                        LinearLayout.LayoutParams p =
                                (LinearLayout.LayoutParams)
                                        search.getLayoutParams();
                        p.width = (Integer) anim.getAnimatedValue();
                        search.setLayoutParams(p);
                        search.setAlpha(Math.min(1f,
                                anim.getAnimatedFraction() * 1.6f));
                    }
                });
                a.start();
                search.requestFocus();
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                    int b, int n) { }
            @Override public void onTextChanged(CharSequence s, int a,
                    int b, int n) { }
            @Override public void afterTextChanged(Editable s) {
                rebuild.run();
            }
        });
        rebuild.run();
        listScroll.addView(list);
        sheet.addView(listScroll, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 380)));
        TextView close = Ui.text(this, "Close", 15, Ui.TEXT_2,
                Ui.fontMedium());
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 10));
        Ui.pressable(close);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        sheet.addView(close);
        dialog.setContentView(sheet);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels
                    * 0.92f);
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
        }
        dialog.show();
        // Sheet springs in.
        sheet.setScaleX(0.92f);
        sheet.setScaleY(0.92f);
        sheet.setAlpha(0f);
        sheet.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
                .setInterpolator(new android.view.animation
                        .OvershootInterpolator(1.2f)).start();
    }

    private void showTypeDialog() {
        String missing = firstMissingPermission();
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
