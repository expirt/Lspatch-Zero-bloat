package org.lsposed.spoof.tester;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;

public final class MaterialThemeHelper {

    // Modern Material 3 Dark Colors
    public static final int C_BG = 0xFF0E1116;
    public static final int C_SURFACE = 0xFF161B22;
    public static final int C_SURFACE_VARIANT = 0xFF21262D;
    public static final int C_SURFACE_HIGH = 0xFF2A313C;
    public static final int C_OUTLINE = 0xFF30363D;
    public static final int C_PRIMARY = 0xFF79A8FF;
    public static final int C_PRIMARY_CONTAINER = 0xFF003D99;
    public static final int C_ON_PRIMARY = 0xFF001F52;
    public static final int C_ACCENT = 0xFF64D2FF;
    public static final int C_SUCCESS = 0xFF56D364;
    public static final int C_WARNING = 0xFFE3B341;
    public static final int C_ERROR = 0xFFF85149;
    public static final int C_TEXT_PRIMARY = 0xFFF0F6FC;
    public static final int C_TEXT_SECONDARY = 0xFF8B949E;
    public static final int C_TEXT_MUTED = 0xFF6E7681;

    private MaterialThemeHelper() {}

    public static int dp(Context ctx, float dpVal) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dpVal, ctx.getResources().getDisplayMetrics());
    }

    public static GradientDrawable createCardDrawable(Context ctx, int bgColor, int borderColor, float cornerRadiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(bgColor);
        if (borderColor != Color.TRANSPARENT) {
            gd.setStroke(dp(ctx, 1), borderColor);
        }
        gd.setCornerRadius(dp(ctx, cornerRadiusDp));
        return gd;
    }

    public static RippleDrawable createRippleButton(Context ctx, int normalColor, int rippleColor, float cornerRadiusDp) {
        GradientDrawable content = createCardDrawable(ctx, normalColor, Color.TRANSPARENT, cornerRadiusDp);
        GradientDrawable mask = createCardDrawable(ctx, Color.WHITE, Color.TRANSPARENT, cornerRadiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static GradientDrawable createPillDrawable(Context ctx, int fillColor, float cornerRadiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, cornerRadiusDp));
        return gd;
    }
}
