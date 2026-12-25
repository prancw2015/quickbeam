package com.quickbeam.share;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class UiHelper {

    private UiHelper() {}

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable roundRect(int fill, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable roundRectBorder(int fill, int stroke, int strokePx, float radiusPx) {
        GradientDrawable d = roundRect(fill, radiusPx);
        d.setStroke(strokePx, stroke);
        return d;
    }

    public static RippleDrawable rippleRoundRect(int fill, int ripple, float radiusPx) {
        GradientDrawable c = roundRect(fill, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(ripple), c, c);
    }

    public static RippleDrawable rippleRoundRectBorder(int fill, int stroke, int strokePx, int ripple, float radiusPx) {
        GradientDrawable c = roundRectBorder(fill, stroke, strokePx, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(ripple), c, c);
    }

    public static TextView makeText(Context ctx, String text, int color, float sp, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView makePill(Context ctx, String text, int bg, int fg, float sp) {
        TextView tv = makeText(ctx, text, fg, sp, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4));
        tv.setBackground(roundRect(bg, dp(ctx, 99)));
        return tv;
    }

    public static ImageView makeIcon(Context ctx, int resId, int tint, float sizeDp) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int s = dp(ctx, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return iv;
    }

    public static ImageView makeIconButton(Context ctx, int resId, int tint, int bg, float sizeDp, View.OnClickListener l) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tint);
        int p = dp(ctx, 8);
        iv.setPadding(p, p, p, p);
        iv.setBackground(rippleRoundRect(bg, withAlpha(tint, 50), dp(ctx, 12)));
        int s = dp(ctx, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setOnClickListener(l);
        return iv;
    }

    public static int withAlpha(int color, int a) {
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
