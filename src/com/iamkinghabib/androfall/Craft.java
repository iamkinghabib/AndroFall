package com.iamkinghabib.androfall;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

/**
 * High-craft transitions (from Master's video "10 High Craft
 * Transitions AI Won't Do Unless You Ask"), hand-built, no deps:
 * toggle squash, hold-to-confirm, magnetic lean, pill glide (nav),
 * skeleton handoff, button-to-progress, origin-aware menu,
 * search expand, liquid fill (Home drop). Velocity tilt needs a
 * slider — Androfall has none, so it is honestly not used.
 */
public final class Craft {
    private Craft() { }

    public static void haptic(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Throwable ignored) { }
    }

    public static void hapticLong(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Throwable ignored) { }
    }

    /** 1. Toggle squash: knob stretches while sliding, colour morphs. */
    public static class SquashToggle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;
        private float pos; // 0 off .. 1 on
        private float squash; // 0 rest .. 1 mid-slide stretch
        private ValueAnimator anim;
        private Runnable onToggle;

        public SquashToggle(Context c) {
            super(c);
            setClickable(true);
        }

        public void setOnToggle(Runnable r) { onToggle = r; }
        public boolean isOn() { return on; }

        public void setOn(boolean value, boolean animate) {
            on = value;
            float target = value ? 1f : 0f;
            if (!animate) { pos = target; squash = 0f; invalidate(); return; }
            if (anim != null) anim.cancel();
            final float from = pos;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(340);
            anim.setInterpolator(new OvershootInterpolator(1.1f));
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    float t = (Float) a.getAnimatedValue();
                    pos = from + (target - from) * t;
                    squash = (float) Math.sin(Math.min(1f, Math.max(0f, t))
                            * Math.PI);
                    invalidate();
                }
            });
            anim.start();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                haptic(this);
                setOn(!on, true);
                if (onToggle != null) onToggle.run();
                return true;
            }
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            int track = blend(Color.parseColor("#232C66"), Ui.ACCENT,
                    clamp(pos));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(track);
            canvas.drawRoundRect(new RectF(0, 0, w, h), r, r, paint);
            float knobR = r - Ui.dp(getContext(), 3);
            float cx = r + (w - 2 * r) * clamp(pos);
            float stretch = 1f + 0.38f * squash;
            float squeeze = 1f - 0.16f * squash;
            paint.setColor(Color.WHITE);
            paint.setShadowLayer(Ui.dp(getContext(), 4), 0,
                    Ui.dp(getContext(), 2), 0x55000000);
            canvas.drawRoundRect(new RectF(cx - knobR * stretch,
                    h / 2f - knobR * squeeze, cx + knobR * stretch,
                    h / 2f + knobR * squeeze), knobR, knobR, paint);
            paint.clearShadowLayer();
        }
    }

    /**
     * 2. Hold to confirm: press and hold, fill sweeps across;
     * release early cancels. Only a full hold fires.
     */
    public static class HoldButton extends TextView {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fill;
        private ValueAnimator anim;
        private Runnable onConfirm;
        private boolean fired;

        public HoldButton(Context c, String label) {
            super(c);
            setText(label);
            setTextSize(14);
            setTextColor(Ui.RED);
            setTypeface(Ui.fontMedium());
            setGravity(android.view.Gravity.CENTER);
            setPadding(Ui.dp(c, 16), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9));
            setBackground(Ui.rounded(0x22E879F9, 0x55E879F9, 999, c));
            setClickable(true);
        }

        public void setOnConfirm(Runnable r) { onConfirm = r; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    fired = false;
                    haptic(this);
                    if (anim != null) anim.cancel();
                    anim = ValueAnimator.ofFloat(fill, 1f);
                    anim.setDuration((long) (900 * (1f - fill)));
                    anim.setInterpolator(new DecelerateInterpolator(1f));
                    anim.addUpdateListener(
                            new ValueAnimator.AnimatorUpdateListener() {
                        @Override public void onAnimationUpdate(
                                ValueAnimator a) {
                            fill = (Float) a.getAnimatedValue();
                            invalidate();
                            if (fill >= 0.999f && !fired) {
                                fired = true;
                                hapticLong(HoldButton.this);
                                if (onConfirm != null) onConfirm.run();
                            }
                        }
                    });
                    anim.start();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!fired) {
                        if (anim != null) anim.cancel();
                        anim = ValueAnimator.ofFloat(fill, 0f);
                        anim.setDuration(220);
                        anim.addUpdateListener(
                                new ValueAnimator.AnimatorUpdateListener() {
                            @Override public void onAnimationUpdate(
                                    ValueAnimator a) {
                                fill = (Float) a.getAnimatedValue();
                                invalidate();
                            }
                        });
                        anim.start();
                    }
                    return true;
                default:
                    return true;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            if (fill > 0f) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x44E879F9);
                float r = getHeight() / 2f;
                canvas.save();
                canvas.clipRect(0, 0, getWidth() * fill, getHeight());
                canvas.drawRoundRect(new RectF(0, 0, getWidth(),
                        getHeight()), r, r, paint);
                canvas.restore();
            }
            super.onDraw(canvas);
        }
    }

    /**
     * 6. Button to progress: the button itself becomes the progress
     * bar (staged % from real scan steps), then a result button.
     */
    public static class ProgressButton extends TextView {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress = -1f; // -1 idle
        private String idleLabel;

        public ProgressButton(Context c, String label) {
            super(c);
            idleLabel = label;
            setText(label);
            setTextSize(14);
            setTextColor(Ui.ACCENT);
            setTypeface(Ui.fontMedium());
            setGravity(android.view.Gravity.CENTER);
            setPadding(Ui.dp(c, 16), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9));
            setBackground(Ui.ripple(
                    Ui.rounded(0x335B6CFF, 0x665B6CFF, 999, c), 0x33FFFFFF));
            setClickable(true);
            setMinWidth(Ui.dp(c, 170));
        }

        public void setProgress(float p, String stage) {
            progress = clamp(p);
            setText(stage + "  " + Math.round(progress * 100) + "%");
            invalidate();
        }

        public void setResult(String label, boolean ok) {
            progress = ok ? 1f : -1f;
            setText(label);
            setTextColor(ok ? Ui.GREEN : Ui.RED);
            invalidate();
            postDelayed(new Runnable() {
                @Override public void run() {
                    progress = -1f;
                    setText(idleLabel);
                    setTextColor(Ui.ACCENT);
                    invalidate();
                }
            }, 2600);
        }

        public void reset() {
            progress = -1f;
            setText(idleLabel);
            setTextColor(Ui.ACCENT);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (progress >= 0f) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x555B6CFF);
                float r = getHeight() / 2f;
                canvas.save();
                canvas.clipRect(0, 0, getWidth() * progress, getHeight());
                canvas.drawRoundRect(new RectF(0, 0, getWidth(),
                        getHeight()), r, r, paint);
                canvas.restore();
            }
            super.onDraw(canvas);
        }
    }

    /** 5. Skeleton handoff: shimmer rows in the real layout's shape. */
    public static class Skeleton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int rows;

        public Skeleton(Context c, int rows) {
            super(c);
            this.rows = rows;
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float rowH = Ui.dp(getContext(), 52);
            float gap = Ui.dp(getContext(), 8);
            long now = System.currentTimeMillis();
            float phase = (now % 1400) / 1400f;
            for (int i = 0; i < rows; i++) {
                float top = i * (rowH + gap);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Ui.BG);
                canvas.drawRoundRect(new RectF(0, top, w, top + rowH),
                        Ui.dp(getContext(), 16), Ui.dp(getContext(), 16),
                        paint);
                // Shimmer sweep + two text-line bars, same layout as
                // the real API/model rows that replace it.
                float sweep = (phase * 1.6f - 0.3f) * w;
                paint.setColor(0x2A5B6CFF);
                canvas.save();
                canvas.clipRect(sweep - w * 0.25f, top,
                        sweep + w * 0.25f, top + rowH);
                canvas.drawRoundRect(new RectF(0, top, w, top + rowH),
                        Ui.dp(getContext(), 16), Ui.dp(getContext(), 16),
                        paint);
                canvas.restore();
                paint.setColor(0x335B6CFF);
                float pad = Ui.dp(getContext(), 14);
                canvas.drawRoundRect(new RectF(pad, top + Ui.dp(getContext(), 12),
                        pad + w * 0.45f, top + Ui.dp(getContext(), 22)),
                        Ui.dp(getContext(), 5), Ui.dp(getContext(), 5), paint);
                canvas.drawRoundRect(new RectF(pad, top + Ui.dp(getContext(), 30),
                        pad + w * 0.65f, top + Ui.dp(getContext(), 38)),
                        Ui.dp(getContext(), 4), Ui.dp(getContext(), 4), paint);
            }
            postInvalidateDelayed(33);
        }
    }

    static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    static int blend(int a, int b, float t) {
        t = clamp(t);
        return Color.rgb(
                (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }
}
