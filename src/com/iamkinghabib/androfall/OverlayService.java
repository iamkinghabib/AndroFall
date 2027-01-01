package com.iamkinghabib.androfall;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Androfall in the background, the upstream way: a mouse-cursor companion
 * over whatever app the user is looking at. No bubble. While the cursor is
 * on, Androfall is ALWAYS listening — local voice-activity detection
 * segments speech on the phone (silence is discarded, never sent), his
 * words appear live beside the cursor as he talks, the cursor flies to
 * each target spot before tapping it, then returns to its rest position
 * and listening resumes automatically. Tap the cursor to pause/resume,
 * long-press it (or say "stop", or use the notification) to close, drag
 * it anywhere.
 *
 * Voice input records the mic directly (AudioCapture) and the brain
 * transcribes it — Android's SpeechRecognizer is not used, because many
 * phones ship without a usable speech service and it only errors there.
 *
 * This build's brain is Gemini only. To add another provider later, change
 * the one line in {@link #brain()} — nothing else in here is Gemini-specific.
 */
public class OverlayService extends Service implements AgentEngine.Listener {

    public static final String ACTION_START = "com.iamkinghabib.androfall.START";
    public static final String ACTION_SHOW = "com.iamkinghabib.androfall.SHOW";
    public static final String ACTION_TALK = "com.iamkinghabib.androfall.TALK";
    public static final String ACTION_STOP = "com.iamkinghabib.androfall.STOP";
    public static final String ACTION_COMMAND = "com.iamkinghabib.androfall.COMMAND";
    public static final String EXTRA_COMMAND = "command";

    public static volatile boolean running = false;

    private enum Mode {LISTENING, PAUSED, WORKING, SPEAKING}

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout root;
    private Ui.CursorView cursor;
    private TextView label;
    private TextView execIndicator;
    private Ui.WaveformView waveform;
    // Live translate + read aloud state.
    private volatile boolean liveTranslateActive = false;
    private volatile boolean liveTranslatePaused = false;
    private volatile float liveTranslateSpeed = 1.0f;
    private volatile int liveTranslateGen = 0;
    private Ui.GuideView guideView;
    // Command queue: give commands one after another, executed in
    // order. Bottom indicator shows executing/queued; done ones vanish.
    private final java.util.ArrayDeque<String> commandQueue =
            new java.util.ArrayDeque<String>();
    private String executingNow = null;
    /** Bottom action list (Skydive/Freefall-style): planned step,
     *  executing task, queued commands, recently done/skipped. */
    private String plannedStep = null;
    private final java.util.List<String> recentDone =
            new java.util.ArrayList<String>();
    private final java.util.List<String> recentSkipped =
            new java.util.ArrayList<String>();
    /** Cursor rest position (bottom-centre until dragged elsewhere). */
    private int restX = -1;
    private int restY = -1;
    private ValueAnimator flyAnimator;
    private WindowManager.LayoutParams params;
    private ObjectAnimator pulse;

    private AudioCapture capture;
    private LiveTranscriber live;
    private VoskStt vosk;
    private volatile boolean voskPartialSeen = false;
    private byte[] pendingWav;
    private String liveTranscript = "";
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private Mode mode = Mode.PAUSED;
    private boolean userPaused = false;
    private String lastTask = "";
    private String pendingQuestion = null;
    private boolean listenAfterSpeech = false;
    private int speechGen = 0;
    private int commandGen = 0;
    private int workingGen = 0;
    // Chunked progressive transcription (when Live interim words don't come)
    private final java.io.ByteArrayOutputStream utterancePcm =
            new java.io.ByteArrayOutputStream();
    private volatile int utteranceId = 0;
    private volatile boolean utteranceHandled = false;
    private volatile boolean chunkInFlight = false;
    private volatile int chunkCount = 0;
    private volatile long speechStartedAt = 0;
    private volatile boolean interimSeen = false;
    private volatile boolean utteranceMediaPlaying = false;
    private CommandFilter.Kind lastLocalKind = null;
    private String lastLocalArg = "";
    // Continuous action (e.g. "continue scrolling unless I say stop"):
    // repeats at a natural pace while listening stays LIVE, so "stop"
    // or any new command ends it instantly.
    private boolean continuousActive = false;
    private String continuousDir = "down";
    private int continuousGen = 0;
    private long continuousStartedAt = 0;
    private boolean micRetryLogged = false;
    /** Key-invalid label shown beside the cursor once, not per utterance. */
    private boolean keyInvalidAnnounced = false;
    /** On-device transcript waiting on Gemini verification (fallback). */
    private String pendingFallback = "";
    private final Runnable micRetry = new Runnable() {
        @Override
        public void run() {
            if (!userPaused && mode == Mode.PAUSED) startListening();
        }
    };
    private static boolean liveNoTranscriptLogged = false;
    private android.os.PowerManager.WakeLock wakeLock;
    private final Runnable micWatchdog = new Runnable() {
        @Override
        public void run() {
            if (userPaused) return;
            if ((mode == Mode.LISTENING || AgentEngine.isRunning()
                    || continuousActive) && !capture.isRunning()) {
                LogBook.add("Mic had stopped - restarted it by itself.");
                capture.start();
            }
            ui.postDelayed(this, 3000);
        }
    };

    /** Keep the CPU awake while listening so HyperOS cannot freeze the
     *  mic in the background / inside a game. Released on pause/stop. */
    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager)
                        getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(
                        android.os.PowerManager.PARTIAL_WAKE_LOCK,
                        "freefall:listening");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
    }
    private int dots = 0;
    private final Runnable dotsTick = new Runnable() {
        @Override
        public void run() {
            // No dot animation over the transcript — words stay readable.
            if (mode == Mode.WORKING && liveTranscript.isEmpty()) {
                dots = (dots + 1) % 4;
                String base = label.getText().toString().replaceAll("[.…]+$", "");
                label.setText(base + (dots == 0 ? "" : "…"));
                ui.postDelayed(this, 450);
            }
        }
    };

    private BrainProvider brain() {
        // Saved APIs with failover: one not working, another takes over.
        return new FailoverBrain(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        capture = new AudioCapture(this, captureListener);
        vosk = VoskStt.get(this);
        vosk.initAsync(VoskStt.appPhrases(this)); // on-device ears + app grammar
        GeminiClient.setModelChain(Store.cachedModels(this));
        for (Store.ApiEntry e : Store.apiEntries(this)) {
            ProviderSupport.setModelChain(e.id, Store.entryModels(this, e.id));
        }
        ProviderSupport.setSwitchListener(new ProviderSupport.SwitchListener() {
            @Override
            public void onModelSwitch(String chainId, String fromModel,
                                      String toModel, String shortReason) {
                Store.setEntryModel(OverlayService.this, chainId, toModel, toModel);
                String line = shortReason + " — switched model to " + toModel + ".";
                LogBook.addOnce("switch:" + chainId + ":" + fromModel
                        + "->" + toModel, line);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (mode == Mode.WORKING) setLabel(line, true);
                    }
                });
            }
        });
        GeminiClient.setSwitchListener(new GeminiClient.SwitchListener() {
            @Override
            public void onModelSwitch(String fromModel, String toModel, String shortReason) {
                // Remember the working model as the saved selection too.
                Store.setModel(OverlayService.this, toModel, toModel);
                String line = shortReason + " — switched model to " + toModel + ".";
                LogBook.addOnce("switch:" + fromModel + "->" + toModel, line);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (mode == Mode.WORKING) setLabel(line, true);
                    }
                });
            }
        });
        AgentEngine.setListener(this);
        // Pointer first: nothing below may stop it appearing. In
        // 0.0.12 a failure before showCursor (e.g. startForeground
        // refusing the microphone type) meant no pointer at all.
        if (Settings.canDrawOverlays(this)) {
            showCursor();
        } else {
            LogBook.add("Pointer cannot show: Display over other apps is off. "
                    + "Turn it on in Setup.");
        }
        try {
            startForegroundNotification();
        } catch (Throwable t) {
            LogBook.add("Foreground start problem (" + t.getMessage()
                    + ") — pointer stays, retrying plain.");
            try {
                startForeground(42, new Notification.Builder(this,
                        "freefall").setSmallIcon(R.drawable.ic_stat)
                        .setContentTitle("Androfall is listening").build());
            } catch (Throwable ignored) { }
        }
        try { initTts(); } catch (Throwable ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        if (root == null && Settings.canDrawOverlays(this)) showCursor();
        if (ACTION_START.equals(action)) {
            // The Androfall moment: app goes away, cursor rests, then it listens
            // continuously for commands.
            LogBook.add("Start received — pointer + listening.");
            if (root == null && !Settings.canDrawOverlays(this)) {
                LogBook.add("Pointer cannot show: Display over other apps "
                        + "is off. Turn it on in Setup.");
            }
            userPaused = false;
            if (!foregroundOk) {
                try { startForegroundNotification(); } catch (Throwable ignored) { }
            }
            startListening();
        } else if (ACTION_TALK.equals(action)) {
            onCursorTap();
        } else if (ACTION_COMMAND.equals(action) && intent != null) {
            String cmd = intent.getStringExtra(EXTRA_COMMAND);
            if (cmd != null && !cmd.trim().isEmpty()) onHeard(cmd.trim(), true);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        commandGen++;
        AgentEngine.stop(null);
        AgentEngine.setListener(null);
        if (live != null) { live.cancel(); live = null; }
        if (capture != null) capture.stop();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (root != null && wm != null) {
            try {
                wm.removeView(root);
            } catch (Exception ignored) {
            }
            root = null;
        }
        super.onDestroy();
    }

    private void shutdown() {
        stopExecuting("Androfall stopped.");
        if (live != null) { live.cancel(); live = null; }
        if (capture != null) capture.stop();
        releaseWakeLock();
        stopForeground(true);
        stopSelf();
    }

    // ---------------------------------------------------------------- cursor

    /**
     * The companion: a small mouse cursor with the live transcript / status
     * text beside it. Idle it rests unobtrusive at bottom-centre with no
     * text; while he talks his words appear beside it; while acting it
     * flies to each target before tapping, then returns to rest.
     */
    private void showCursor() {
        root = Ui.row(this);
        root.setGravity(android.view.Gravity.TOP);

        cursor = new Ui.CursorView(this);
        root.addView(cursor, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));

        // Freefall-style: clean text beside the pointer, NO box.
        // Premium typography: white medium text, soft dark shadow so
        // it reads over any app. High-contrast option restores a
        // solid black pill for users who need it.
        label = Ui.text(this, "", 16, 0xFFFFFFFF, Ui.fontMedium());
        label.setLetterSpacing(0.01f);
        label.setLineSpacing(Ui.dp(this, 2), 1.05f);
        if (Store.highContrast(this)) {
            label.setBackground(Ui.rounded(0xF2000000, 0xFFFFFFFF, 14, this));
            label.setPadding(Ui.dp(this, 12), Ui.dp(this, 7),
                    Ui.dp(this, 12), Ui.dp(this, 7));
        } else {
            // Frosted liquid-glass reply box beside the cursor —
            // translucent, readable, never fully transparent.
            label.setBackground(Ui.glass(this, 18));
            label.setShadowLayer(Ui.dp(this, 4), 0, Ui.dp(this, 1),
                    0x99000000);
            label.setPadding(Ui.dp(this, 14), Ui.dp(this, 10),
                    Ui.dp(this, 14), Ui.dp(this, 10));
            label.setElevation(Ui.dp(this, 8));
        }
        label.setMaxWidth(Ui.dp(this, 260));
        label.setMaxLines(5);
        LinearLayout.LayoutParams labelLp = Ui.lp(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        labelLp.setMargins(Ui.dp(this, 2), Ui.dp(this, 10), 0, 0);
        label.setVisibility(View.GONE);
        waveform = new Ui.WaveformView(this);
        LinearLayout.LayoutParams waveLp = Ui.lp(Ui.dp(this, 34),
                Ui.dp(this, 28));
        waveLp.setMargins(Ui.dp(this, 2), Ui.dp(this, 8), 0, 0);
        root.addView(waveform, waveLp);
        root.addView(label, labelLp);

        guideView = new Ui.GuideView(this);
        guideView.setVisibility(View.GONE);
        WindowManager.LayoutParams guideParams =
                new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
        try {
            wm.addView(guideView, guideParams);
        } catch (Exception ignored) { }
        // No touch-takeover auto-pause: it paused by itself mid-task
        // (Master's log). Only his cursor tap or a stop word pauses.
        AgentEngine.takeoverListener = null;

        // Bottom executing indicator (Freefall one-dot style).
        execIndicator = Ui.text(this, "", 13, 0xFFEEF2FF,
                Ui.fontMedium());
        // Frosted liquid glass, not a solid blue pill.
        execIndicator.setBackground(Ui.glass(this));
        execIndicator.setElevation(Ui.dp(this, 8));
        execIndicator.setPadding(Ui.dp(this, 18), Ui.dp(this, 14),
                Ui.dp(this, 18), Ui.dp(this, 14));
        // Wrap, never ellipsize: "Executing: scroll left side ·
        // screen → Google G…" hid the provider/meaning. Full text
        // readable on up to 3 centred lines.
        execIndicator.setMaxWidth(Ui.dp(this, 340));
        execIndicator.setSingleLine(false);
        execIndicator.setMaxLines(9);
        execIndicator.setEllipsize(null);
        execIndicator.setGravity(Gravity.START);
        execIndicator.setLineSpacing(Ui.dp(this, 2), 1.05f);
        execIndicator.setVisibility(View.GONE);
        WindowManager.LayoutParams execParams =
                new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
        execParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                execParams.flags |= WindowManager.LayoutParams
                        .FLAG_BLUR_BEHIND;
                java.lang.reflect.Field f = WindowManager.LayoutParams
                        .class.getField("blurBehindRadius");
                f.setInt(execParams, Ui.dp(this, 24));
            } catch (Exception ignored) { }
        }
        execParams.y = Ui.dp(this, 36);
        try {
            wm.addView(execIndicator, execParams);
        } catch (Exception ignored) { }

        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        // Rest position: bottom-centre, small and out of the way.
        restX = dm.widthPixels / 2 - Ui.dp(this, 22);
        restY = Math.max(0, dm.heightPixels - Ui.dp(this, 150));
        params.x = restX;
        params.y = restY;

        attachTouch();
        ui.removeCallbacks(contrastTick);
        ui.postDelayed(contrastTick, 600);
        try {
            wm.addView(root, params);
            LogBook.add("Pointer shown — drop companion over other apps.");
        } catch (Exception e) {
            LogBook.add("Could not show the pointer: " + e.getMessage()
                    + " Check Display over other apps in Setup.");
        }
    }

    private void attachTouch() {
        root.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private int startX, startY;
            private long downAt;
            private boolean moved;
            private boolean longPressed;
            private final Runnable longPress = new Runnable() {
                @Override
                public void run() {
                    if (!moved) {
                        longPressed = true;
                        shutdown(); // long-press the cursor closes Androfall
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        // Only the cursor itself is tappable. The wide
                        // label/waveform window used to eat his screen
                        // taps and pause by itself ("Paused by you").
                        int cxOff = cursorOffsetX();
                        if (e.getX() < cxOff - Ui.dp(OverlayService.this, 8)
                                || e.getX() > cxOff
                                        + Ui.dp(OverlayService.this, 52)
                                || e.getY() > Ui.dp(OverlayService.this, 52)) {
                            return false;
                        }
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = params.x;
                        startY = params.y;
                        downAt = System.currentTimeMillis();
                        moved = false;
                        longPressed = false;
                        if (flyAnimator != null) flyAnimator.cancel();
                        ui.postDelayed(longPress, 650);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - downX);
                        int dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) > Ui.dp(OverlayService.this, 8)
                                || Math.abs(dy) > Ui.dp(OverlayService.this, 8)) {
                            moved = true;
                            ui.removeCallbacks(longPress);
                        }
                        if (moved) {
                            android.util.DisplayMetrics dm =
                                    getResources().getDisplayMetrics();
                            params.x = clamp(startX + dx, -cursorOffsetX(),
                                    dm.widthPixels - Ui.dp(OverlayService.this, 44)
                                            - cursorOffsetX());
                            params.y = clamp(startY + dy, 0,
                                    Math.max(0, dm.heightPixels - root.getHeight()));
                            updateLayout();
                            flipLabelSide();
                            startX = params.x;
                            downX = e.getRawX();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        ui.removeCallbacks(longPress);
                        if (longPressed) return true;
                        if (moved) {
                            restX = params.x; // dropped spot becomes the rest spot
                            restY = params.y;
                        } else if (System.currentTimeMillis() - downAt < 650) {
                            onCursorTap();
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private boolean labelOnLeft = false;

    private int cursorOffsetX() {
        if (!labelOnLeft || root == null) return 0;
        return Math.max(0, root.getWidth() - Ui.dp(this, 44));
    }

    /** Dynamic box: cursor on the right half -> text flips to its
     *  left; cursor left -> text on its right. Box always fully on
     *  screen and the cursor itself can reach every edge/corner
     *  (the stuck one-side box blocked the right side — video). */
    private void flipLabelSide() {
        if (root == null || params == null || cursor == null) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int cursorCenter = params.x + cursorOffsetX() + Ui.dp(this, 22);
        boolean wantLeft = cursorCenter > dm.widthPixels * 55 / 100;
        if (wantLeft == labelOnLeft) return;
        int w = root.getWidth();
        if (w <= Ui.dp(this, 44)) { labelOnLeft = wantLeft; return; }
        root.removeView(cursor);
        root.removeView(waveform);
        root.removeView(label);
        if (wantLeft) {
            root.addView(label);
            root.addView(waveform);
            root.addView(cursor);
            params.x -= (w - Ui.dp(this, 44));
        } else {
            root.addView(cursor);
            root.addView(waveform);
            root.addView(label);
            params.x += (w - Ui.dp(this, 44));
        }
        labelOnLeft = wantLeft;
        params.x = clamp(params.x, -cursorOffsetX(),
                dm.widthPixels - Ui.dp(this, 44) - cursorOffsetX());
        updateLayout();
    }

    private void updateLayout() {
        if (root == null || wm == null || params == null) return;
        try {
            wm.updateViewLayout(root, params);
        } catch (Exception ignored) {
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Smoothly fly the cursor so its tip lands on (x, y) on screen. */
    private void flyTo(final int x, final int y, final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (root == null || params == null) return;
                if (text != null) setLabel(text, true);
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                final int fromX = params.x;
                final int fromY = params.y;
                final int toX = clamp(x - Ui.dp(OverlayService.this, 22)
                        - cursorOffsetX(), -cursorOffsetX(),
                        dm.widthPixels - Ui.dp(OverlayService.this, 44)
                                - cursorOffsetX());
                final int toY = clamp(y - Ui.dp(OverlayService.this, 22), 0,
                        Math.max(0, dm.heightPixels - Ui.dp(OverlayService.this, 44)));
                if (flyAnimator != null) flyAnimator.cancel();
                flyAnimator = ValueAnimator.ofFloat(0f, 1f);
                flyAnimator.setDuration(Math.round(480 / Store.cursorSpeed(OverlayService.this)));
                flyAnimator.setInterpolator(
                        new android.view.animation.DecelerateInterpolator(1.6f));
                flyAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        float t = (Float) a.getAnimatedValue();
                        params.x = Math.round(fromX + (toX - fromX) * t);
                        params.y = Math.round(fromY + (toY - fromY) * t);
                        updateLayout();
                    }
                });
                flyAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        // Little press dip when it lands on the target.
                        flipLabelSide();
                        if (cursor != null) {
                            cursor.setPressedLook(true);
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (cursor != null) cursor.setPressedLook(false);
                                }
                            }, 180);
                        }
                    }
                });
                flyAnimator.start();
            }
        });
    }

    /** Glide back to the rest position when idle again. */
    private void returnToRest() {
        if (restX < 0) return;
        flyTo(restX + Ui.dp(this, 22), restY + Ui.dp(this, 22), null);
    }

    private void setMode(final Mode m, final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                mode = m;
                if (waveform != null) {
                    waveform.setState(m == Mode.LISTENING
                            ? Ui.WaveformView.LISTENING
                            : m == Mode.SPEAKING
                            ? Ui.WaveformView.SPEAKING
                            : m == Mode.PAUSED
                            ? Ui.WaveformView.PAUSED
                            : Ui.WaveformView.THINKING);
                }
                if (pulse != null) {
                    pulse.cancel();
                    pulse = null;
                }
                if (cursor != null) {
                    cursor.setScaleX(1f);
                    cursor.setScaleY(1f);
                    cursor.setAlpha(1f);
                    cursor.setState(m == Mode.LISTENING ? Ui.CursorView.LISTENING
                            : m == Mode.PAUSED ? Ui.CursorView.PAUSED
                            : Ui.CursorView.WORKING);
                }
                ui.removeCallbacks(dotsTick);
                if (m == Mode.LISTENING) {
                    if (continuousActive && liveTranscript.isEmpty()) {
                        setLabel("Scrolling " + continuousDir
                                + "… say stop", true);
                    } else if (liveTranscript.isEmpty()) {
                        setLabel(null, false);
                        returnToRest();
                    } else if (text != null) {
                        setLabel(text, true);
                    }
                    if (cursor != null) {
                        pulse = ObjectAnimator.ofFloat(cursor, "scaleX", 1f, 1.12f);
                        pulse.setDuration(550);
                        pulse.setRepeatMode(ValueAnimator.REVERSE);
                        pulse.setRepeatCount(ValueAnimator.INFINITE);
                        pulse.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                            @Override
                            public void onAnimationUpdate(ValueAnimator a) {
                                float s = (Float) a.getAnimatedValue();
                                cursor.setScaleY(s);
                            }
                        });
                        pulse.start();
                    }
                } else if (text != null) {
                    setLabel(text, m == Mode.WORKING || m == Mode.SPEAKING);
                }
                if (m == Mode.WORKING) {
                    ui.postDelayed(dotsTick, 450);
                    final int gen = ++workingGen;
                    // Never stick on a working label: if no state change
                    // arrives in time, stop and go back to Listening.
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (gen == workingGen && mode == Mode.WORKING
                                    && !userPaused) {
                                LogBook.add("Took too long — back to listening.");
                                commandGen++;
                                AgentEngine.stop(null);
                                startListening();
                            }
                        }
                    }, 120000); // slow 4G + model retries need room
                } else {
                    workingGen++;
                }
                if (m == Mode.PAUSED) updateExecIndicator();
            }
        });
    }

    private boolean lightScreen = false;
    private final Runnable contrastTick = new Runnable() {
        @Override public void run() {
            if (root == null) return;
            ui.postDelayed(this, 1500);
            AgentService svc = AgentService.instance;
            if (svc == null || Store.highContrast(OverlayService.this)) return;
            if ((label == null || label.getVisibility() != View.VISIBLE)
                    && (execIndicator == null
                    || execIndicator.getVisibility() != View.VISIBLE)) return;
            new Thread(new Runnable() {
                @Override public void run() {
                    AgentService s = AgentService.instance;
                    if (s == null) return;
                    final double lum = s.screenLuminance();
                    if (lum < 0) return;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            applyContrast(lum > 0.55);
                        }
                    });
                }
            }, "androfall-contrast").start();
        }
    };

    /** Adaptive glass: dark text/pale glass on white screens,
     *  white text/dark glass on dark screens, switched live. */
    private void applyContrast(boolean light) {
        if (light == lightScreen && label != null
                && label.getCurrentTextColor()
                        == (light ? 0xFF14213D : 0xFFFFFFFF)) return;
        lightScreen = light;
        if (label != null && !Store.highContrast(this)) {
            label.setBackground(Ui.glass(this, 18, light));
            label.setTextColor(light ? 0xFF14213D : 0xFFFFFFFF);
            label.setShadowLayer(Ui.dp(this, 4), 0, Ui.dp(this, 1),
                    light ? 0x33FFFFFF : 0x99000000);
        }
        if (execIndicator != null) {
            execIndicator.setBackground(Ui.glass(this, 24, light));
            execIndicator.setTextColor(light ? 0xFF14213D : 0xFFEEF2FF);
        }
    }

    /**
     * Text beside the cursor: his live words while he talks, the action
     * while working. Null/empty hides it — idle is just the cursor.
     */
    private void setLabel(final String text, final boolean expanded) {
        if (label == null) return;
        Runnable apply = new Runnable() {
            @Override
            public void run() {
                if (label == null) return;
                if (text == null || text.isEmpty()
                        || text.equals("Listening…") && liveTranscript.isEmpty()
                        && mode == Mode.LISTENING) {
                    // While working, "Listening…" with dots is the progress
                    // sign; while idle-listening, no text at all.
                    if (mode != Mode.WORKING) {
                        label.setVisibility(View.GONE);
                        return;
                    }
                }
                boolean wasHidden = label.getVisibility() != View.VISIBLE;
                label.setVisibility(View.VISIBLE);
                label.setText(text);
                label.setTextSize(expanded ? 16 : 14);
                if (wasHidden && !Ui.reducedMotion(OverlayService.this)) {
                    // Smooth expand in, Freefall-style.
                    label.setAlpha(0f);
                    label.setScaleX(0.92f);
                    label.setScaleY(0.92f);
                    label.setPivotX(0f);
                    label.animate().alpha(1f).scaleX(1f).scaleY(1f)
                            .setDuration(240)
                            .setInterpolator(new android.view.animation
                                    .DecelerateInterpolator(1.6f))
                            .start();
                }
                label.setMaxWidth(Ui.dp(OverlayService.this, expanded ? 280 : 220));
                label.setMaxLines(expanded ? 5 : 3);
                label.setEllipsize(expanded ? null
                        : android.text.TextUtils.TruncateAt.END);
                // Keep the whole companion on screen as the text grows.
                if (root != null) {
                    root.post(new Runnable() {
                        @Override
                        public void run() {
                            android.util.DisplayMetrics dm =
                                    getResources().getDisplayMetrics();
                            flipLabelSide();
                            params.x = clamp(params.x, -cursorOffsetX(),
                                    dm.widthPixels
                                            - Ui.dp(OverlayService.this, 44)
                                            - cursorOffsetX());
                            params.y = clamp(params.y, 0,
                                    Math.max(0, dm.heightPixels - root.getHeight()));
                            updateLayout();
                        }
                    });
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run();
        else ui.post(apply);
    }

    // ----------------------------------------------------------------- voice

    /**
     * Stop whatever is executing RIGHT NOW — continuous scroll,
     * planner/agent task, queued commands — and clear the bottom
     * indicator. Used by every stop synonym, cursor tap while
     * working, and takeover, so no path leaves a stale
     * "Executing: …" under a Paused cursor (Master's screenshot).
     * Listening state is the caller's choice.
     */
    private void stopExecuting(String why) {
        plannedStep = null;
        liveTranslateActive = false;
        liveTranslatePaused = false;
        liveTranslateGen++;
        if (tts != null) tts.stop();
        commandGen++;
        if (continuousActive) stopContinuous(why);
        AgentEngine.stop(why);
        executingNow = null;
        commandQueue.clear();
        pendingQuestion = null;
        liveTranscript = "";
        updateExecIndicator();
    }

    /** Pause: stop executing, mic off, indicator accurate. */
    private void pauseAll() {
        stopExecuting("Paused by you.");
        userPaused = true;
        if (live != null) { live.cancel(); live = null; }
        if (capture != null) capture.stop();
        releaseWakeLock();
        setMode(Mode.PAUSED, "Paused — tap cursor to listen");
        updateExecIndicator();
    }

    /** Tap cursor = pause/resume. While working, tap stops the task and pauses. */
    private void onCursorTap() {
        // Mode can read LISTENING while an agent task runs (speech
        // start flips it) — executing state wins over mode, so a
        // tap always stops the task instead of only muting the mic
        // and leaving "Executing: …" stale under Paused.
        if (mode == Mode.PAUSED && !AgentEngine.isRunning()
                && !continuousActive) {
            userPaused = false;
            startListening();
            return;
        }
        if (mode == Mode.SPEAKING) {
            listenAfterSpeech = false;
            speechGen++;
            if (tts != null) tts.stop();
        }
        pauseAll();
    }

    private void askAndListen(String question) {
        setMode(Mode.SPEAKING, question);
        speak(question, true);
    }

    /** Begin (or resume) continuous listening, unless the user paused it. */
    private void startListening() {
        if ((AgentEngine.isRunning() || continuousActive)
                && !userPaused) {
            // Executing, but ears stay open for queued commands/stop.
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ensureLive();
                capture.start();
                acquireWakeLock();
                ui.removeCallbacks(micWatchdog);
                ui.postDelayed(micWatchdog, 3000);
            }
            return;
        }
        if (userPaused) {
            setMode(Mode.PAUSED, "Paused — tap cursor to listen");
            return;
        }
        if (AudioCapture.micBusyWithCall(this)) {
            setMode(Mode.PAUSED, "Mic busy — will retry by itself");
            if (!micRetryLogged) {
                micRetryLogged = true;
                LogBook.add("Mic is busy (a call is using it). Androfall will "
                        + "start listening by itself when the call ends.");
            }
            ui.removeCallbacks(micRetry);
            ui.postDelayed(micRetry, 5000);
            return;
        }
        micRetryLogged = false;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            LogBook.add("Mic permission missing — allow Microphone in Setup. "
                    + "Pointer is on, but Androfall cannot hear you.");
            setMode(Mode.PAUSED, "Allow microphone in Setup");
            return;
        }
        if (KeyGate.isValid(this, Store.geminiKey(this))) keyInvalidAnnounced = false;
        boolean voskReady = vosk != null && vosk.isReady();
        setMode(Mode.LISTENING, voskReady ? "Listening…" : "Loading speech…");
        LogBook.add("Listening probe: mic permission granted, overlay "
                + (Settings.canDrawOverlays(this) ? "on" : "OFF")
                + ", accessibility "
                + (AgentService.instance != null ? "on" : "not connected")
                + ", active API "
                + (Store.activeEntry(this) == null
                        ? "none (local commands only)"
                        : Store.providerDisplay(Store.activeEntry(this).provider)
                                + " / " + Store.activeEntry(this).model)
                + ", on-device speech "
                + (voskReady ? "ready" : "loading") + ".");
        // Pre-warm DNS/TLS so Gemini verification is snappy; Live only
        // pre-warms when on-device ears are unavailable (see ensureLive).
        GeminiClient.prewarm(this, Store.geminiKey(this));
        ensureLive();
        capture.start();
        acquireWakeLock();
        // Periodic watchdog: a stop/resume race (e.g. right after
        // launching a game) must never leave the mic dead while the
        // cursor is on. Checked every 3 s for as long as we listen.
        ui.removeCallbacks(micWatchdog);
        ui.postDelayed(micWatchdog, 3000);
    }

    /**
     * Gemini Live is the fallback ears only. When on-device recognition
     * is ready it gives instant words and Gemini verifies whole-audio
     * within a hard budget — streaming Live as well would double the
     * network and, with a bad key, spam model switches. A known-bad key
     * never connects at all.
     */
    private void ensureLive() {
        if (vosk != null && vosk.isReady()) return;
        String key = Store.geminiKey(this);
        if (!KeyGate.geminiAllowed(this, key)) return;
        if (live == null || live.isDead()) {
            live = new LiveTranscriber(this, key, liveListener());
        }
        live.start();
    }

    /** Show the bad-key message beside the cursor once, then listen on. */
    private void announceKeyInvalidOnce() {
        if (!keyInvalidAnnounced) {
            keyInvalidAnnounced = true;
            setMode(Mode.WORKING, KeyGate.INVALID_MESSAGE);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!userPaused && mode == Mode.WORKING) {
                        liveTranscript = "";
                        startListening();
                    }
                }
            }, 2200);
        } else {
            liveTranscript = "";
            startListening();
        }
    }

    private final AudioCapture.Listener captureListener = new AudioCapture.Listener() {
        @Override
        public void onSpeechStart() {
            if (pendingFallback != null && !pendingFallback.isEmpty()
                    && !utteranceHandled) {
                // New speech while verifying the last utterance:
                // the new command wins, old verification is dropped.
                commandGen++;
                pendingFallback = "";
                pendingWav = null;
                LogBook.add("New command heard — previous check dropped.");
            }
            utteranceId++;
            utteranceHandled = false;
            chunkCount = 0;
            interimSeen = false;
            voskPartialSeen = false;
            if (vosk != null) vosk.begin();
            if (capture != null) capture.setSilenceMs(AudioCapture.BASE_SILENCE_MS);
            speechStartedAt = System.currentTimeMillis();
            synchronized (utterancePcm) { utterancePcm.reset(); }
            scheduleChunkCheck(utteranceId);
            // Begin the Live utterance NOW, on the capture thread: posting
            // to the UI first meant the opening PCM arrived before the
            // utterance existed and the first words were dropped.
            if (!userPaused) {
                liveTranscript = "";
                ensureLive();
                if (live != null) live.beginUtterance();
            }
            final int gen = commandGen;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != commandGen || userPaused) return;
                    // While a task executes, stay WORKING: flipping to
                    // LISTENING made cursor-tap only mute the mic and
                    // left the agent + Executing indicator running.
                    if (!AgentEngine.isRunning() && !continuousActive) {
                        setMode(Mode.LISTENING, "Listening…");
                    }
                }
            });
        }

        @Override
        public void onPcm(byte[] pcm) {
            if (waveform != null && pcm.length >= 2) {
                double sum = 0;
                int n = Math.min(pcm.length / 2, 800);
                for (int i = 0; i < n; i++) {
                    int v = (pcm[2 * i] & 0xFF) | (pcm[2 * i + 1] << 8);
                    sum += (double) v * v;
                }
                double rms = Math.sqrt(sum / Math.max(1, n)) / 32768.0;
                final float lvl = (float) Math.min(1.0, rms * 6.0);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (waveform != null) waveform.setLevel(lvl);
                    }
                });
            }
            synchronized (utterancePcm) {
                if (utterancePcm.size() < 16000 * 2 * 25) {
                    utterancePcm.write(pcm, 0, pcm.length);
                }
            }
            // On-device partials first: instant words beside the cursor.
            if (vosk != null && vosk.isReady()) {
                String partial = vosk.feed(pcm);
                if (partial != null && !utteranceHandled) {
                    voskPartialSeen = true;
                    interimSeen = true; // no chunk fallback needed
                    final String text = partial;
                    final int id = utteranceId;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (userPaused || utteranceHandled) return;
                            liveTranscript = text;
                            setLabel("\u201c" + text + "\u201d", true);
                            adaptEndpoint(text);
                        }
                    });
                }
            }
            LiveTranscriber l = live;
            if (l != null) l.sendPcm(pcm);
        }

        @Override
        public void onSpeechEnd(final byte[] wav, final boolean valid,
                                final boolean mediaPlaying, final double peakRms) {
            utteranceMediaPlaying = mediaPlaying;
            if (!valid) {
                // Just a noise: end the live utterance quietly, keep the
                // warm session, capture keeps listening.
                if (live != null) live.finish();
                return;
            }
            capture.stop(); // mic closed while transcribing/acting
            // Chosen language is not English/auto: on-device Vosk is
            // English-only and would only garble Bangla/Hindi/…, so
            // the brain STT hears it directly (live words come back
            // in his script). English/auto keep the instant path.
            String lang = Store.language(OverlayService.this);
            if (!lang.equals("auto") && !lang.equals("en")
                    && KeyGate.geminiAllowed(OverlayService.this,
                            Store.geminiKey(OverlayService.this))) {
                if (live != null) live.abandonUtterance();
                final int genL = commandGen;
                if (AgentEngine.isRunning() || continuousActive) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (!userPaused) startListening();
                        }
                    });
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!userPaused) transcribeAndRun(wav, genL);
                    }
                });
                return;
            }
            // Paired listening: on-device (lgraph + grammar) gives the
            // instant words; Gemini speech-to-text verifies every
            // non-trivial command before acting, raced against a hard
            // ~1.5 s budget so it never feels slow. Instant exact
            // commands (home/back/open exact app) never wait at all.
            // With a bad key, the on-device grammar result stands.
            if (vosk != null && vosk.isReady() && !utteranceHandled) {
                final VoskStt.Result vr = vosk.finish();
                if (!vr.text.isEmpty()) {
                    CommandFilter.Verdict verdict = CommandFilter.classify(vr.text);
                    boolean clear = verdict.kind != CommandFilter.Kind.IGNORE;
                    boolean confident = vr.confidence < 0 || vr.confidence >= 0.62;
                    if (mediaPlaying && vr.confidence >= 0
                            && vr.confidence < 0.45 && !clear) {
                        // Speech-like game noise, not Master: silent.
                        if (live != null) live.abandonUtterance();
                        liveTranscript = "";
                        ui.post(new Runnable() {
                            @Override
                            public void run() { startListening(); }
                        });
                        return;
                    }
                    LogBook.add("Heard on-device: \u201c" + vr.text + "\u201d");
                    final String heard = vr.text;
                    final int gen = commandGen;
                    boolean confidentInstant = vr.confidence < 0
                            || vr.confidence >= 0.70
                            || verdict.kind == CommandFilter.Kind.STOP_ACTION;
                    if (clear && confidentInstant && isInstantExact(verdict)) {
                        utteranceHandled = true;
                        if (live != null) live.abandonUtterance();
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!userPaused) onHeard(heard, false);
                            }
                        });
                        return;
                    }
                    if (!clear && lang.equals("en") && vr.confidence >= 0.85
                            && vr.text.trim().split(" ").length <= 2) {
                        if (live != null) live.abandonUtterance();
                        liveTranscript = "";
                        ui.post(new Runnable() {
                            @Override
                            public void run() { startListening(); }
                        });
                        return;
                    }
                    if (AgentEngine.isRunning() || continuousActive) {
                        // A task is executing: mic must stay live so
                        // "stop" lands instantly, even while this
                        // utterance is being verified.
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (!userPaused) startListening();
                            }
                        });
                    }
                    if (KeyGate.geminiAllowed(OverlayService.this,
                            Store.geminiKey(OverlayService.this))) {
                        // Verify/correct with Gemini STT, hints included.
                        if (live != null) live.abandonUtterance();
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!userPaused) {
                                    verifyWithGemini(wav, gen, heard,
                                            vr.confidence, verdict);
                                }
                            }
                        });
                        return;
                    }
                    // Key missing/invalid: local grammar result stands.
                    if (live != null) live.abandonUtterance();
                    if (clear) {
                        utteranceHandled = true;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!userPaused) onHeard(heard, false);
                            }
                        });
                    } else {
                        liveTranscript = "";
                        ui.post(new Runnable() {
                            @Override
                            public void run() { startListening(); }
                        });
                    }
                    return;
                }
                // On-device heard nothing: Gemini may still catch it,
                // but only with a usable key.
                if (!KeyGate.geminiAllowed(OverlayService.this,
                        Store.geminiKey(OverlayService.this))) {
                    liveTranscript = "";
                    ui.post(new Runnable() {
                        @Override
                        public void run() { startListening(); }
                    });
                    return;
                }
            }
            if ((vosk == null || !vosk.isReady())
                    && !KeyGate.geminiAllowed(OverlayService.this,
                            Store.geminiKey(OverlayService.this))) {
                // Spoke before on-device speech finished loading and no
                // Gemini key to fall back on: keep the words, process
                // them the moment Vosk is ready. Never drop silently.
                final byte[] pcmCopy;
                synchronized (utterancePcm) { pcmCopy = utterancePcm.toByteArray(); }
                final int gen0 = commandGen;
                ui.post(new Runnable() {
                    @Override public void run() {
                        setMode(Mode.WORKING, "Loading speech…");
                        processBufferedWhenVoskReady(pcmCopy, gen0, 0);
                    }
                });
                return;
            }
            pendingWav = wav;
            pendingFallback = "";
            final int gen = commandGen;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != commandGen) return;
                    if (!KeyGate.geminiAllowed(OverlayService.this,
                            Store.geminiKey(OverlayService.this))) {
                        pendingWav = null;
                        if (live != null) live.abandonUtterance();
                        announceKeyInvalidOnce();
                        return;
                    }
                    // His words, or just Listening with animated dots.
                    // Never a placeholder like "Heard you…".
                    setMode(Mode.WORKING,
                            liveTranscript.isEmpty() ? "Listening…" : "“" + liveTranscript + "”");
                    LiveTranscriber l = live;
                    if (l != null) {
                        l.finish();
                    } else {
                        transcribeAndRun(wav, gen);
                    }
                }
            });
        }

        @Override
        public void onMicSource(String message) {
            LogBook.add(message);
        }

        @Override
        public void onMicProblem(final String message) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (userPaused) return;
                    LogBook.add(message);
                    if (message.toLowerCase().contains("permission")) {
                        userPaused = true; // setup problem, not a transient one
                        setMode(Mode.PAUSED, message);
                        return;
                    }
                    // Transient (call using the mic etc.): retry by itself.
                    setMode(Mode.PAUSED, message);
                    ui.removeCallbacks(micRetry);
                    ui.postDelayed(micRetry, 5000);
                }
            });
        }
    };

    private void processBufferedWhenVoskReady(final byte[] pcm,
            final int gen, final int tries) {
        if (userPaused || gen != commandGen) return;
        if (vosk != null && vosk.isReady()) {
            vosk.begin();
            for (int off = 0; off < pcm.length; off += 4096) {
                int len = Math.min(4096, pcm.length - off);
                byte[] chunk = new byte[len];
                System.arraycopy(pcm, off, chunk, 0, len);
                vosk.feed(chunk);
            }
            VoskStt.Result vr = vosk.finish();
            LogBook.add("Heard on-device (buffered): \u201c" + vr.text + "\u201d");
            if (!vr.text.isEmpty()
                    && CommandFilter.classify(vr.text).kind
                            != CommandFilter.Kind.IGNORE) {
                onHeard(vr.text, false);
            } else {
                setLabel("Say it again - speech is ready now", true);
                startListening();
            }
            return;
        }
        if (vosk != null && vosk.isFailed()) {
            setLabel("On-device speech failed - add Gemini key in Setup", true);
            LogBook.add("On-device speech failed and no Gemini key: "
                    + "cannot transcribe. Add a key in Setup.");
            startListening();
            return;
        }
        if (tries > 40) {
            setLabel("Speech still loading - say it again", true);
            startListening();
            return;
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                processBufferedWhenVoskReady(pcm, gen, tries + 1);
            }
        }, 700);
    }

    private LiveTranscriber.Listener liveListener() {
        return new LiveTranscriber.Listener() {
            @Override
            public void onInterim(final String text) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (userPaused || utteranceHandled || voskPartialSeen) return;
                        interimSeen = true;
                        liveTranscript = text;
                        // Words appear live beside the cursor.
                        setLabel("“" + text + "”", true);
                        adaptEndpoint(text);
                    }
                });
            }

            @Override
            public void onDone(final String transcript) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (userPaused) return;
                        String heard = transcript == null ? "" : transcript.trim();
                        if (heard.isEmpty()) {
                            if (pendingWav != null) {
                                transcribeAndRun(pendingWav, commandGen);
                            } else if (mode == Mode.WORKING) {
                                startListening();
                            }
                            return;
                        }
                        pendingWav = null;
                        LogBook.add("Heard: “" + heard + "”");
                        onHeard(heard, false);
                    }
                });
            }

            @Override
            public void onError(final String shortReason, final String detail) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (live != null && live.isDead()) live = null;
                        if (userPaused) return;
                        boolean noTranscript = detail != null
                                && detail.contains("no transcript");
                        if (noTranscript) {
                            // Silent fallback; log this once, never spam.
                            if (!liveNoTranscriptLogged) {
                                liveNoTranscriptLogged = true;
                                LogBook.add(detail + " Falling back to whole-audio "
                                        + "transcription.");
                            }
                        } else if (detail != null && detail.contains(
                                "Gemini key not valid")) {
                            // Terminal: no whole-audio retry with a bad key.
                            pendingWav = null;
                            announceKeyInvalidOnce();
                            return;
                        } else {
                            LogBook.addOnce("live:" + shortReason, detail);
                        }
                        if (pendingWav != null) {
                            transcribeAndRun(pendingWav, commandGen);
                        } else if (mode == Mode.WORKING) {
                            startListening();
                        }
                    }
                });
            }

            @Override
            public void onModelSwitch(String fromModel, String toModel, String shortReason) {
                String line = shortReason + " — switched live model to " + toModel + ".";
                LogBook.addOnce("live-switch:" + fromModel + "->" + toModel, line);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (liveTranscript.isEmpty()) setLabel(line, true);
                    }
                });
            }
        };
    }

    /**
     * Instant commands that never wait for Gemini: exact local phrases
     * and opening an app whose name matched exactly. Everything else is
     * non-trivial and gets Gemini verification (within the budget).
     */
    private boolean isInstantExact(CommandFilter.Verdict verdict) {
        switch (verdict.kind) {
            case HOME: case BACK: case RECENTS: case APP_DRAWER:
            case SCROLL_UP: case SCROLL_DOWN:
            case SCROLL_LEFT: case SCROLL_RIGHT:
            case FLASHLIGHT: case VOLUME:
            case STOP_LISTENING: case CLOSE: case REPEAT:
            case CONTINUOUS_SCROLL: case STOP_ACTION: case CURSOR_SPEED:
                return true;
            case OPEN_APP:
                // Only an exact/alias app name launches instantly. A
                // fuzzy (possibly misheard) name is non-trivial: Gemini
                // speech-to-text verifies it first within the budget,
                // so a mishear never opens the wrong app. No key or a
                // slow network falls back to the on-device result.
                return AppMatcher.isExact(verdict.argument,
                        InstalledApps.list(this));
            default:
                return false;
        }
    }

    /**
     * Gemini speech-to-text verification, snappy by design: it runs in
     * parallel while the on-device words are shown, with the on-device
     * transcript + installed app names as hints. Hard budget ~1.5 s —
     * if Gemini has not answered by then, act on the on-device result
     * and ignore the late answer. If they disagree in time, Gemini's
     * transcript wins for meaning. Both transcripts are logged plainly.
     */
    private void verifyWithGemini(byte[] wav, int gen, String onDeviceText,
                                  double confidence,
                                  CommandFilter.Verdict verdict) {
        pendingWav = wav;
        pendingFallback = onDeviceText;
        liveTranscript = onDeviceText;
        setMode(Mode.WORKING, "Listening\u2026");
        // Suspicious on-device text = possibly Bangla/Hindi heard by
        // an English recognizer, a partial ("open face", "the for"),
        // or a sentence whose meaning needs the brain transcript
        // ("open the first modification" for notification). Acting
        // on that after 1.5 s and ignoring the correct late brain
        // transcript was Master's log failure. Wait for the brain.
        boolean suspicious = verdict == null
                || verdict.kind == CommandFilter.Kind.IGNORE
                || verdict.kind == CommandFilter.Kind.GEMINI
                || (confidence >= 0 && confidence < 0.72)
                || CommandFilter.looksIncomplete(onDeviceText)
                || CommandFilter.looksRomanBanglaHindi(onDeviceText)
                || (verdict.kind == CommandFilter.Kind.OPEN_APP
                        && !AppMatcher.isExact(verdict.argument,
                                InstalledApps.list(this)));
        scheduleVerifyTimeout(gen, suspicious, 0);
        transcribeAndRun(wav, gen, onDeviceText);
        // Ears stay open while the brain hears: a new command
        // (e.g. "scroll down") is heard at once and supersedes
        // this verification instead of being lost in a stuck state.
        ui.post(new Runnable() {
            @Override public void run() {
                if (!userPaused) startListening();
            }
        });
    }

    private void scheduleVerifyTimeout(final int gen,
                                       final boolean suspicious,
                                       final int stage) {
        long wait = suspicious ? (stage == 0 ? 6000 : 6000) : 1200;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != commandGen || userPaused || utteranceHandled) return;
                String fallback = pendingFallback;
                CommandFilter.Verdict v = fallback == null ? null
                        : CommandFilter.classify(fallback);
                boolean clearFallback = v != null
                        && v.kind != CommandFilter.Kind.IGNORE
                        && !CommandFilter.looksIncomplete(fallback);
                if (suspicious && stage == 0) {
                    // Brain still working: keep waiting, do not act
                    // on garbage and do not drop the utterance. The
                    // late brain transcript will supersede it.
                    LogBook.add("Brain hearing is slow — waiting for it "
                            + "instead of acting on on-device: \u201c"
                            + fallback + "\u201d");
                    setMode(Mode.WORKING, "Listening\u2026");
                    scheduleVerifyTimeout(gen, true, 1);
                    return;
                }
                utteranceHandled = true;
                pendingWav = null;
                pendingFallback = "";
                if (clearFallback) {
                    LogBook.add("Brain hearing gave nothing in time — "
                            + "acting on on-device: \u201c" + fallback + "\u201d");
                    onHeard(fallback, false);
                } else {
                    LogBook.add("Could not hear that clearly — "
                            + "not acting on: \u201c" + fallback + "\u201d");
                    liveTranscript = "";
                    setLabel("Say it once more", true);
                    startListening();
                }
            }
        }, wait);
    }

    private void transcribeAndRun(final byte[] wav, final int gen) {
        transcribeAndRun(wav, gen, "");
    }

    /**
     * Whole-audio Gemini transcription. Audio is silence-trimmed and
     * compressed (AAC ~2 KB/s) — smallest payload. With an on-device
     * fallback, any Gemini failure (including a refused key) simply
     * acts on the on-device result; the key gate stops all retries.
     */
    private void transcribeAndRun(final byte[] wav, final int gen,
                                  final String onDeviceText) {
        final String key = Store.geminiKey(this);
        if (!KeyGate.geminiAllowed(this, key)) {
            pendingWav = null;
            if (onDeviceText != null && !onDeviceText.isEmpty()
                    && !utteranceHandled) {
                utteranceHandled = true;
                pendingFallback = "";
                onHeard(onDeviceText, false);
            } else if (key.isEmpty()) {
                setMode(Mode.WORKING, "Add your Gemini key in Androfall");
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!userPaused && mode == Mode.WORKING) startListening();
                    }
                }, 1800);
            } else {
                announceKeyInvalidOnce();
            }
            return;
        }
        final String model = Store.model(this);
        final String hint = "Common commands: \"go to the app drawer\" "
                + "(the app drawer, NOT the Drive app), \"open app drawer\", "
                + "\"go home\", \"go back\", \"scroll down\", \"open <app>\". "
                + "\"open Drive\" / \"open Google Drive\" is the Drive app. "
                + (onDeviceText == null || onDeviceText.isEmpty() ? ""
                : "On-device recognizer heard: \"" + onDeviceText + "\". ")
                + "Installed apps: " + InstalledApps.namesHint(this, 80) + ".";
        setMode(Mode.WORKING,
                liveTranscript.isEmpty() ? "Listening…" : "“" + liveTranscript + "”");
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] pcm = wav.length > 44
                        ? java.util.Arrays.copyOfRange(wav, 44, wav.length) : wav;
                pcm = AudioCompressor.trimSilence(pcm);
                byte[] aac = AudioCompressor.toAac(pcm);
                BrainProvider.Result r;
                if (aac != null) {
                    r = new GeminiClient(OverlayService.this).transcribe(key, model,
                            Base64.encodeToString(aac, Base64.NO_WRAP),
                            "audio/aac", hint);
                    // One WAV retry only when the format itself was
                    // rejected — never for a bad key/quota/network, where
                    // retrying just spams and burns data.
                    if (r.error != null && r.httpCode == 400 && !r.keyInvalid) {
                        byte[] small = AudioCompressor.toWav8k(pcm);
                        r = new GeminiClient(OverlayService.this).transcribe(key, model,
                                Base64.encodeToString(small, Base64.NO_WRAP),
                                "audio/wav", hint);
                    }
                } else {
                    byte[] small = AudioCompressor.toWav8k(pcm);
                    r = new GeminiClient(OverlayService.this).transcribe(key, model,
                            Base64.encodeToString(small, Base64.NO_WRAP),
                            "audio/wav", hint);
                }
                final BrainProvider.Result result = r;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != commandGen || userPaused) return;
                        String geminiText = result.error == null && result.text != null
                                ? result.text.trim() : "";
                        if (utteranceHandled) {
                            // Budget already acted on the on-device result.
                            if (!geminiText.isEmpty()) {
                                LogBook.add("Brain heard (late): \u201c"
                                        + geminiText + "\u201d");
                            }
                            return;
                        }
                        utteranceHandled = true;
                        pendingWav = null;
                        String fallback = pendingFallback;
                        pendingFallback = "";
                        if (!geminiText.isEmpty()) {
                            LogBook.add("Gemini heard: \u201c" + geminiText + "\u201d");
                            onHeard(geminiText, false);
                            return;
                        }
                        if (fallback != null && !fallback.isEmpty()) {
                            if (result.keyInvalid) {
                                boolean alreadyAnnounced = keyInvalidAnnounced;
                                announceKeyInvalidOnce();
                                // Still act on the on-device command.
                                ui.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!userPaused) onHeard(fallback, false);
                                    }
                                }, alreadyAnnounced ? 400 : 2300);
                            } else {
                                LogBook.add("Gemini verify gave nothing ("
                                        + (result.shortError != null
                                        ? result.shortError : "empty")
                                        + ") — acting on on-device: \u201c"
                                        + fallback + "\u201d");
                                onHeard(fallback, false);
                            }
                            return;
                        }
                        if (result.error != null) {
                            if (result.keyInvalid) {
                                announceKeyInvalidOnce();
                                return;
                            }
                            String shortReason = result.shortError != null
                                    ? result.shortError : "Gemini problem";
                            LogBook.addOnce("transcribe:" + shortReason,
                                    result.error + " Back to listening by itself.");
                            setMode(Mode.WORKING, shortReason + " — listening again");
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (!userPaused && mode == Mode.WORKING) {
                                        liveTranscript = "";
                                        startListening();
                                    }
                                }
                            }, 1800);
                            return;
                        }
                        liveTranscript = "";
                        startListening();
                    }
                });
            }
        }, "freefall-transcribe").start();
    }

    /**
     * Partials are DISPLAY ONLY — never acted on. In 0.0.14 a partial
     * that already looked like a complete instant command acted after
     * 350 ms unchanged, so "open the fourth photo in the December
     * twenty three" fired on "photo" before Master finished speaking.
     * Now nothing acts until the utterance actually ends (silence
     * endpoint in AudioCapture). While he speaks, his live words show
     * beside the pointer and the endpoint adapts: a sentence that
     * looks unfinished gets a longer silence window.
     */
    private void adaptEndpoint(String partialText) {
        if (capture == null) return;
        String t = CommandFilter.normalize(partialText);
        if ((continuousActive || AgentEngine.isRunning())
                && CommandFilter.classify(t).kind
                        == CommandFilter.Kind.STOP_ACTION) {
            capture.setSilenceMs(350); // stop must land instantly
            return;
        }
        long base = Store.assistive(this) ? 1700
                : AudioCapture.BASE_SILENCE_MS;
        capture.setSilenceMs(CommandFilter.looksIncomplete(partialText)
                ? Math.max(base, AudioCapture.INCOMPLETE_SILENCE_MS)
                : base);
    }

    /**
     * If Live interim words have not appeared after ~2.5 s of speech, send
     * a compressed chunk for transcription so his words still show
     * progressively beside the cursor. Capped, one at a time.
     */
    private void scheduleChunkCheck(final int id) {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (id != utteranceId || utteranceHandled || userPaused) return;
                if (vosk != null && vosk.isReady()) return; // words already instant
                if (!KeyGate.geminiAllowed(OverlayService.this,
                        Store.geminiKey(OverlayService.this))) return;
                if (interimSeen || chunkInFlight || chunkCount >= 3) return;
                if (System.currentTimeMillis() - speechStartedAt < 4000) {
                    scheduleChunkCheck(id);
                    return;
                }
                final byte[] pcm;
                synchronized (utterancePcm) { pcm = utterancePcm.toByteArray(); }
                if (pcm.length < 16000 * 2 * 2) { scheduleChunkCheck(id); return; }
                final String key = Store.geminiKey(OverlayService.this);
                if (key.isEmpty()) return;
                chunkInFlight = true;
                chunkCount++;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        byte[] aac = AudioCompressor.toAac(pcm);
                        BrainProvider.Result r = aac != null
                                ? new GeminiClient(OverlayService.this).transcribe(key, Store.model(OverlayService.this),
                                        Base64.encodeToString(aac, Base64.NO_WRAP), "audio/aac")
                                : new GeminiClient(OverlayService.this).transcribe(key, Store.model(OverlayService.this),
                                        Base64.encodeToString(
                                                AudioCompressor.toWav8k(pcm), Base64.NO_WRAP),
                                        "audio/wav");
                        final String text = r.error == null && r.text != null
                                ? r.text.trim() : "";
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                chunkInFlight = false;
                                if (id != utteranceId || utteranceHandled || userPaused) return;
                                if (!text.isEmpty() && !interimSeen) {
                                    liveTranscript = text;
                                    setLabel("\u201c" + text + "\u201d", true);
                                    adaptEndpoint(text);
                                }
                                scheduleChunkCheck(id);
                            }
                        });
                    }
                }, "freefall-chunk").start();
            }
        }, 900);
    }

    /**
     * One utterance, one fresh command. Non-commands are ignored silently.
     * A new command always overrides a pending question — it is never glued
     * onto the old task. Only a short non-command answer continues a task
     * Androfall genuinely had to ask about.
     */
    private void onHeard(String heard, boolean typed) {
        CommandFilter.Verdict verdict = CommandFilter.classify(heard);
        if (liveTranslateActive) {
            String n = CommandFilter.normalize(heard);
            if (verdict.kind == CommandFilter.Kind.STOP_ACTION
                    || verdict.kind == CommandFilter.Kind.STOP_LISTENING) {
                LogBook.add("Live translate stopped by you.");
                stopExecuting("Stopped.");
                startListening();
                return;
            }
            if (n.equals("pause") || n.contains("\u09a5\u09be\u09ae\u09cb \u098f\u0995\u099f\u09c1")
                    || n.equals("\u09a6\u09be\u0981\u09a1\u09be\u0993")) {
                liveTranslatePaused = true;
                if (tts != null) tts.stop();
                setLabel("Paused — say continue", true);
                startListening();
                return;
            }
            if (n.equals("continue") || n.equals("resume")
                    || n.contains("\u099a\u09be\u09b2\u09bf\u09af\u09bc\u09c7 \u09af\u09be\u0993")
                    || n.contains("\u0986\u09ac\u09be\u09b0 \u09aa\u09a1\u09bc")) {
                liveTranslatePaused = false;
                startListening();
                return;
            }
            if (n.contains("faster") || n.contains("\u09a4\u09be\u09a1\u09bc\u09be\u09a4\u09be\u09a1\u09bc\u09bf")) {
                liveTranslateSpeed = Math.min(1.8f, liveTranslateSpeed * 1.25f);
                startListening();
                return;
            }
            if (n.contains("slower") || n.contains("\u09a7\u09c0\u09b0\u09c7")) {
                liveTranslateSpeed = Math.max(0.6f, liveTranslateSpeed * 0.8f);
                startListening();
                return;
            }
        }
        if (verdict.kind == CommandFilter.Kind.LIVE_TRANSLATE) {
            startLiveTranslate();
            return;
        }
        if (verdict.kind == CommandFilter.Kind.STOP_ACTION
                && (continuousActive || AgentEngine.isRunning()
                        || executingNow != null || !commandQueue.isEmpty())) {
            // Stop (any synonym) interrupts ANY executing task —
            // continuous, planner-driven scroll, queued — instantly.
            // Queue cleared, indicator cleared, listening stays on.
            LogBook.add("Heard stop — stopping everything executing.");
            stopExecuting("Stopped by you.");
            startListening();
            return;
        }
        if (pendingQuestion != null && !typed
                && pendingQuestion.contains("Say yes to confirm")) {
            String answer = CommandFilter.normalize(heard);
            pendingQuestion = null;
            if (answer.equals("yes") || answer.equals("confirm")
                    || answer.equals("do it") || answer.equals("yes do it")) {
                LogBook.add("You confirmed the risky action.");
                runCommand(lastTask, heard, true);
                return;
            }
            LogBook.add("Risky action not confirmed — cancelled.");
            liveTranscript = "";
            startListening();
            return;
        }
        if (pendingQuestion != null && !typed) {
            boolean clearCommand = verdict.kind != CommandFilter.Kind.IGNORE;
            String question = pendingQuestion;
            pendingQuestion = null;
            if (!clearCommand) {
                // Short answer to a necessary question: continue that task.
                runCommand(lastTask + ". Answer to your question \"" + question
                        + "\": " + heard, heard);
                return;
            }
            // New command wins; the old question is dropped, not glued on.
        }
        String shortcut = Store.shortcutFor(this, heard);
        if (shortcut != null && !shortcut.isEmpty()) {
            LogBook.add("Shortcut \"" + heard + "\" -> " + shortcut);
            if ((AgentEngine.isRunning() || continuousActive)
                    && wantsQueue(heard)) {
                enqueueCommand(shortcut);
            } else {
                runCommand(shortcut, heard);
            }
            return;
        }
        if ((AgentEngine.isRunning() || continuousActive)
                && verdict.kind != CommandFilter.Kind.IGNORE
                && verdict.kind != CommandFilter.Kind.STOP_ACTION) {
            if (wantsQueue(heard)) {
                enqueueCommand(heard);
                return;
            }
            // New command replaces the running task (Master rule).
            LogBook.add("New command replaces running task: \""
                    + heard + "\"");
            stopExecuting("Previous task cancelled by new command.");
        }
        switch (verdict.kind) {
            case IGNORE:
                if (!typed) {
                    LogBook.add("Ignored (not a command): \"" + heard + "\"");
                    liveTranscript = "";
                    startListening(); // silent, straight back to listening
                    return;
                }
                runCommand(heard, heard);
                return;
            case STOP_ACTION:
                // Nothing executing: "stop" pauses as before.
                LogBook.add("Heard: \"" + heard + "\" — pausing listening.");
                pauseAll();
                return;
            case STOP_LISTENING:
                LogBook.add("Heard: \"" + heard + "\" — pausing listening.");
                pauseAll();
                return;
            case CLOSE:
                LogBook.add("Heard: \"" + heard + "\" — closing Androfall.");
                shutdown();
                return;
            case HOME:
            case BACK:
            case RECENTS:
            case APP_DRAWER:
            case SCROLL_UP:
            case SCROLL_DOWN:
            case SCROLL_LEFT:
            case SCROLL_RIGHT:
            case OPEN_APP:
            case TYPE_TEXT:
            case REPEAT:
            case CURSOR_SPEED:
            case CONTINUOUS_SCROLL:
                runLocal(verdict, heard);
                return;
            case PLAY_MUSIC:
            case OPEN_SEARCH:
            case FLASHLIGHT:
            case VOLUME:
                runLocal(verdict, heard);
                return;
            default:
                runCommand(heard, heard);
        }
    }

    /** Instant on-phone commands: no Gemini round-trip, one step, done. */
    private void runLocal(CommandFilter.Verdict verdict, String heard) {
        if (verdict.kind == CommandFilter.Kind.CONTINUOUS_SCROLL) {
            startContinuous(verdict.argument, heard);
            return;
        }
        capture.stop();
        AgentService svc = AgentService.instance;
        // Live screen watch: fingerprint BEFORE acting, verify after.
        final String beforeSig = svc != null ? drawerSig(svc) : "";
        String label;
        String logLine;
        switch (verdict.kind) {
            case HOME:
                if (!needAccessibility(svc)) return;
                svc.global(android.accessibilityservice.AccessibilityService
                        .GLOBAL_ACTION_HOME);
                label = "Home";
                logLine = "Pressed Home (local, instant).";
                break;
            case BACK:
                if (!needAccessibility(svc)) return;
                svc.global(android.accessibilityservice.AccessibilityService
                        .GLOBAL_ACTION_BACK);
                label = "Back";
                logLine = "Pressed Back (local, instant).";
                break;
            case RECENTS:
                if (!needAccessibility(svc)) return;
                svc.global(android.accessibilityservice.AccessibilityService
                        .GLOBAL_ACTION_RECENTS);
                label = "Recent apps";
                logLine = "Opened recent apps (local, instant).";
                break;
            case APP_DRAWER: {
                if (!needAccessibility(svc)) return;
                openAppDrawer(svc);
                label = "App drawer";
                logLine = "Opening app drawer (home, swipe, verify).";
                break;
            }
            case SCROLL_DOWN:
            case SCROLL_UP:
            case SCROLL_LEFT:
            case SCROLL_RIGHT: {
                if (!needAccessibility(svc)) return;
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                int cx = dm.widthPixels / 2;
                int cy = dm.heightPixels / 2;
                // Scroll left = content moves left = finger swipes
                // right; scroll right = swipe left. (0.0.15 bug:
                // "scroll to the left side" scrolled DOWN.)
                if (verdict.kind == CommandFilter.Kind.SCROLL_DOWN) {
                    flyTo(cx, cy, "Scrolling down…");
                    svc.swipe(cx, dm.heightPixels * 72 / 100, cx,
                            dm.heightPixels * 30 / 100, 300);
                    label = "Scrolled down";
                } else if (verdict.kind == CommandFilter.Kind.SCROLL_UP) {
                    flyTo(cx, cy, "Scrolling up…");
                    svc.swipe(cx, dm.heightPixels * 30 / 100, cx,
                            dm.heightPixels * 72 / 100, 300);
                    label = "Scrolled up";
                } else if (verdict.kind == CommandFilter.Kind.SCROLL_LEFT) {
                    flyTo(cx, cy, "Scrolling left…");
                    svc.swipe(dm.widthPixels * 25 / 100, cy,
                            dm.widthPixels * 78 / 100, cy, 300);
                    label = "Scrolled left";
                } else {
                    flyTo(cx, cy, "Scrolling right…");
                    svc.swipe(dm.widthPixels * 78 / 100, cy,
                            dm.widthPixels * 25 / 100, cy, 300);
                    label = "Scrolled right";
                }
                logLine = label + " (local, instant).";
                break;
            }
            case CURSOR_SPEED: {
                float v = Store.adjustCursorSpeed(this,
                        verdict.argument.equals("faster"));
                label = "Cursor speed " + Math.round(v * 100) + "%";
                logLine = label + " (local, instant).";
                break;
            }
            case TYPE_TEXT: {
                if (!needAccessibility(svc)) return;
                String err = svc.typeText(null, verdict.argument);
                if (err != null) {
                    LogBook.add(err);
                    label = "No text field selected";
                    logLine = err;
                    break;
                }
                label = "Typed";
                logLine = "Typed \"" + verdict.argument + "\" (local, instant).";
                break;
            }
            case REPEAT: {
                if (lastLocalKind == CommandFilter.Kind.SCROLL_DOWN
                        || lastLocalKind == CommandFilter.Kind.SCROLL_UP
                        || lastLocalKind == CommandFilter.Kind.SCROLL_LEFT
                        || lastLocalKind == CommandFilter.Kind.SCROLL_RIGHT) {
                    runLocal(new CommandFilter.Verdict(lastLocalKind, lastLocalArg), heard);
                } else {
                    LogBook.add("Nothing to repeat yet.");
                    liveTranscript = "";
                    startListening();
                }
                return;
            }
            case PLAY_MUSIC: {
                String what = verdict.argument;
                String how = playMusic(what);
                label = "Playing " + what + "…";
                logLine = "Playing \"" + what + "\" (" + how + ").";
                break;
            }
            case OPEN_SEARCH: {
                String[] parts = verdict.argument.split("\t", 2);
                String target = parts[0];
                String query = parts.length > 1 ? parts[1] : "";
                openSearch(target, query);
                label = "Searching " + query + "…";
                logLine = "Searching \"" + query + "\" on " + target
                        + " (local, instant).";
                break;
            }
            case FLASHLIGHT: {
                boolean on = verdict.argument.equals("on");
                String err = setFlashlight(on);
                label = err == null ? ("Flashlight " + verdict.argument)
                        : "Flashlight unavailable";
                logLine = err == null
                        ? "Flashlight " + verdict.argument + " (local, instant)."
                        : err;
                break;
            }
            case VOLUME: {
                changeVolume(verdict.argument);
                label = "Volume " + verdict.argument;
                logLine = "Volume " + verdict.argument + " (local, instant).";
                break;
            }
            case OPEN_APP: {
                String err;
                if (svc != null) {
                    err = svc.openApp(verdict.argument);
                } else {
                    err = openAppLocal(verdict.argument);
                }
                if (err != null) {
                    // No confident app match (likely a mishear): say so
                    // briefly, open nothing, burn no Gemini steps.
                    LogBook.add(err + ".");
                    liveTranscript = "";
                    setMode(Mode.WORKING, err);
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!userPaused && mode == Mode.WORKING) {
                                startListening();
                            }
                        }
                    }, 1600);
                    return;
                }
                label = "Opening " + verdict.argument + "…";
                logLine = "Opening " + verdict.argument + " (local, instant).";
                break;
            }
            default:
                return;
        }
        if (verdict.kind != CommandFilter.Kind.REPEAT) {
            lastLocalKind = verdict.kind;
            lastLocalArg = verdict.argument;
        }
        LogBook.add(logLine);
        setMode(Mode.WORKING, label);
        verifyLocalAction(verdict, beforeSig, label);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!userPaused && mode == Mode.WORKING) startListening();
            }
        }, 500);
    }

    /**
     * Keep scrolling at a natural pace until Master says stop, gives
     * a new command, taps the cursor, or the safety limit hits.
     * Listening stays live the whole time (mic never closes).
     */
    private void startContinuous(String dir, String heard) {
        AgentService svc = AgentService.instance;
        if (svc == null) {
            LogBook.add("Accessibility is OFF — cannot scroll.");
            setMode(Mode.WORKING, "Accessibility is off");
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!userPaused) startListening();
                }
            }, 1500);
            return;
        }
        if (dir == null || dir.isEmpty()) {
            dir = lastLocalKind == CommandFilter.Kind.SCROLL_UP ? "up"
                    : lastLocalKind == CommandFilter.Kind.SCROLL_LEFT ? "left"
                    : lastLocalKind == CommandFilter.Kind.SCROLL_RIGHT ? "right"
                    : "down";
        }
        continuousDir = dir;
        continuousActive = true;
        executingNow = "scroll " + dir + " until you say stop";
        updateExecIndicator();
        continuousStartedAt = System.currentTimeMillis();
        final int gen = ++continuousGen;
        lastLocalKind = dir.equals("up") ? CommandFilter.Kind.SCROLL_UP
                : dir.equals("left") ? CommandFilter.Kind.SCROLL_LEFT
                : dir.equals("right") ? CommandFilter.Kind.SCROLL_RIGHT
                : CommandFilter.Kind.SCROLL_DOWN;
        LogBook.add("Heard: \"" + heard + "\" — scrolling " + dir
                + " continuously until you say stop.");
        liveTranscript = "";
        startListening(); // mic stays live for "stop"
        setLabel("Scrolling " + dir + "… say stop", true);
        continuousStep(gen);
    }

    private void continuousStep(final int gen) {
        if (!continuousActive || gen != continuousGen || userPaused) return;
        if (System.currentTimeMillis() - continuousStartedAt
                > 10 * 60 * 1000L) {
            stopContinuous("Continuous scrolling safety limit (10 min).");
            startListening();
            return;
        }
        AgentService svc = AgentService.instance;
        if (svc == null) {
            stopContinuous("Accessibility turned off — scrolling stopped.");
            return;
        }
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int cx = dm.widthPixels / 2;
        int cy = dm.heightPixels / 2;
        if (continuousDir.equals("up")) {
            svc.swipe(cx, dm.heightPixels * 32 / 100, cx,
                    dm.heightPixels * 68 / 100, 420);
        } else if (continuousDir.equals("left")) {
            svc.swipe(dm.widthPixels * 25 / 100, cy,
                    dm.widthPixels * 78 / 100, cy, 420);
        } else if (continuousDir.equals("right")) {
            svc.swipe(dm.widthPixels * 78 / 100, cy,
                    dm.widthPixels * 25 / 100, cy, 420);
        } else {
            svc.swipe(cx, dm.heightPixels * 68 / 100, cx,
                    dm.heightPixels * 32 / 100, 420);
        }
        if (liveTranscript.isEmpty()) {
            setLabel("Scrolling " + continuousDir + "… say stop", true);
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() { continuousStep(gen); }
        }, Store.assistive(this) ? 2400 : 1500);
    }

    private void stopContinuous(String why) {
        if (!continuousActive) return;
        continuousActive = false;
        continuousGen++;
        if (executingNow != null
                && executingNow.startsWith("scroll ")) {
            executingNow = null;
        }
        updateExecIndicator();
        LogBook.add(why);
    }

    private boolean needAccessibility(AgentService svc) {
        if (svc != null) return true;
        LogBook.add("Accessibility is OFF. Turn on Androfall in Accessibility settings first.");
        setMode(Mode.WORKING, "Accessibility is off — listening again");
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!userPaused && mode == Mode.WORKING) startListening();
            }
        }, 1800);
        return false;
    }

    /**
     * Play music in one step with whatever exists on the phone: the
     * Android media-play-from-search intent (any music app), else a
     * YouTube search, else a web search. Never dead-ends on one missing
     * app the way "App not found: YouTube Music" did.
     */
    /** Instant search deep link: YouTube results, Google, or web. */
    private void openSearch(String target, String query) {
        String q = android.net.Uri.encode(query);
        String url;
        if (target.equals("youtube")) {
            url = "https://www.youtube.com/results?search_query=" + q;
        } else {
            url = "https://www.google.com/search?q=" + q;
        }
        Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            LogBook.add("Could not open search: " + e.getMessage());
        }
    }

    private String setFlashlight(boolean on) {
        try {
            android.hardware.camera2.CameraManager cm =
                    (android.hardware.camera2.CameraManager)
                            getSystemService(CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id).get(
                        android.hardware.camera2.CameraCharacteristics
                                .FLASH_INFO_AVAILABLE);
                if (flash != null && flash) {
                    cm.setTorchMode(id, on);
                    return null;
                }
            }
            return "No flashlight on this phone.";
        } catch (Exception e) {
            return "Flashlight failed: " + e.getMessage();
        }
    }

    private void changeVolume(String what) {
        android.media.AudioManager am = (android.media.AudioManager)
                getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int stream = android.media.AudioManager.STREAM_MUSIC;
        if (what.equals("up")) {
            am.adjustStreamVolume(stream,
                    android.media.AudioManager.ADJUST_RAISE,
                    android.media.AudioManager.FLAG_SHOW_UI);
        } else if (what.equals("down")) {
            am.adjustStreamVolume(stream,
                    android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI);
        } else if (what.equals("mute")) {
            am.adjustStreamVolume(stream,
                    android.media.AudioManager.ADJUST_MUTE, 0);
        } else {
            am.adjustStreamVolume(stream,
                    android.media.AudioManager.ADJUST_UNMUTE, 0);
        }
    }

    private String playMusic(String what) {
        Intent play = new Intent(
                android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
        play.putExtra(android.app.SearchManager.QUERY, what);
        play.putExtra("query", what);
        play.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(play);
            return "music app";
        } catch (Exception ignored) {
        }
        String q = android.net.Uri.encode(what);
        Intent yt = new Intent(Intent.ACTION_VIEW,
                android.net.Uri.parse("https://www.youtube.com/results?search_query=" + q));
        yt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(yt);
            return "YouTube search";
        } catch (Exception ignored) {
        }
        Intent web = new Intent(Intent.ACTION_VIEW,
                android.net.Uri.parse("https://www.google.com/search?q=" + q + "+song"));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(web);
            return "web search";
        } catch (Exception e) {
            return "no app could play it: " + e.getMessage();
        }
    }

    private String openAppLocal(String name) {
        AppMatcher.App match = AppMatcher.match(name, InstalledApps.list(this));
        if (match == null) return "No app called " + name;
        return InstalledApps.launch(this, match);
    }

    private void updateExecIndicator() {
        ui.post(new Runnable() {
            @Override public void run() {
                if (execIndicator == null) return;
                StringBuilder sb = new StringBuilder();
                if (userPaused || mode == Mode.PAUSED) {
                    if (commandQueue.isEmpty()) {
                        execIndicator.setVisibility(View.GONE);
                        return;
                    }
                    sb.append("● Paused\n");
                } else if (executingNow != null) {
                    sb.append("▶ Executing: ").append(executingNow).append("\n");
                    // Clear live screen-watching indicator: he can
                    // always tell when the screen is being read.
                    sb.append("◉ Watching screen live");
                    AgentService svc = AgentService.instance;
                    if (svc != null) {
                        String pkg = svc.currentPackage();
                        if (pkg != null && !pkg.isEmpty()) {
                            sb.append(" — seeing ").append(pkg);
                        }
                    }
                    sb.append("\n");
                    if (plannedStep != null) {
                        sb.append("▸ Now: ").append(plannedStep).append("\n");
                    }
                }
                int n = 1;
                for (String q : commandQueue) {
                    sb.append("◷ Queued ").append(n++).append(": ")
                            .append(q).append("\n");
                }
                for (String d : recentDone) {
                    sb.append("✓ Done: ").append(d).append("\n");
                }
                for (String sk : recentSkipped) {
                    sb.append("⊘ Skipped: ").append(sk).append("\n");
                }
                if (sb.length() == 0) {
                    execIndicator.setVisibility(View.GONE);
                    return;
                }
                // Full text, wraps — never truncated with dots.
                execIndicator.setText(sb.toString().trim());
                execIndicator.setVisibility(View.VISIBLE);
            }
        });
    }
    private void enqueueCommand(String task) {
        if (commandQueue.size() >= 10) {
            LogBook.add("Queue full — dropped: \"" + task + "\"");
            return;
        }
        commandQueue.add(task);
        LogBook.add("Queued (" + commandQueue.size() + "): \""
                + task + "\" — will run in order.");
        setLabel("Queued: " + task, true);
        if (Store.speakStatus(this)) speak("Queued: " + task, false);
        updateExecIndicator();
        startListening(); // keep hearing more commands / stop
    }

    /** Run the next queued command, or go back to plain listening. */
    private void runNextQueued() {
        if (userPaused) {
            // Keep the queue intact for resume; indicator says Paused.
            updateExecIndicator();
            return;
        }
        String next = commandQueue.poll();
        updateExecIndicator();
        if (next == null) {
            startListening();
            return;
        }
        LogBook.add("Executing queued: \"" + next + "\"");
        onHeard(next, true);
    }

    private void runCommand(String task, String shown) {
        runCommand(task, shown, false);
    }

    /** "after this / then do X / এরপর" = queue serially. Anything
     *  else said mid-task REPLACES the running task (Master rule). */
    private static boolean wantsQueue(String task) {
        String t = CommandFilter.normalize(task);
        return t.startsWith("then ") || t.startsWith("after ")
                || t.contains(" after finishing") || t.contains(" after this")
                || t.contains(" then do") || t.contains(" then open")
                || t.contains(" then scroll") || t.contains(" then go")
                || t.contains("\u098f\u09b0\u09aa\u09b0")
                || t.contains("\u09a4\u09be\u09b0\u09aa\u09b0")
                || t.contains("\u09b6\u09c7\u09b7 \u09b9\u09b2\u09c7")
                || t.contains("\u09aa\u09b0\u09c7 \u0995\u09b0\u09cb")
                || t.contains("uske baad") || t.contains("phir ");
    }

    private void runCommand(String task, String shown, boolean riskyConfirmed) {
        if (AgentEngine.isRunning() && !riskyConfirmed) {
            if (wantsQueue(task)) {
                enqueueCommand(task);
                return;
            }
            // New command replaces/cancels the previous one.
            LogBook.add("New command replaces running task: \""
                    + task + "\"");
            AgentEngine.stop("Previous task cancelled by new command.");
            commandQueue.clear();
            executingNow = null;
            plannedStep = null;
        }
        Store.ApiEntry entry = Store.activeEntry(this);
        String key = entry != null ? Store.entryKey(this, entry.id) : "";
        boolean anyWorking = !Health.rankedWorkingEntries(this).isEmpty();
        if (!anyWorking && (entry == null || key.isEmpty()
                || KeyGate.isInvalid(this, entry.provider, key)
                || entry.model == null || entry.model.isEmpty())) {
            // Screen tasks need a saved API + chosen model; local
            // commands already ran. Show once, keep listening.
            if (entry == null || key.isEmpty()) {
                LogBook.addOnce("no-key",
                        "No API key saved yet, so screen tasks cannot run. "
                                + "On-device commands still work.");
                setMode(Mode.WORKING, "Add an API key in Androfall");
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!userPaused && mode == Mode.WORKING) {
                            liveTranscript = "";
                            startListening();
                        }
                    }
                }, 1800);
            } else if (entry.model == null || entry.model.isEmpty()) {
                setMode(Mode.WORKING, "Pick a model in Androfall Model page");
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!userPaused && mode == Mode.WORKING) {
                            liveTranscript = "";
                            startListening();
                        }
                    }
                }, 1800);
            } else {
                announceKeyInvalidOnce();
            }
            return;
        }
        lastTask = task;
        Store.ApiEntry ae = Store.activeEntry(this);
        executingNow = shown;
        updateExecIndicator();
        setMode(Mode.WORKING, "“" + shown + "”");
        final int gen = commandGen;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen == commandGen && mode == Mode.WORKING
                        && AgentEngine.isRunning() && !userPaused) {
                    setLabel("Still working… tap cursor to stop", true);
                }
            }
        }, 12000);
        AgentEngine.start(this, brain(), key, entry.model, task, riskyConfirmed);
        startListening(); // mic stays live: queue more, or say stop
    }



    /**
     * App drawer with verification. Cause of the 0.0.15 failure: one
     * short 280ms swipe from 92% height, fired 450ms after Home
     * while the launcher was still animating, and success was
     * claimed without checking. Now: Home, settle, snapshot, long
     * swipe from the very bottom edge, verify the screen changed,
     * retry stronger, report honestly if it still did not open.
     */
    private void openAppDrawer(final AgentService svc) {
        new Thread(new Runnable() {
            @Override public void run() {
                svc.global(android.accessibilityservice.AccessibilityService
                        .GLOBAL_ACTION_HOME);
                sleepQuiet(800); // launcher settle, not mid-animation
                android.util.DisplayMetrics dm =
                        getResources().getDisplayMetrics();
                final int cx = dm.widthPixels / 2;
                String before = drawerSig(svc);
                flyTo(cx, dm.heightPixels * 97 / 100, "App drawer…");
                sleepQuiet(350);
                svc.swipe(cx, dm.heightPixels * 97 / 100, cx,
                        dm.heightPixels * 25 / 100, 450);
                sleepQuiet(800);
                if (!drawerSig(svc).equals(before)) {
                    LogBook.add("App drawer opened (verified on screen).");
                    ui.post(new Runnable() { @Override public void run() {
                        setLabel("App drawer", true);
                    }});
                    return;
                }
                // Retry: stronger, longer, from above the dock.
                LogBook.add("Drawer swipe did not open it — retrying stronger.");
                svc.swipe(cx, dm.heightPixels * 85 / 100, cx,
                        dm.heightPixels * 15 / 100, 650);
                sleepQuiet(900);
                if (!drawerSig(svc).equals(before)) {
                    LogBook.add("App drawer opened on retry (verified).");
                    ui.post(new Runnable() { @Override public void run() {
                        setLabel("App drawer", true);
                    }});
                    return;
                }
                // Alternative routes when the launcher refuses swipes:
                // its Apps/drawer button, then the all-apps intent.
                LogBook.add("Drawer swipes refused — trying other routes.");
                if (tryDrawerButton(svc) || tryAllAppsIntent()) {
                    sleepQuiet(900);
                    if (!drawerSig(svc).equals(before)) {
                        LogBook.add("App drawer opened by alternative "
                                + "route (verified).");
                        ui.post(new Runnable() { @Override public void run() {
                            setLabel("App drawer", true);
                            startListening();
                        }});
                        return;
                    }
                }
                LogBook.add("App drawer did NOT open (launcher refused).");
                ui.post(new Runnable() { @Override public void run() {
                    setLabel("Could not open the drawer — swipe up once", true);
                    startListening();
                }});
            }
        }, "androfall-drawer").start();
    }

    private boolean tryDrawerButton(AgentService svc) {
        try {
            AgentService.Snapshot snap = svc.snapshot();
            for (AgentService.Element e : snap.elements) {
                String t = (e.text + " " + e.desc).toLowerCase();
                if (e.clickable && (t.contains("app drawer")
                        || t.equals("apps") || t.contains("all apps"))) {
                    return svc.tapElement(e);
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    private boolean tryAllAppsIntent() {
        String[] actions = {"android.intent.action.ALL_APPS",
                "android.intent.action.APP_LIST"};
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getPackageManager().resolveActivity(i, 0) != null) {
                    startActivity(i);
                    return true;
                }
            } catch (Exception ignored) { }
        }
        return false;
    }

    private String drawerSig(AgentService svc) {
        try {
            AgentService.Snapshot snap = svc.snapshot();
            StringBuilder sb = new StringBuilder(snap.packageName);
            sb.append(':').append(snap.elements.size());
            for (AgentService.Element e : snap.elements) {
                if (e.text != null && !e.text.isEmpty()) {
                    sb.append('|').append(e.text.hashCode());
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }


    /**
     * Never assume success: after a local action, watch the real
     * screen. If nothing changed, retry once (open app / home) or
     * say honestly it did not happen. Agent actions already verify
     * every step in AgentEngine; drawer verifies in openAppDrawer.
     */
    private void verifyLocalAction(final CommandFilter.Verdict verdict,
                                   final String beforeSig,
                                   final String label) {
        switch (verdict.kind) {
            case HOME: case BACK: case RECENTS:
            case SCROLL_DOWN: case SCROLL_UP:
            case SCROLL_LEFT: case SCROLL_RIGHT:
            case OPEN_APP:
                break;
            default:
                return;
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                AgentService svc = AgentService.instance;
                if (svc == null || userPaused) return;
                if (!drawerSig(svc).equals(beforeSig)) {
                    LogBook.add("Verified on screen: " + label + ".");
                    return;
                }
                // Nothing changed — retry once where a retry makes sense.
                if (verdict.kind == CommandFilter.Kind.OPEN_APP) {
                    LogBook.add("Screen did not change — retrying open "
                            + verdict.argument + ".");
                    String err = svc.openApp(verdict.argument);
                    if (err != null) openAppLocal(verdict.argument);
                    ui.postDelayed(new Runnable() {
                        @Override public void run() {
                            AgentService s2 = AgentService.instance;
                            if (s2 != null
                                    && drawerSig(s2).equals(beforeSig)) {
                                LogBook.add("Still not opened — saying so.");
                                setLabel("Could not open "
                                        + verdict.argument, true);
                            } else {
                                LogBook.add("Opened on retry (verified).");
                            }
                        }
                    }, 1200);
                } else if (verdict.kind == CommandFilter.Kind.HOME) {
                    svc.global(android.accessibilityservice
                            .AccessibilityService.GLOBAL_ACTION_HOME);
                    LogBook.add("Home did not land — pressed again.");
                } else {
                    LogBook.add("Screen did not change after " + label
                            + " (may already be at the end).");
                }
            }
        }, 1000);
    }

    // ---------------------------------------------------- live translate
    /**
     * "Live translate this page": screenshot + accessibility text ->
     * brain translates to his chosen language (Bangla on Auto) ->
     * cursor travels block by block down the page, translated text
     * beside it, spoken aloud in his language. Scroll/page change
     * re-translates the new screen; runs until stop/pause/tap.
     * Original page untouched. Honest limits: image/video text is
     * read by vision when the model supports it; fast-changing
     * pages lag one translation round-trip.
     */
    private void startLiveTranslate() {
        Store.ApiEntry entry = Store.activeEntry(this);
        if (entry == null || Store.entryKey(this, entry.id).isEmpty()) {
            setLabel("Add an API key first — live translate needs the brain", true);
            startListening();
            return;
        }
        liveTranslateActive = true;
        liveTranslatePaused = false;
        final int gen = ++liveTranslateGen;
        executingNow = "Live translate · reading aloud — say stop";
        updateExecIndicator();
        LogBook.add("Live translate started (say stop / pause / continue / faster / slower).");
        new Thread(new Runnable() {
            @Override public void run() { liveTranslateLoop(gen); }
        }, "androfall-live-translate").start();
        startListening();
    }

    private void liveTranslateLoop(int gen) {
        String lastSig = "";
        while (liveTranslateActive && gen == liveTranslateGen && !userPaused) {
            if (liveTranslatePaused) { sleepQuiet(400); continue; }
            AgentService svc = AgentService.instance;
            if (svc == null) {
                ui.post(new Runnable() { @Override public void run() {
                    setLabel("Accessibility is off — cannot read the page", true);
                }});
                break;
            }
            AgentService.Snapshot snap = svc.snapshot();
            if (snap.hasPasswordField || snap.looksLikePayment
                    || Store.isExcluded(this, snap.packageName)) {
                ui.post(new Runnable() { @Override public void run() {
                    setLabel("Private screen — not translating", true);
                }});
                sleepQuiet(2000);
                continue;
            }
            StringBuilder sig = new StringBuilder(snap.packageName);
            java.util.List<AgentService.Element> blocks =
                    new java.util.ArrayList<AgentService.Element>();
            for (AgentService.Element e : snap.elements) {
                String tx = e.text != null && !e.text.trim().isEmpty()
                        ? e.text.trim() : (e.desc == null ? "" : e.desc.trim());
                if (tx.length() < 2) continue;
                sig.append('|').append(e.id).append(':').append(tx.hashCode());
                blocks.add(e);
            }
            if (sig.toString().equals(lastSig)) { sleepQuiet(1500); continue; }
            lastSig = sig.toString();
            java.util.Collections.sort(blocks,
                    new java.util.Comparator<AgentService.Element>() {
                @Override public int compare(AgentService.Element a,
                                             AgentService.Element b) {
                    if (a.bounds.top != b.bounds.top) return a.bounds.top - b.bounds.top;
                    return a.bounds.left - b.bounds.left;
                }
            });
            if (blocks.size() > 40) blocks = blocks.subList(0, 40);
            String lang = Store.language(this);
            String target = (lang.equals("auto") || lang.equals("bn"))
                    ? "Bangla" : Store.languageDisplay(this);
            StringBuilder page = new StringBuilder();
            for (AgentService.Element e : blocks) {
                String tx = e.text != null && !e.text.trim().isEmpty()
                        ? e.text.trim() : e.desc.trim();
                page.append("[").append(e.id).append("] ").append(tx).append("\n");
            }
            String prompt = ProviderSupport.SYS_MARK
                    + "You translate a phone screen for its owner and he "
                    + "listens while you read. Translate every block to "
                    + target + ", natural and clear, keeping names/numbers. "
                    + "Also read meaningful text visible only in the "
                    + "screenshot (images/banners) as extra lines with "
                    + "id -1 and x,y (0-1000). Skip navigation chrome "
                    + "already in " + target + ". Reply strict JSON only: "
                    + "{\"lines\":[{\"id\":3,\"t\":\"translated\"},"
                    + "{\"id\":-1,\"x\":500,\"y\":300,\"t\":\"translated\"}]}"
                    + ProviderSupport.USER_MARK
                    + "PAGE BLOCKS:\n" + page;
            Store.ApiEntry entry = Store.activeEntry(this);
            if (entry == null) break;
            String shot = svc.screenshotBase64(snap);
            BrainProvider.Result r = brain().ask(
                    Store.entryKey(this, entry.id), entry.model, prompt, shot);
            if (!liveTranslateActive || gen != liveTranslateGen) return;
            if (r.error != null || r.text == null) {
                LogBook.add("Live translate brain error: "
                        + (r.shortError != null ? r.shortError : r.error));
                sleepQuiet(2500);
                lastSig = ""; // retry same page
                continue;
            }
            java.util.Map<Integer, AgentService.Element> byId =
                    new java.util.HashMap<Integer, AgentService.Element>();
            for (AgentService.Element e : blocks) byId.put(e.id, e);
            java.util.List<String[]> lines = new java.util.ArrayList<String[]>();
            try {
                String t = r.text.trim();
                org.json.JSONObject o = new org.json.JSONObject(
                        t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1));
                org.json.JSONArray arr = o.optJSONArray("lines");
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject ln = arr.optJSONObject(i);
                    if (ln == null) continue;
                    String tx = ln.optString("t", "").trim();
                    if (tx.isEmpty()) continue;
                    lines.add(new String[]{String.valueOf(ln.optInt("id", -1)),
                            String.valueOf(ln.optInt("x", 500)),
                            String.valueOf(ln.optInt("y", 500)), tx});
                }
            } catch (Exception ignored) { }
            if (lines.isEmpty()) { // panel fallback: read plain lines
                for (String ln : r.text.split("\n")) {
                    if (!ln.trim().isEmpty()) {
                        lines.add(new String[]{"-1", "500", "500", ln.trim()});
                    }
                }
            }
            for (String[] ln : lines) {
                if (!liveTranslateActive || gen != liveTranslateGen) return;
                while (liveTranslatePaused && liveTranslateActive
                        && gen == liveTranslateGen) sleepQuiet(300);
                int id = -1, x, y;
                try { id = Integer.parseInt(ln[0]); } catch (Exception ignored) { }
                AgentService.Element e = byId.get(id);
                if (e != null) {
                    x = e.bounds.centerX(); y = e.bounds.centerY();
                } else {
                    x = Integer.parseInt(ln[1]) * snap.screenW / 1000;
                    y = Integer.parseInt(ln[2]) * snap.screenH / 1000;
                }
                flyTo(x, y, ln[3]);
                speakTranslate(ln[3]);
                // Mic back on between blocks so stop/pause lands.
                ui.post(new Runnable() { @Override public void run() {
                    if (liveTranslateActive && !userPaused) startListening();
                }});
                sleepQuiet(250);
            }
            // Page read: wait for scroll/change, then read the new page.
            ui.post(new Runnable() { @Override public void run() {
                if (liveTranslateActive) {
                    setLabel("Scroll — I will translate the next part", true);
                }
            }});
        }
        if (gen == liveTranslateGen) {
            liveTranslateActive = false;
            ui.post(new Runnable() { @Override public void run() {
                executingNow = null;
                updateExecIndicator();
            }});
        }
    }

    private void speakTranslate(String text) {
        if (ttsReady && tts != null) {
            String lang = Store.language(this);
            Locale loc = (lang.equals("auto") || lang.equals("bn"))
                    ? new Locale("bn") : new Locale(lang);
            int lr = tts.setLanguage(loc);
            if (lr == TextToSpeech.LANG_MISSING_DATA
                    || lr == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
            tts.setSpeechRate(1.05f * liveTranslateSpeed);
            capture.stop(); // never listen to our own voice
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "translate");
            long wait = (long) ((900 + text.length() * 95L)
                    / liveTranslateSpeed);
            long end = System.currentTimeMillis() + wait;
            while (System.currentTimeMillis() < end
                    && liveTranslateActive && !liveTranslatePaused) {
                sleepQuiet(120);
            }
            tts.setSpeechRate(1.05f);
        } else {
            sleepQuiet(1200);
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // -------------------------------------------------------------------- TTS

    private void initTts() {
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady && tts != null) {
                    tts.setLanguage(Locale.getDefault());
                    tts.setSpeechRate(1.05f);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) {
                        }

                        @Override
                        public void onDone(String id) {
                            afterSpeech();
                        }

                        @Override
                        public void onError(String id) {
                            afterSpeech();
                        }
                    });
                }
            }
        });
    }

    private void speak(String text, boolean thenListen) {
        capture.stop(); // never listen to our own voice
        listenAfterSpeech = thenListen;
        final int gen = ++speechGen;
        if (ttsReady && tts != null) {
            // Speak in his chosen language (Bangla/Hindi/…) when the
            // phone's TTS voice supports it; honest fallback otherwise.
            String lang = Store.language(this);
            if (lang.equals("auto")) {
                // Reply in the script the brain answered in.
                for (int i = 0; i < text.length(); i++) {
                    char ch = text.charAt(i);
                    if (ch >= 0x0980 && ch <= 0x09FF) { lang = "bn"; break; }
                    if (ch >= 0x0900 && ch <= 0x097F) { lang = "hi"; break; }
                    if (ch >= 0x0600 && ch <= 0x06FF) { lang = "ur"; break; }
                }
            }
            if (!lang.equals("auto")) {
                int lr = tts.setLanguage(new Locale(lang));
                if (lr == TextToSpeech.LANG_MISSING_DATA
                        || lr == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.getDefault());
                }
            }
            int r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "freefall");
            if (r == TextToSpeech.SUCCESS) {
                // Safety net if the utterance callback never fires.
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == speechGen && mode == Mode.SPEAKING) afterSpeech();
                    }
                }, 2500 + text.length() * 90L);
                return;
            }
        }
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen == speechGen) afterSpeech();
            }
        }, 500);
    }

    private void afterSpeech() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (mode != Mode.SPEAKING) return; // already handled / paused
                speechGen++;
                listenAfterSpeech = false;
                if (pendingQuestion == null
                        && !commandQueue.isEmpty() && !userPaused) {
                    runNextQueued();
                } else {
                    startListening(); // back to always-listening
                }
            }
        });
    }

    // ------------------------------------------------------------- engine in

    @Override
    public void onState(AgentEngine.State state, String detail) {
        if (state == AgentEngine.State.ACTING && detail != null
                && !detail.isEmpty()) {
            if (plannedStep != null && !plannedStep.equals(detail)) {
                recentDone.add(plannedStep);
                while (recentDone.size() > 2) recentDone.remove(0);
            }
            plannedStep = detail;
            updateExecIndicator();
        }
        if (state == AgentEngine.State.THINKING || state == AgentEngine.State.ACTING) {
            setMode(Mode.WORKING, humanStatus(detail));
        } else if (state == AgentEngine.State.IDLE && mode == Mode.WORKING
                && !userPaused) {
            // Engine ended without a spoken finish: never leave the cursor
            // stuck on a working label.
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (mode == Mode.WORKING && !userPaused
                            && !AgentEngine.isRunning()) {
                        startListening();
                    }
                }
            }, 400);
        }
    }

    /** Simple human status on screen; technical detail stays in log. */
    private static String humanStatus(String detail) {
        if (detail == null || detail.isEmpty()) return "Working\u2026";
        String d = detail.toLowerCase();
        if (d.contains("asking") || d.contains("thinking")
                || d.contains("gemini") || d.contains("brain")) {
            return "Thinking\u2026";
        }
        if (d.contains("looking at the screen")) return "Looking\u2026";
        if (d.contains("retry")) return "Trying again\u2026";
        if (d.contains("step ")) return "Working\u2026";
        return detail;
    }

    @Override
    public void onMoveCursor(int x, int y, String label) {
        flyTo(x, y, label);
    }

    @Override
    public void onGuide(final int x, final int y, final String label,
                        String shape) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (guideView != null) guideView.show(x, y, label);
                if (Store.speakStatus(OverlayService.this)
                        && label != null && !label.isEmpty()) {
                    speak(label, false);
                }
            }
        });
    }

    @Override
    public void onLog(String line) {
        // LogBook already has it (AgentEngine.log writes there).
    }

    @Override
    public void onFinished(String spoken, boolean question) {
        if (question && isSocialQuestion(spoken)) {
            // Never interrogate the user about coughs or small talk.
            LogBook.add("Dropped a needless question: " + spoken);
            startListening();
            return;
        }
        if (plannedStep != null) {
            if (spoken != null && (spoken.startsWith("Dry run")
                    || spoken.contains("Say yes to confirm"))) {
                recentSkipped.add(plannedStep);
                while (recentSkipped.size() > 2) recentSkipped.remove(0);
            } else if (!question) {
                recentDone.add(plannedStep);
                while (recentDone.size() > 2) recentDone.remove(0);
            }
            plannedStep = null;
        }
        executingNow = null; // done commands disappear from indicator
        if (userPaused) {
            updateExecIndicator();
            return;
        }
        if (question) {
            pendingQuestion = spoken;
        }
        updateExecIndicator();
        if (!question && !commandQueue.isEmpty()) {
            // Finished task releases instantly: queued command runs
            // now, never stuck behind the previous command.
            setMode(Mode.LISTENING, spoken);
            runNextQueued();
            return;
        }
        if (!Store.speakReplies(this)) {
            // Speak replies off (Freefall-style): show it, stay silent.
            // Live translate still speaks when commanded.
            setMode(Mode.LISTENING, spoken);
            startListening();
            return;
        }
        setMode(Mode.SPEAKING, spoken);
        speak(spoken, true); // then straight back to listening
    }

    private static boolean isSocialQuestion(String q) {
        if (q == null) return true;
        String t = q.toLowerCase();
        return t.contains("feeling") || t.contains("are you okay")
                || t.contains("are you ok") || t.contains("what would you like")
                || t.contains("what should i do") || t.contains("how can i help")
                || t.contains("anything else");
    }

    // ------------------------------------------------------------ notification

    private boolean foregroundOk = false;

    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "freefall", "Androfall", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while the Androfall cursor is on screen.");
            nm.createNotificationChannel(ch);
        }
        PendingIntent talk = PendingIntent.getService(this, 1,
                new Intent(this, OverlayService.class).setAction(ACTION_TALK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, OverlayService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 3,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "freefall")
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Androfall is listening")
                .setContentText("Speak a command. Tap the cursor to pause.")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Pause/Resume", talk).build())
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        Notification n = b.build();
        // Mic-type foreground is what stops Android muting the mic in
        // the background. Try each type, log exactly which worked.
        int[] types = Build.VERSION.SDK_INT >= 34
                ? new int[]{ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE}
                : Build.VERSION.SDK_INT >= 29
                ? new int[]{ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE}
                : new int[]{0};
        for (int type : types) {
            try {
                if (type == 0) startForeground(42, n);
                else startForeground(42, n, type);
                foregroundOk = true;
                LogBook.add("Foreground service on (type " + type
                        + ") - mic allowed in background.");
                return;
            } catch (Throwable t) {
                LogBook.add("Foreground type " + type + " refused: "
                        + t.getMessage());
            }
        }
        foregroundOk = false;
        LogBook.add("Foreground service FAILED - Android may mute the mic. "
                + "Open Androfall and press Start from the app.");
    }

    /** Stop from the QS tile / hardware kill switch. No-op if not running. */
    public static void stopFromTile(Context c) {
        if (!running) return;
        start(c, ACTION_STOP);
    }

    public static void start(Context c, String action) {
        Intent i = new Intent(c, OverlayService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }
}
