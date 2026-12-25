package com.quickbeam.share;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Lightweight animated radar pulse view for nearby device discovery.
 * Automatically starts/stops animation on attach/detach and visibility changes.
 */
public class RadarPulseView extends View {

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint baseRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int accentColor = Color.parseColor("#0D9488");
    private float phase = 0f;
    private ValueAnimator animator;
    private Drawable centerIcon;
    private int iconSizePx;

    public RadarPulseView(Context context) {
        super(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(UiHelper.dp(context, 1.8f));

        baseRingPaint.setStyle(Paint.Style.STROKE);
        baseRingPaint.setStrokeWidth(UiHelper.dp(context, 1f));

        centerPaint.setStyle(Paint.Style.FILL);
        centerGlowPaint.setStyle(Paint.Style.FILL);

        iconSizePx = UiHelper.dp(context, 20);
        try {
            centerIcon = context.getDrawable(R.drawable.ic_wifi);
            if (centerIcon != null) {
                centerIcon = centerIcon.mutate();
                centerIcon.setTint(Color.WHITE);
            }
        } catch (Exception ignored) {}
        setAccentColor(accentColor);
    }

    public void setAccentColor(int color) {
        this.accentColor = color;
        centerPaint.setColor(color);
        centerGlowPaint.setColor(UiHelper.withAlpha(color, 36));
        baseRingPaint.setColor(UiHelper.withAlpha(color, 34));
        invalidate();
    }

    private void ensureAnimator() {
        if (animator != null) return;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(2400L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(anim -> {
            phase = (float) anim.getAnimatedValue();
            invalidate();
        });
    }

    public void startPulse() {
        ensureAnimator();
        if (!animator.isRunning()) animator.start();
    }

    public void stopPulse() {
        if (animator != null && animator.isRunning()) animator.cancel();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() == VISIBLE) startPulse();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isAttachedToWindow()) startPulse();
        else stopPulse();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float maxR = Math.min(cx, cy) - UiHelper.dp(getContext(), 4);
        float minR = UiHelper.dp(getContext(), 20);
        if (maxR <= minR) return;

        // Subtle static guide rings
        canvas.drawCircle(cx, cy, maxR * 0.92f, baseRingPaint);
        canvas.drawCircle(cx, cy, minR + (maxR - minR) * 0.45f, baseRingPaint);

        // 3 smooth expanding pulse rings
        for (int i = 0; i < 3; i++) {
            float t = (phase + i / 3f) % 1f;
            float r = minR + (maxR - minR) * t;
            int alpha = Math.round((1f - t) * 145f);
            ringPaint.setColor(UiHelper.withAlpha(accentColor, Math.max(0, alpha)));
            canvas.drawCircle(cx, cy, r, ringPaint);
        }

        // Center halo + dot
        canvas.drawCircle(cx, cy, minR + UiHelper.dp(getContext(), 6), centerGlowPaint);
        canvas.drawCircle(cx, cy, minR, centerPaint);

        if (centerIcon != null) {
            int half = iconSizePx / 2;
            int l = Math.round(cx) - half;
            int t = Math.round(cy) - half;
            centerIcon.setBounds(l, t, l + iconSizePx, t + iconSizePx);
            centerIcon.draw(canvas);
        }
    }
}
