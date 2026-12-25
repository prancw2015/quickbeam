package com.quickbeam.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class UiHelper {

    public static final int WEIGHT_REGULAR = 0;
    public static final int WEIGHT_MEDIUM = 1;
    public static final int WEIGHT_SEMIBOLD = 2;
    public static final int WEIGHT_BOLD = 3;

    private static Typeface fontRegular;
    private static Typeface fontMedium;
    private static Typeface fontSemiBold;
    private static Typeface fontBold;

    private UiHelper() {}

    public static Typeface getFont(Context ctx, int weight) {
        if (ctx == null) return weight >= WEIGHT_SEMIBOLD ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        Context app = ctx.getApplicationContext();
        try {
            if (weight == WEIGHT_BOLD) {
                if (fontBold == null) fontBold = app.getResources().getFont(R.font.plex_arabic_bold);
                return fontBold;
            }
            if (weight == WEIGHT_SEMIBOLD) {
                if (fontSemiBold == null) fontSemiBold = app.getResources().getFont(R.font.plex_arabic_semibold);
                return fontSemiBold;
            }
            if (weight == WEIGHT_MEDIUM) {
                if (fontMedium == null) fontMedium = app.getResources().getFont(R.font.plex_arabic_medium);
                return fontMedium;
            }
            if (fontRegular == null) fontRegular = app.getResources().getFont(R.font.plex_arabic_regular);
            return fontRegular;
        } catch (Throwable ignored) {
            return weight >= WEIGHT_SEMIBOLD ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        }
    }

    public static void applyFont(TextView tv, Context ctx, int weight) {
        if (tv == null) return;
        try {
            tv.setTypeface(getFont(ctx, weight));
            tv.setIncludeFontPadding(false);
        } catch (Throwable ignored) {}
    }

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

    public static GradientDrawable gradientRoundRect(int startColor, int endColor, float radiusPx,
                                                     GradientDrawable.Orientation orientation) {
        GradientDrawable d = new GradientDrawable(orientation, new int[]{startColor, endColor});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static RippleDrawable rippleRoundRect(int fill, int ripple, float radiusPx) {
        GradientDrawable c = roundRect(fill, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(ripple), c, c);
    }

    public static RippleDrawable rippleGradientRoundRect(int startColor, int endColor, int ripple,
                                                         float radiusPx, GradientDrawable.Orientation orientation) {
        GradientDrawable c = gradientRoundRect(startColor, endColor, radiusPx, orientation);
        return new RippleDrawable(ColorStateList.valueOf(ripple), c, c);
    }

    public static RippleDrawable rippleRoundRectBorder(int fill, int stroke, int strokePx, int ripple, float radiusPx) {
        GradientDrawable c = roundRectBorder(fill, stroke, strokePx, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(ripple), c, c);
    }

    public static TextView makeText(Context ctx, String text, int color, float sp, boolean bold) {
        return makeText(ctx, text, color, sp, bold ? WEIGHT_BOLD : WEIGHT_REGULAR);
    }

    public static TextView makeText(Context ctx, String text, int color, float sp, int weight) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        applyFont(tv, ctx, weight);
        return tv;
    }

    public static TextView makePill(Context ctx, String text, int bg, int fg, float sp) {
        TextView tv = makeText(ctx, text, fg, sp, WEIGHT_SEMIBOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 11), dp(ctx, 5), dp(ctx, 11), dp(ctx, 5));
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
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p = dp(ctx, Math.max(7, sizeDp * 0.24f));
        iv.setPadding(p, p, p, p);
        iv.setBackground(rippleRoundRect(bg, withAlpha(tint, 45), dp(ctx, 12)));
        int s = dp(ctx, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setOnClickListener(l);
        return iv;
    }

    public static int withAlpha(int color, int a) {
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    @SuppressWarnings("deprecation")
    public static void applySystemBars(Activity activity, int statusBarColor, int navBarColor, boolean isDark) {
        if (activity == null) return;
        try {
            Window w = activity.getWindow();
            if (w == null) return;
            w.setStatusBarColor(statusBarColor);
            w.setNavigationBarColor(navBarColor);
            View decor = w.peekDecorView();
            if (decor == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ctrl.setSystemBarsAppearance(isDark ? 0 : mask, mask);
                }
            } else {
                int flags = decor.getSystemUiVisibility();
                int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                flags = isDark ? (flags & ~lightFlags) : (flags | lightFlags);
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {}
    }

    public static void applySoftElevation(View v, Context ctx, float elevationDp, boolean isDark) {
        if (v == null) return;
        try {
            v.setElevation(dp(ctx, isDark ? Math.max(1f, elevationDp * 0.6f) : elevationDp));
            v.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        } catch (Throwable ignored) {}
    }

    /**
     * Resolves whether dark mode should be active:
     *   0 = follow system, 1 = always light, 2 = always dark,
     *   3 = scheduled by local time (light 06:00-17:59, dark 18:00-05:59).
     */
    public static boolean isDarkForMode(Context ctx, int themeMode) {
        if (themeMode == 1) return false;
        if (themeMode == 2) return true;
        if (themeMode == 3) {
            int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
            return hour < 6 || hour >= 18;
        }
        return (ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    public interface QueryListener {
        void onQueryChanged(String query);
    }

    /**
     * Modern rounded search bar with embedded leading search icon and trailing clear button.
     */
    public static LinearLayout makeSearchBar(Context ctx, String hint, int bg, int border,
                                             int textColor, int mutedColor, int accentColor,
                                             final QueryListener listener) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(ctx, 12), dp(ctx, 2), dp(ctx, 8), dp(ctx, 2));
        box.setBackground(roundRectBorder(bg, border, dp(ctx, 1), dp(ctx, 14)));

        ImageView searchIv = makeIcon(ctx, R.drawable.ic_search, mutedColor, 18);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18));
        siLp.setMarginEnd(dp(ctx, 8));
        box.addView(searchIv, siLp);

        final EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setTextColor(textColor);
        et.setHintTextColor(mutedColor);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        et.setSingleLine(true);
        et.setBackgroundColor(Color.TRANSPARENT);
        et.setPadding(0, dp(ctx, 9), 0, dp(ctx, 9));
        applyFont(et, ctx, WEIGHT_REGULAR);
        box.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ImageView clearIv = makeIcon(ctx, R.drawable.ic_close, mutedColor, 26);
        int cp = dp(ctx, 5);
        clearIv.setPadding(cp, cp, cp, cp);
        clearIv.setBackground(rippleRoundRect(Color.TRANSPARENT, withAlpha(accentColor, 40), dp(ctx, 99)));
        clearIv.setVisibility(View.GONE);
        clearIv.setOnClickListener(v -> et.setText(""));
        box.addView(clearIv);

        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString() : "";
                clearIv.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (listener != null) listener.onQueryChanged(q);
            }
        });
        return box;
    }

    public static AlertDialog showModernDialog(Activity activity, String title, String message,
                                                 View customBody, int bgSurface, int bgAlt,
                                                 int textPrimary, int textSecondary, int accentColor,
                                                 String positiveText, int positiveBg,
                                                 final Runnable onPositive,
                                                 String negativeText, final Runnable onNegative) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        card.setBackground(roundRect(bgSurface, dp(activity, 24)));
        card.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 16));

        if (title != null && !title.isEmpty()) {
            TextView tvTitle = makeText(activity, title, textPrimary, 17, WEIGHT_BOLD);
            card.addView(tvTitle);
        }

        if (message != null && !message.isEmpty()) {
            TextView tvMsg = makeText(activity, message, textSecondary, 13.5f, WEIGHT_REGULAR);
            tvMsg.setLineSpacing(dp(activity, 4), 1f);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.topMargin = dp(activity, 10);
            card.addView(tvMsg, mLp);
        }

        if (customBody != null) {
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(activity, 12);
            card.addView(customBody, bLp);
        }

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(card)
                .setCancelable(true)
                .create();

        if (positiveText != null || negativeText != null) {
            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = dp(activity, 18);

            if (positiveText != null) {
                TextView pos = makeText(activity, positiveText, Color.WHITE, 13.5f, WEIGHT_SEMIBOLD);
                pos.setGravity(Gravity.CENTER);
                pos.setPadding(dp(activity, 18), dp(activity, 11), dp(activity, 18), dp(activity, 11));
                pos.setBackground(rippleRoundRect(positiveBg != 0 ? positiveBg : accentColor,
                        withAlpha(Color.WHITE, 55), dp(activity, 14)));
                pos.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (onPositive != null) onPositive.run();
                });
                actions.addView(pos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }

            if (negativeText != null) {
                TextView neg = makeText(activity, negativeText, textSecondary, 13.5f, WEIGHT_SEMIBOLD);
                neg.setGravity(Gravity.CENTER);
                neg.setPadding(dp(activity, 16), dp(activity, 11), dp(activity, 16), dp(activity, 11));
                neg.setBackground(rippleRoundRect(bgAlt, withAlpha(accentColor, 35), dp(activity, 14)));
                neg.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (onNegative != null) onNegative.run();
                });
                LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                        positiveText != null ? ViewGroup.LayoutParams.WRAP_CONTENT : 0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        positiveText != null ? 0f : 1f);
                if (positiveText != null) nLp.setMarginStart(dp(activity, 8));
                actions.addView(neg, nLp);
            }

            card.addView(actions, aLp);
        }

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dialog.show();
        return dialog;
    }

    /**
     * Sleek rounded option row with colored icon badge, bold title, and muted subtitle
     * for custom action dialogs (replacing raw system AlertDialog.setItems lists).
     */
    public static LinearLayout makeDialogOptionRow(Context ctx, int iconRes, int tint, int softBg,
                                                   int rowBg, int borderColor,
                                                   int textPrimary, int textMuted,
                                                   String title, String subtitle,
                                                   View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11));
        row.setBackground(rippleRoundRectBorder(rowBg, borderColor, dp(ctx, 1),
                withAlpha(tint, 38), dp(ctx, 16)));

        android.widget.FrameLayout iw = new android.widget.FrameLayout(ctx);
        iw.setBackground(roundRect(softBg, dp(ctx, 12)));
        iw.addView(makeIcon(ctx, iconRes, tint, 20),
                new android.widget.FrameLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20), Gravity.CENTER));
        row.addView(iw, new LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40)));

        LinearLayout txt = new LinearLayout(ctx);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(dp(ctx, 12), 0, dp(ctx, 4), 0);
        TextView t = makeText(ctx, title, textPrimary, 13.5f, WEIGHT_SEMIBOLD);
        txt.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = makeText(ctx, subtitle, textMuted, 11.5f, WEIGHT_REGULAR);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(ctx, 2);
            txt.addView(s, sLp);
        }
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(onClick);
        return row;
    }
}
