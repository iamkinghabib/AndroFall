package com.iamkinghabib.androfall;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Accessibility service: Androfall's eyes and hands. No Shizuku. */
public class AgentService extends AccessibilityService {

    public static volatile AgentService instance;
    /** Last accessibility event time, for event-driven settle waits. */
    public static volatile long lastEventAt = 0;
    private long lastVolumeDownAt = 0;

    public static class Element {
        public int id;
        public String text = "";
        public String desc = "";
        public String className = "";
        public Rect bounds = new Rect();
        public boolean clickable;
        public boolean editable;
        public boolean scrollable;
        public boolean password;
        public AccessibilityNodeInfo node;
    }

    public static class Snapshot {
        public List<Element> elements = new ArrayList<Element>();
        public String packageName = "";
        public int screenW;
        public int screenH;
        public boolean hasPasswordField;
        public boolean looksLikePayment;

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("Current app package: ").append(packageName).append("\n");
            sb.append("Screen size: ").append(screenW).append("x").append(screenH).append("\n");
            sb.append("Elements:\n");
            for (Element e : elements) {
                sb.append("[").append(e.id).append("]");
                if (!e.text.isEmpty()) sb.append(" text=\"").append(clip(e.text, 60)).append("\"");
                if (!e.desc.isEmpty()) sb.append(" desc=\"").append(clip(e.desc, 60)).append("\"");
                sb.append(" class=").append(shortClass(e.className));
                sb.append(" bounds=[").append(e.bounds.left).append(",").append(e.bounds.top)
                        .append(",").append(e.bounds.right).append(",").append(e.bounds.bottom).append("]");
                if (e.clickable) sb.append(" clickable");
                if (e.editable) sb.append(" editable");
                if (e.scrollable) sb.append(" scrollable");
                if (e.password) sb.append(" PASSWORD");
                sb.append("\n");
            }
            if (elements.isEmpty()) sb.append("(no readable elements - use the screenshot and tap_xy)\n");
            return sb.toString();
        }

        private static String clip(String s, int n) {
            s = s.replace("\n", " ").trim();
            return s.length() > n ? s.substring(0, n) + "..." : s;
        }

        private static String shortClass(String c) {
            int i = c.lastIndexOf('.');
            return i >= 0 ? c.substring(i + 1) : c;
        }
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        AgentEngine.log("Accessibility is ON. Androfall can see and tap the screen.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        lastEventAt = System.currentTimeMillis();
        // No touch-takeover pause: our own delayed click events
        // paused Androfall by itself mid-task. Only Master's
        // cursor tap or a stop word pauses it.
    }

    /**
     * Hardware kill switch: double-press Volume Down within 600 ms stops
     * everything at once, even mid-task. The key still adjusts volume.
     */
    @Override
    protected boolean onKeyEvent(android.view.KeyEvent event) {
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
                && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0) {
            long now = System.currentTimeMillis();
            if (now - lastVolumeDownAt < 600) {
                lastVolumeDownAt = 0;
                AgentEngine.stop("Stopped by double Volume Down.");
                OverlayService.stopFromTile(this);
            } else {
                lastVolumeDownAt = now;
            }
        }
        return false; // never swallow the key
    }

    @Override
    public void onInterrupt() {
    }

    /**
     * Pause for banking: turn our own Accessibility service OFF
     * (disableSelf) so banking apps that refuse to run while an
     * accessibility service is active can open. This only pauses
     * Androfall — it does not hide the app or evade any bank check.
     * Resume is the normal Setup step: switch Accessibility back on.
     */
    public static boolean pauseForBanking() {
        AgentService svc = instance;
        if (svc == null) return false;
        try {
            svc.disableSelf();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (instance == this) instance = null;
        AgentEngine.stop("Accessibility was turned off.");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ---------- Screen snapshot ----------

    public Snapshot snapshot() {
        Snapshot snap = new Snapshot();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        snap.screenW = dm.widthPixels;
        snap.screenH = dm.heightPixels;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return snap;
        if (root.getPackageName() != null) snap.packageName = root.getPackageName().toString();
        int[] visited = new int[]{0};
        collect(root, snap, visited);
        return snap;
    }

    private void collect(AccessibilityNodeInfo node, Snapshot snap, int[] visited) {
        if (node == null || visited[0] > 500 || snap.elements.size() >= 60) return;
        visited[0]++;
        try {
            String text = node.getText() != null ? node.getText().toString().trim() : "";
            String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim() : "";
            boolean editable = node.isEditable();
            boolean password = node.isPassword();
            if (password) snap.hasPasswordField = true;
            String low = (text + " " + desc).toLowerCase();
            if (low.contains("card number") || low.contains("cvv") || low.contains("cvc")
                    || low.contains("expiry date") || low.contains("pay now")
                    || low.contains("confirm payment")) {
                snap.looksLikePayment = true;
            }
            boolean relevant = !text.isEmpty() || !desc.isEmpty()
                    || node.isClickable() || editable || node.isScrollable();
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            if (relevant && b.width() > 0 && b.height() > 0 && node.isVisibleToUser()) {
                Element e = new Element();
                e.id = snap.elements.size();
                e.text = text;
                e.desc = desc;
                e.className = node.getClassName() != null ? node.getClassName().toString() : "";
                e.bounds = b;
                e.clickable = node.isClickable();
                e.editable = editable;
                e.scrollable = node.isScrollable();
                e.password = password;
                e.node = node;
                snap.elements.add(e);
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                collect(node.getChild(i), snap, visited);
            }
        } catch (Exception ignored) {
        }
    }

    /** Downscaled JPEG screenshot as base64, or null if not possible. API 30+. */
    public String screenshotBase64() {
        return screenshotBase64(null);
    }

    /**
     * Screenshot with set-of-mark badges: each element's id is painted at
     * its top-left corner, so the model can match the picture to the
     * element list exactly instead of guessing coordinates.
     */
    public String screenshotBase64(final Snapshot snap) {
        if (Build.VERSION.SDK_INT < 30) return null;
        final String[] result = new String[]{null};
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, Executors.newSingleThreadExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult r) {
                            try {
                                HardwareBuffer hb = r.getHardwareBuffer();
                                Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                                if (bmp != null) {
                                    Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
                                    if (copy != null) {
                                        int w = copy.getWidth();
                                        int h = copy.getHeight();
                                        int targetW = snap != null ? 540 : 420;
                                        Bitmap scaled = copy;
                                        if (w > targetW) {
                                            scaled = Bitmap.createScaledBitmap(copy, targetW,
                                                    Math.max(1, h * targetW / w), true);
                                        }
                                        if (snap != null && !snap.elements.isEmpty()) {
                                            scaled = paintMarks(scaled, snap,
                                                    (float) scaled.getWidth() / w,
                                                    (float) scaled.getHeight() / h);
                                        }
                                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                                        scaled.compress(Bitmap.CompressFormat.JPEG, 50, out);
                                        result[0] = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                                    }
                                }
                                hb.close();
                            } catch (Exception ignored) {
                            } finally {
                                latch.countDown();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            latch.countDown();
                        }
                    });
            latch.await(4, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        return result[0];
    }

    private Bitmap paintMarks(Bitmap bmp, Snapshot snap, float sx, float sy) {
        Bitmap out = bmp.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) return bmp;
        android.graphics.Canvas canvas = new android.graphics.Canvas(out);
        android.graphics.Paint box = new android.graphics.Paint();
        box.setColor(0xFF147DFF);
        box.setStyle(android.graphics.Paint.Style.FILL);
        android.graphics.Paint text = new android.graphics.Paint();
        text.setColor(0xFFFFFFFF);
        text.setTextSize(15f);
        text.setFakeBoldText(true);
        text.setAntiAlias(true);
        for (Element e : snap.elements) {
            if (!e.clickable && !e.editable && !e.scrollable) continue;
            float x = Math.max(0, e.bounds.left * sx);
            float y = Math.max(0, e.bounds.top * sy);
            String label = String.valueOf(e.id);
            float tw = text.measureText(label) + 8;
            canvas.drawRect(x, y, x + tw, y + 19, box);
            canvas.drawText(label, x + 4, y + 15, text);
        }
        return out;
    }

    /**
     * Average screen luminance 0..1 (sampled screenshot), or -1.
     * Overlay glass uses it for adaptive contrast: white text was
     * invisible on white screens. Blocking; call off the UI thread.
     */
    public String currentPackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return "";
            CharSequence pkg = root.getPackageName();
            root.recycle();
            return pkg == null ? "" : pkg.toString();
        } catch (Exception e) { return ""; }
    }

    public double screenLuminance() {
        if (Build.VERSION.SDK_INT < 30) return -1;
        final double[] result = new double[]{-1};
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY,
                    Executors.newSingleThreadExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult r) {
                            try {
                                HardwareBuffer hb = r.getHardwareBuffer();
                                Bitmap bmp = Bitmap.wrapHardwareBuffer(
                                        hb, r.getColorSpace());
                                if (bmp != null) {
                                    Bitmap copy = bmp.copy(
                                            Bitmap.Config.ARGB_8888, false);
                                    if (copy != null) {
                                        long sum = 0; int n = 0;
                                        int stepX = Math.max(1, copy.getWidth() / 24);
                                        int stepY = Math.max(1, copy.getHeight() / 40);
                                        for (int y = stepY; y < copy.getHeight(); y += stepY) {
                                            for (int x = stepX; x < copy.getWidth(); x += stepX) {
                                                int px = copy.getPixel(x, y);
                                                sum += (int) (0.299 * android.graphics.Color.red(px)
                                                        + 0.587 * android.graphics.Color.green(px)
                                                        + 0.114 * android.graphics.Color.blue(px));
                                                n++;
                                            }
                                        }
                                        if (n > 0) result[0] = sum / (255.0 * n);
                                        copy.recycle();
                                    }
                                }
                                hb.close();
                            } catch (Exception ignored) {
                            } finally { latch.countDown(); }
                        }
                        @Override
                        public void onFailure(int errorCode) {
                            latch.countDown();
                        }
                    });
            latch.await(2, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
        return result[0];
    }

    // ---------- Actions ----------

    public boolean tapXY(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 90))
                .build();
        return dispatchGesture(g, null, null);
    }

    public boolean swipe(int x1, int y1, int x2, int y2, int durationMs) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, durationMs))
                .build();
        return dispatchGesture(g, null, null);
    }

    public boolean tapElement(Element e) {
        if (e == null) return false;
        try {
            if (e.clickable && e.node != null
                    && e.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        return tapXY(e.bounds.centerX(), e.bounds.centerY());
    }

    public boolean longPressElement(Element e) {
        if (e == null) return false;
        Path p = new Path();
        p.moveTo(e.bounds.centerX(), e.bounds.centerY());
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 650))
                .build();
        return dispatchGesture(g, null, null);
    }

    /** Type into an editable element (or the focused field). Never into passwords. */
    public String typeText(Element target, String text) {
        AccessibilityNodeInfo node = null;
        if (target != null) {
            if (target.password) return "Refused: that is a password field.";
            if (!target.editable) return "That element is not a text field.";
            node = target.node;
            try {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            } catch (Exception ignored) {
            }
            sleepQuiet(450);
        } else {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (node == null) return "No text field is selected. Tap a text field first.";
            if (node.isPassword()) return "Refused: that is a password field.";
        }
        if (node == null) return "Could not find the text field.";
        if (node.isPassword()) return "Refused: that is a password field.";
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = false;
        try {
            ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Exception ignored) {
        }
        return ok ? null : "Typing failed on this field.";
    }

    public boolean global(int action) {
        return performGlobalAction(action);
    }

    /**
     * Open an app by visible name or package name. Fuzzy/phonetic match
     * against installed apps, confident matches only — a mishear like
     * "fiscal" opens nothing instead of some random app. Returns null on
     * success, error text otherwise.
     */
    public String openApp(String nameOrPackage) {
        if (nameOrPackage == null || nameOrPackage.trim().isEmpty()) return "No app name given.";
        String q = nameOrPackage.trim();
        PackageManager pm = getPackageManager();
        Intent direct = pm.getLaunchIntentForPackage(q);
        if (direct != null) {
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(direct);
            return null;
        }
        AppMatcher.App match = AppMatcher.match(q, InstalledApps.list(this));
        if (match == null) return "No app called " + q;
        return InstalledApps.launch(this, match);
    }

    static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
