package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Androfall's design system: one dark theme, hand-crafted in code (no dependencies). */
public final class Ui {

    // Palette — upstream Freefall design tokens verbatim (Theme.swift,
    // light values): teal/blue/violet accent, ink, surface, hairline. No own style.
    public static final int BG = Color.parseColor("#0A0F2E");        // surface
    public static final int BG_TOP = Color.parseColor("#11173F");    // surface
    public static final int CARD = Color.parseColor("#161E4D");      // surfaceSunken
    public static final int CARD_2 = Color.parseColor("#1B2560");    // surface
    public static final int STROKE = Color.parseColor("#2A3575");    // hairline
    public static final int TEXT = Color.parseColor("#EEF2FF");      // ink
    public static final int TEXT_2 = Color.parseColor("#B9C4F2");    // ink2
    public static final int TEXT_3 = Color.parseColor("#8492C9");    // ink3
    public static final int ACCENT = Color.parseColor("#5B6CFF");    // accent
    public static final int ACCENT_2 = Color.parseColor("#8B5CF6");  // accentDeep
    public static final int GREEN = Color.parseColor("#38BDF8");     // landed
    public static final int AMBER = Color.parseColor("#A78BFA");     // hold
    public static final int RED = Color.parseColor("#E879F9");       // cutaway
    public static final int ON_ACCENT = Color.WHITE;

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static Typeface font(boolean bold) {
        return Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL);
    }

    public static Typeface fontMedium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    public static TextView text(Context c, String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Rounded rectangle fill + hairline stroke. */
    public static GradientDrawable rounded(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    /** The signature sky-to-violet gradient. */
    public static GradientDrawable accentGradient(float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#38BDF8"), ACCENT, ACCENT_2});
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable accentOval() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#38BDF8"), ACCENT, ACCENT_2});
        g.setShape(GradientDrawable.OVAL);
        return g;
    }

    public static RippleDrawable ripple(android.graphics.drawable.Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static void margins(View v, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) v.getLayoutParams();
        if (p == null) p = lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        v.setLayoutParams(p);
    }


    /**
     * Androfall's mark (Master's chosen logo): purple-to-light-blue drop —
     * broken concentric arcs spiralling into a centre dot, ice-blue
     * inside to cyan outside, on deep navy. 28-unit box, centre (14,14)
     * is the cursor hotspot.
     */
    static void drawMark(Canvas canvas, Paint paint,
                         float ox, float oy, float k, boolean white) {
        float cx = ox + 14 * k, cy = oy + 14 * k;
        // radius, startAngle, sweep, colour (outer cyan -> inner ice)
        float[][] arcs = {
                {12.6f, -80, 300}, {10.8f, -60, 285}, {9.0f, 140, 270},
                {7.4f, 160, 255}, {5.9f, -30, 240}, {4.5f, 150, 225},
                {3.2f, -60, 210},
        };
        int[] colors = white
                ? new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF,
                        0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF}
                : new int[]{0xFF38BDF8, 0xFF5B6CFF, 0xFF7C6CFF, 0xFF8B5CF6,
                        0xFFA78BFA, 0xFFC4B5FD, 0xFFE0E7FF};
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setShader(null);
        for (int i = 0; i < arcs.length; i++) {
            float r = arcs[i][0] * k;
            paint.setColor(colors[i]);
            paint.setStrokeWidth(Math.max(1.2f, 1.35f * k));
            canvas.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r),
                    arcs[i][1], arcs[i][2], false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(white ? Color.WHITE : 0xFF7C6CFF);
        canvas.drawCircle(cx, cy, Math.max(1.2f, 1.15f * k), paint);
    }

    /**
     * The Androfall mark: a parachute accent with lines converging to a falling
     * figure, drawn as clean geometry. Used for the header logo.
     */

    private static Bitmap logoBitmap;
    private static boolean logoTried;

    /** Master's confirmed drop logo image, decoded once. */
    static Bitmap logo(Context c) {
        if (!logoTried) {
            logoTried = true;
            try {
                logoBitmap = BitmapFactory.decodeResource(
                        c.getResources(), R.drawable.logo);
            } catch (Throwable ignored) {
                logoBitmap = null;
            }
        }
        return logoBitmap;
    }

    private static Bitmap pointerBitmap;
    private static boolean pointerTried;

    /** Master's confirmed drop, cut out with transparency: the pointer. */
    static Bitmap pointer(Context c) {
        if (!pointerTried) {
            pointerTried = true;
            try {
                pointerBitmap = BitmapFactory.decodeResource(
                        c.getResources(), R.drawable.pointer);
            } catch (Throwable ignored) {
                pointerBitmap = null;
            }
        }
        return pointerBitmap;
    }

    private static Bitmap logoRounded;
    private static boolean logoRoundedTried;

    /** Logo bitmap with rounded corners baked in once (no clipPath
     *  in the draw pass — 0.0.12 launch-crash hardening). */
    static Bitmap roundedLogo(Context c) {
        if (!logoRoundedTried) {
            logoRoundedTried = true;
            try {
                Bitmap b = logo(c);
                if (b != null) {
                    int size = Math.min(b.getWidth(), b.getHeight());
                    Bitmap out = Bitmap.createBitmap(size, size,
                            Bitmap.Config.ARGB_8888);
                    Canvas cv = new Canvas(out);
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    RectF rect = new RectF(0, 0, size, size);
                    cv.drawRoundRect(rect, size * 0.24f, size * 0.24f, p);
                    p.setXfermode(new android.graphics.PorterDuffXfermode(
                            android.graphics.PorterDuff.Mode.SRC_IN));
                    cv.drawBitmap(b, null, rect, p);
                    logoRounded = out;
                }
            } catch (Throwable ignored) {
                logoRounded = null;
            }
        }
        return logoRounded;
    }

    /** Draw the exact logo image (rounded corners baked in). */
    static boolean drawLogo(Canvas canvas, Paint paint, Context c,
                            float left, float top, float size, float radius) {
        Bitmap b = roundedLogo(c);
        if (b == null) return false;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setAlpha(255);
        canvas.drawBitmap(b, null,
                new RectF(left, top, left + size, top + size), paint);
        return true;
    }

    public static class LogoView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean onGradient;

        public LogoView(Context c, boolean onGradient) {
            super(c);
            this.onGradient = onGradient;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            try {
            float w = getWidth(), h = getHeight();
            float size = Math.min(w, h);
            if (!drawLogo(canvas, paint, getContext(),
                    (w - size) / 2, (h - size) / 2, size, size * 0.24f)) {
                float k = size / 28f;
                drawMark(canvas, paint, (w - 28 * k) / 2,
                        (h - 28 * k) / 2, k, onGradient);
            }
                    } catch (Throwable ignored) { }
        }
    }

    /** Checklist circle with an animated tick: pop + draw-on stroke. */
    public static class CheckView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean done;
        private float progress; // 0 = empty ring, 1 = ticked
        private ValueAnimator animator;

        public CheckView(Context c) {
            super(c);
        }

        public void setDone(boolean done) {
            if (this.done == done) {
                progress = done ? 1f : 0f;
                invalidate();
                return;
            }
            this.done = done;
            if (animator != null) animator.cancel();
            animator = ValueAnimator.ofFloat(progress, done ? 1f : 0f);
            animator.setDuration(380);
            animator.setInterpolator(new OvershootInterpolator(1.6f));
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    progress = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            animator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            try {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            float p = Math.max(0f, Math.min(1f, progress));
            // Empty ring underneath.
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(STROKE);
            paint.setStrokeWidth(Math.max(1.5f, r * 0.12f));
            canvas.drawCircle(cx, cy, r - paint.getStrokeWidth(), paint);
            if (p <= 0f) return;
            // Green disc pops in, tick draws itself on.
            float pop = 0.6f + 0.4f * p;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(GREEN);
            paint.setAlpha((int) (255 * p));
            canvas.drawCircle(cx, cy, r * pop, paint);
            paint.setAlpha(255);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(r * 0.22f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            float[][] pts = {{-0.45f, 0.02f}, {-0.12f, 0.38f}, {0.48f, -0.36f}};
            float seg1 = Math.min(1f, p * 2f);
            float seg2 = Math.max(0f, p * 2f - 1f);
            Path path = new Path();
            path.moveTo(cx + pts[0][0] * r, cy + pts[0][1] * r);
            path.lineTo(cx + (pts[0][0] + (pts[1][0] - pts[0][0]) * seg1) * r,
                    cy + (pts[0][1] + (pts[1][1] - pts[0][1]) * seg1) * r);
            if (seg2 > 0f) {
                path.lineTo(cx + (pts[1][0] + (pts[2][0] - pts[1][0]) * seg2) * r,
                        cy + (pts[1][1] + (pts[2][1] - pts[1][1]) * seg2) * r);
            }
            canvas.drawPath(path, paint);
                    } catch (Throwable ignored) { }
        }
    }

    /**
     * 3. Magnetic button + press feedback: the button leans toward
     * the finger (translation follows touch offset from centre),
     * squashes a touch, haptic tick; springs back on release.
     */
    /** Respect system reduced-motion (animator duration scale 0). */
    public static boolean reducedMotion(Context c) {
        try {
            return android.provider.Settings.Global.getFloat(
                    c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f) == 0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Guide/show overlay: circle + arrow + label drawn where he
     * should look/tap himself. Never clicks. Fades out by itself.
     */
    public static class GuideView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float gx = -1, gy = -1;
        private String text = "";
        private long shownAt = 0;

        public GuideView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        public void show(float x, float y, String label) {
            gx = x;
            gy = y;
            text = label == null ? "" : label;
            shownAt = System.currentTimeMillis();
            setVisibility(VISIBLE);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (gx < 0) return;
            long age = System.currentTimeMillis() - shownAt;
            if (age > 6000) {
                setVisibility(GONE);
                gx = -1;
                return;
            }
            float fade = age > 4800 ? 1f - (age - 4800) / 1200f : 1f;
            double t = System.currentTimeMillis() / 1000.0;
            float r = dp(getContext(), 42)
                    * (1f + 0.08f * (float) Math.sin(t * 4));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(getContext(), 4));
            paint.setColor(ACCENT);
            paint.setAlpha((int) (235 * fade));
            paint.setShadowLayer(dp(getContext(), 10), 0, 0,
                    Color.argb(140, 91, 108, 255));
            canvas.drawCircle(gx, gy, r, paint);
            paint.clearShadowLayer();
            // Arrow from upper-left into the circle.
            float ax = gx - r * 1.9f, ay = gy - r * 1.9f;
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(ax, ay, gx - r * 0.72f, gy - r * 0.72f, paint);
            Path head = new Path();
            head.moveTo(gx - r * 0.55f, gy - r * 0.55f);
            head.lineTo(gx - r * 1.05f, gy - r * 0.62f);
            head.lineTo(gx - r * 0.62f, gy - r * 1.05f);
            head.close();
            paint.setStyle(Paint.Style.FILL);
            canvas.drawPath(head, paint);
            if (!text.isEmpty()) {
                paint.setTextSize(dp(getContext(), 16));
                paint.setTypeface(font(true));
                float tw = paint.measureText(text);
                float bx = Math.max(dp(getContext(), 12),
                        Math.min(gx - tw / 2,
                                getWidth() - tw - dp(getContext(), 36)));
                float by = Math.max(dp(getContext(), 44), gy - r - dp(getContext(), 54));
                paint.setColor(Color.argb((int) (242 * fade), 255, 255, 255));
                canvas.drawRoundRect(new RectF(bx - dp(getContext(), 12),
                        by - dp(getContext(), 24),
                        bx + tw + dp(getContext(), 12),
                        by + dp(getContext(), 12)),
                        dp(getContext(), 16), dp(getContext(), 16), paint);
                paint.setColor(Color.argb((int) (255 * fade), 21, 23, 28));
                canvas.drawText(text, bx, by, paint);
            }
            postInvalidateDelayed(33);
        }
    }

    public static void pressable(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (reducedMotion(view.getContext())) {
                    if (a == MotionEvent.ACTION_DOWN) Craft.haptic(view);
                    return false;
                }
                if (a == MotionEvent.ACTION_DOWN
                        || a == MotionEvent.ACTION_MOVE) {
                    if (a == MotionEvent.ACTION_DOWN) Craft.haptic(view);
                    float dx = (e.getX() - view.getWidth() / 2f) * 0.06f;
                    float dy = (e.getY() - view.getHeight() / 2f) * 0.06f;
                    float max = dp(view.getContext(), 7);
                    dx = Math.max(-max, Math.min(max, dx));
                    dy = Math.max(-max, Math.min(max, dy));
                    view.animate().scaleX(0.965f).scaleY(0.965f)
                            .translationX(dx).translationY(dy)
                            .setDuration(90).start();
                } else if (a == MotionEvent.ACTION_UP
                        || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f)
                            .translationX(0f).translationY(0f)
                            .setDuration(280)
                            .setInterpolator(new OvershootInterpolator(2.2f))
                            .start();
                }
                return false; // clicks still fire
            }
        });
    }

    /** Bottom-nav glyphs, drawn in the upstream ink/accent language. */
    public static class NavIconView extends View {
        public static final int HOME = 0, SETUP = 1, MODEL = 2,
                ACTIVITY = 3, ABOUT = 4;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int kind;
        private float selected; // 0..1 animated

        public NavIconView(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        public void setSelectedAmount(float amount) {
            selected = amount;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            try {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) * 0.36f * (1f + 0.12f * selected);
            int color = blend(TEXT_3, ACCENT, selected);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1.8f, r * 0.16f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            switch (kind) {
                case HOME: {
                    Path p = new Path();
                    p.moveTo(cx - r, cy + r * 0.1f);
                    p.lineTo(cx, cy - r);
                    p.lineTo(cx + r, cy + r * 0.1f);
                    p.moveTo(cx - r * 0.68f, cy - r * 0.18f);
                    p.lineTo(cx - r * 0.68f, cy + r * 0.85f);
                    p.lineTo(cx + r * 0.68f, cy + r * 0.85f);
                    p.lineTo(cx + r * 0.68f, cy - r * 0.18f);
                    canvas.drawPath(p, paint);
                    break;
                }
                case SETUP: {
                    canvas.drawCircle(cx, cy, r * 0.95f, paint);
                    Path p = new Path();
                    p.moveTo(cx - r * 0.42f, cy + r * 0.02f);
                    p.lineTo(cx - r * 0.12f, cy + r * 0.36f);
                    p.lineTo(cx + r * 0.46f, cy - r * 0.34f);
                    canvas.drawPath(p, paint);
                    break;
                }
                case MODEL: {
                    // Four-point spark, the brain.
                    Path p = new Path();
                    p.moveTo(cx, cy - r);
                    p.quadTo(cx + r * 0.14f, cy - r * 0.14f, cx + r, cy);
                    p.quadTo(cx + r * 0.14f, cy + r * 0.14f, cx, cy + r);
                    p.quadTo(cx - r * 0.14f, cy + r * 0.14f, cx - r, cy);
                    p.quadTo(cx - r * 0.14f, cy - r * 0.14f, cx, cy - r);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawPath(p, paint);
                    break;
                }
                case ACTIVITY: {
                    canvas.drawLine(cx - r, cy - r * 0.55f, cx + r, cy - r * 0.55f, paint);
                    canvas.drawLine(cx - r, cy, cx + r * 0.55f, cy, paint);
                    canvas.drawLine(cx - r, cy + r * 0.55f, cx + r * 0.8f, cy + r * 0.55f, paint);
                    break;
                }
                default: { // ABOUT
                    canvas.drawCircle(cx, cy, r * 0.95f, paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(cx, cy - r * 0.38f, r * 0.13f, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawLine(cx, cy - r * 0.05f, cx, cy + r * 0.48f, paint);
                    break;
                }
            }
                    } catch (Throwable ignored) { }
        }

        private static int blend(int a, int b, float t) {
            t = Math.max(0f, Math.min(1f, t));
            return Color.rgb(
                    (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                    (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                    (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
        }
    }

    /**
     * The companion cursor, like upstream Freefall's: a mouse-pointer arrow
     * that flies across the screen to the spot it is about to tap. Tip is
     * the top-left point of the arrow.
     */
    /**
     * The companion cursor, like upstream Freefall's: a mouse-pointer arrow
     * that flies across the screen to the spot it is about to tap. Tip is
     * the top-left point of the arrow.
     */
    /**
     * The companion pointer: Master's confirmed Androfall drop logo
     * (purple-to-light-blue gradient, soft white glow, little white
     * border), small, with listening rings, breathing scale, and
     * pause/check/! glyphs by state. Drawn in a larger canvas so
     * rings/glow are not clipped (scale = width/44, body offset 8).
     */

    /**
     * Freefall-style listening waveform: 5 bars before the cursor
     * text. Listening = bars dance with the real mic level (blue);
     * thinking/working = slow purple pulse; speaking/replying =
     * fast green wave; paused = flat grey. Clear at a glance.
     */
    public static class WaveformView extends View {
        public static final int LISTENING = 0, THINKING = 1,
                SPEAKING = 2, PAUSED = 3;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int state = PAUSED;
        private float level = 0f;
        private long started = System.currentTimeMillis();

        public WaveformView(Context c) { super(c); }

        public void setState(int s) {
            if (state != s) { state = s; started = System.currentTimeMillis(); }
            invalidate();
        }

        public void setLevel(float l) {
            level = Math.max(0f, Math.min(1f, l));
            if (state == LISTENING) invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            int color = state == LISTENING ? 0xFF5B8CFF
                    : state == THINKING ? 0xFFB07CFF
                    : state == SPEAKING ? 0xFF3DDC97 : 0xFF8A93A6;
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            float t = (System.currentTimeMillis() - started) / 1000f;
            int bars = 5;
            float bw = dp(getContext(), 3);
            float gap = dp(getContext(), 2);
            float total = bars * bw + (bars - 1) * gap;
            float x = (w - total) / 2f;
            for (int i = 0; i < bars; i++) {
                float amp;
                if (state == LISTENING) {
                    float wave = 0.55f + 0.45f * (float) Math.sin(
                            t * 9 + i * 1.3);
                    amp = 0.15f + level * wave;
                } else if (state == THINKING) {
                    amp = 0.35f + 0.3f * (float) Math.sin(t * 3.2 + i * 0.9);
                } else if (state == SPEAKING) {
                    amp = 0.45f + 0.5f * Math.abs((float) Math.sin(
                            t * 11 + i * 1.7));
                } else {
                    amp = 0.12f;
                }
                float bh = Math.max(dp(getContext(), 3),
                        Math.min(1f, amp) * h);
                float top = (h - bh) / 2f;
                canvas.drawRoundRect(x, top, x + bw, top + bh,
                        bw / 2f, bw / 2f, paint);
                x += bw + gap;
            }
            if (state != PAUSED) postInvalidateDelayed(70);
        }
    }

    /** Frosted liquid-glass panel: translucent gradient + bright rim.
     *  Pair with window blur-behind where the OS supports it. */
    public static android.graphics.drawable.GradientDrawable glass(
            Context c) {
        return glass(c, 24);
    }

    public static android.graphics.drawable.GradientDrawable glass(
            Context c, int radiusDp) {
        return glass(c, radiusDp, false);
    }

    /** Frosted glass for dark screens (light=false, white text) and
     *  light screens (light=true, dark text on pale glass). */
    public static android.graphics.drawable.GradientDrawable glass(
            Context c, int radiusDp, boolean lightScreen) {
        android.graphics.drawable.GradientDrawable g =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable
                                .Orientation.TOP_BOTTOM,
                        lightScreen
                                ? new int[]{0xE6FFFFFF, 0xD9EAF0FF, 0xCCDFE8FA}
                                : new int[]{0x59243A6E, 0x40243A6E, 0x4D141B3D});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1)),
                lightScreen ? 0x33000000 : 0x66FFFFFF);
        return g;
    }

    public static class CursorView extends View {
        public static final int IDLE = 0, LISTENING = 1, WORKING = 2,
                PAUSED = 3, DONE = 4, ERROR = 5;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressed = false;
        private int state = LISTENING;
        private float micLevel = 0f;
        private long pressedAt = 0;

        public CursorView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // shadow layer support
        }

        public void setPressedLook(boolean pressed) {
            this.pressed = pressed;
            if (pressed) pressedAt = System.currentTimeMillis();
            invalidate();
        }

        public void setState(int state) {
            if (this.state != state) {
                this.state = state;
                invalidate();
            }
        }

        public void setMicLevel(float level) {
            micLevel = Math.max(0f, Math.min(1f, level));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            invalidate();
        }


        @Override
        protected void onDraw(Canvas canvas) {
            try {
            float w = getWidth();
            float k = w / 44f;              // upstream pt -> px scale
            float ox = 8 * k, oy = 8 * k;   // body offset inside canvas
            float cx = ox + 14 * k, cy = oy + 14 * k;
            long now = System.currentTimeMillis();
            double t = now / 1000.0;
            // Breath: 3.6 s period, scale 1 + 0.035, lift -1.5 (upstream).
            double breath = Math.sin(t * 2 * Math.PI / 3.6);
            float scale = (float) (1 + 0.035 * breath) * (pressed ? 0.92f : 1f);
            canvas.save();
            canvas.translate(0, (float) (-1.5 * breath * k));
            canvas.scale(scale, scale, cx, cy);

            int accent = Color.parseColor("#5B6CFF");
            int hold = Color.parseColor("#A78BFA");
            int cutaway = Color.parseColor("#E879F9");
            int landed = Color.parseColor("#38BDF8");

            // Listening rings (upstream: two accent strokes, mic-reactive).
            if (state == LISTENING) {
                double pulse = 0.5 + 0.5 * Math.sin(t * 2 * Math.PI / 1.2);
                float lv = Math.max(micLevel, (float) (0.18 * pulse));
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(accent);
                paint.setStrokeWidth(1.6f * k);
                paint.setAlpha(140);
                canvas.drawCircle(cx, cy, 11 * k * (1 + lv * 0.9f), paint);
                paint.setStrokeWidth(1.2f * k);
                paint.setAlpha(56);
                canvas.drawCircle(cx, cy, 11 * k * (1.3f + lv * 1.3f), paint);
                paint.setAlpha(255);
            }
            // Click ripple on press (upstream ripple: accent, expanding).
            if (pressedAt > 0) {
                float kk = (now - pressedAt) / 600f;
                if (kk < 1) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(accent);
                    paint.setStrokeWidth(2 * k);
                    paint.setAlpha((int) (178 * (1 - kk)));
                    canvas.drawCircle(cx, cy,
                            13 * k * (0.4f + 1.2f * kk), paint);
                    paint.setAlpha(255);
                }
            }

            // The pointer is Master's confirmed drop logo itself:
            // purple-to-light-blue gradient, soft white glow, little
            // white border. No navy disc, no old rings mark.
            paint.setStyle(Paint.Style.FILL);
            int glowColor;
            float glowR, glowY;
            if (state == PAUSED) { glowColor = hold; glowR = 7; glowY = 4; }
            else if (state == ERROR) { glowColor = cutaway; glowR = 6; glowY = 4; }
            else if (state == WORKING) { glowColor = ACCENT; glowR = 10; glowY = 6; }
            else { glowColor = ACCENT; glowR = 6; glowY = 4; }
            paint.setShadowLayer(glowR * k, 0, glowY * k,
                    Color.argb(state == WORKING ? 140 : 102,
                            Color.red(glowColor), Color.green(glowColor),
                            Color.blue(glowColor)));
            Bitmap ptr = pointer(getContext());
            if (ptr != null) {
                paint.setShader(null);
                paint.setAlpha(255);
                canvas.drawBitmap(ptr, null,
                        new RectF(ox, oy, ox + 28 * k, oy + 28 * k), paint);
            } else {
                // Fallback only if the image fails to decode.
                paint.setShader(new LinearGradient(ox, oy, ox + 28 * k, oy + 28 * k,
                        new int[]{Color.parseColor("#8B5CF6"),
                                Color.parseColor("#5B6CFF"),
                                Color.parseColor("#38BDF8")},
                        null, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, 13.2f * k, paint);
                paint.setShader(null);
            }
            paint.clearShadowLayer();
            if (state == PAUSED || state == ERROR) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.6f * k);
                paint.setColor(state == PAUSED ? hold : cutaway);
                canvas.drawCircle(cx, cy, 14.5f * k, paint);
            }

            // Glyphs (upstream BuddyGlyph).
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            if (state == PAUSED) {
                float bw = 2.2f * k, bh = 7 * k, gap = 2.2f * k;
                canvas.drawRoundRect(new RectF(cx - gap / 2 - bw, cy - bh / 2,
                        cx - gap / 2, cy + bh / 2), 0.8f * k, 0.8f * k, paint);
                canvas.drawRoundRect(new RectF(cx + gap / 2, cy - bh / 2,
                        cx + gap / 2 + bw, cy + bh / 2), 0.8f * k, 0.8f * k, paint);
            } else if (state == DONE || state == ERROR) {
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                paint.setTextSize((state == DONE ? 9 : 11) * k);
                String g = state == DONE ? "\u2713" : "!";
                Paint.FontMetrics fm = paint.getFontMetrics();
                canvas.drawText(g, cx, cy - (fm.ascent + fm.descent) / 2, paint);
            }
            canvas.restore();
            postInvalidateDelayed(33);
                    } catch (Throwable ignored) { }
        }
    }

    /**
     * The Home button, Shazam-style: one big round deep-navy
     * circle with the drop logo inside it, pulsing listening rings
     * expanding around it while Androfall listens. Tap to start/stop.
     */
    public static class BigDropButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean listening = false;
        // 10. Liquid fill: press fills the drop like liquid rising.
        private float liquid = 0f;
        private ValueAnimator liquidAnim;

        public BigDropButton(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        public void setListening(boolean listening) {
            if (this.listening != listening) {
                this.listening = listening;
                invalidate();
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) animateLiquid(1f);
            else if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) animateLiquid(0f);
            return super.onTouchEvent(e);
        }

        private void animateLiquid(float target) {
            if (liquidAnim != null) liquidAnim.cancel();
            liquidAnim = ValueAnimator.ofFloat(liquid, target);
            liquidAnim.setDuration(target > liquid ? 650 : 450);
            liquidAnim.setInterpolator(
                    new android.view.animation.DecelerateInterpolator(1.4f));
            liquidAnim.addUpdateListener(
                    new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    liquid = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            liquidAnim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            try {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) * 0.34f;
            long now = System.currentTimeMillis();
            double t = now / 1000.0;
            // Pulsing rings while listening (Shazam ripple).
            if (listening) {
                for (int i = 0; i < 3; i++) {
                    double phase = (t / 2.4 + i / 3.0) % 1.0;
                    float rr = r * (1f + (float) phase * 0.42f);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(2f, r * 0.035f));
                    paint.setColor(ACCENT);
                    paint.setAlpha((int) (150 * (1 - phase)));
                    canvas.drawCircle(cx, cy, rr, paint);
                }
                paint.setAlpha(255);
            }
            // Soft glow + big gradient circle, gentle breath.
            double breath = Math.sin(t * 2 * Math.PI / 3.6);
            float scale = listening ? (float) (1 + 0.02 * breath) : 1f;
            canvas.save();
            canvas.scale(scale, scale, cx, cy);
            paint.setStyle(Paint.Style.FILL);
            paint.setShadowLayer(r * 0.22f, 0, r * 0.10f,
                    Color.argb(listening ? 120 : 70, 91, 108, 255));
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                    new int[]{Color.parseColor("#1B2160"),
                            Color.parseColor("#0D1238"),
                            Color.parseColor("#080C26")},
                    null, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
            paint.clearShadowLayer();
            // Liquid rising inside the circle while pressed/listening:
            // wavy surface, gradient fill, clipped to the circle.
            float fillLevel = listening
                    ? Math.max(liquid, 0.55f
                            + 0.06f * (float) Math.sin(t * 2 * Math.PI / 2.4))
                    : liquid;
            if (fillLevel > 0.01f) {
                canvas.save();
                Path clip = new Path();
                clip.addCircle(cx, cy, r * 0.985f, Path.Direction.CW);
                canvas.clipPath(clip);
                float surfaceY = cy + r - fillLevel * 2f * r;
                Path wave = new Path();
                wave.moveTo(cx - r, surfaceY);
                for (float x = -r; x <= r; x += r / 12f) {
                    float y = surfaceY + (float) Math.sin(
                            (x / r) * 3.2 + t * 5.0) * r * 0.035f;
                    wave.lineTo(cx + x, y);
                }
                wave.lineTo(cx + r, cy + r);
                wave.lineTo(cx - r, cy + r);
                wave.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new LinearGradient(cx, surfaceY, cx, cy + r,
                        new int[]{Color.argb(150, 56, 189, 248),
                                Color.argb(190, 91, 108, 255),
                                Color.argb(210, 139, 92, 246)},
                        null, Shader.TileMode.CLAMP));
                canvas.drawPath(wave, paint);
                paint.setShader(null);
                canvas.restore();
                if (listening || liquid > 0.01f) postInvalidateDelayed(33);
            }
            // Master's confirmed drop logo inside the circle, at
            // ~58% of the circle diameter with breathing room
            // around it (Master: full-size was "so huge").
            float logoSize = r * 2 * 0.58f;
            if (!drawLogo(canvas, paint, getContext(),
                    cx - logoSize / 2, cy - logoSize / 2,
                    logoSize, logoSize / 2)) {
                float k = (r * 1.0f) / 28f;
                drawMark(canvas, paint, cx - 14 * k, cy - 14 * k, k, false);
            }
            canvas.restore();
            if (listening) postInvalidateDelayed(33);
            } catch (Throwable ignored) { }
        }
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
}
