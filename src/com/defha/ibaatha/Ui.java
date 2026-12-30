package com.defha.ibaatha;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/** Programmatic UI helpers with light/dark palettes. Violet identity. */
public final class Ui {
    private Ui() {}

    public static boolean dark(Context ctx) {
        int t = Store.theme();
        if (t == 1) return false;
        if (t == 2) return true;
        int mode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int bg(Context c)      { return dark(c) ? 0xFF0F1220 : 0xFFF4F5FB; }
    public static int surface(Context c) { return dark(c) ? 0xFF1A1F36 : 0xFFFFFFFF; }
    public static int surface2(Context c){ return dark(c) ? 0xFF232949 : 0xFFE9EBF7; }
    public static int text(Context c)    { return dark(c) ? 0xFFEEF1FF : 0xFF171B30; }
    public static int muted(Context c)   { return dark(c) ? 0xFFA7AED1 : 0xFF5B6285; }
    public static int accent()           { return 0xFF6C5CFF; }
    public static int accent2()          { return 0xFF00C2A8; }
    public static int danger()           { return 0xFFE5484D; }
    public static int warn()             { return 0xFFFFB020; }

    public static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, (int) radiusDp));
        return g;
    }

    public static GradientDrawable gradient(Context c, int c1, int c2, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                I18n.arabic ? GradientDrawable.Orientation.RIGHT_LEFT
                            : GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{c1, c2});
        g.setCornerRadius(dp(c, (int) radiusDp));
        return g;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static ScrollView scroll(Context c, View content) {
        ScrollView sv = new ScrollView(c);
        sv.setBackgroundColor(bg(c));
        sv.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        sv.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    public static TextView text(Context c, String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        tv.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        return tv;
    }

    public static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        if (primary) {
            b.setTextColor(Color.WHITE);
            b.setBackground(gradient(c, accent(), 0xFF8A5CFF, 16));
        } else {
            b.setTextColor(text(c));
            b.setBackground(round(surface2(c), 16, c));
        }
        b.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        b.setStateListAnimator(null);
        return b;
    }

    public static Button dangerButton(Context c, String s) {
        Button b = button(c, s, false);
        b.setTextColor(danger());
        return b;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = column(c);
        l.setBackground(round(surface(c), 20, c));
        l.setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(c, 6), 0, dp(c, 6));
        l.setLayoutParams(lp);
        return l;
    }

    public static void addSpacer(Context c, LinearLayout parent, int hDp) {
        View v = new View(c);
        parent.addView(v, new LinearLayout.LayoutParams(1, dp(c, hDp)));
    }

    public static ProgressBar progress(Context c) {
        ProgressBar pb = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        pb.setProgress(0);
        pb.getProgressDrawable().setTint(accent());
        pb.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        return pb;
    }

    public static String etaText(long sec) {
        if (sec < 0) return "…";
        if (sec < 60) return sec + (I18n.arabic ? " ث" : "s");
        if (sec < 3600) return (sec / 60) + (I18n.arabic ? " د " : "m ") + (sec % 60) + (I18n.arabic ? " ث" : "s");
        return (sec / 3600) + (I18n.arabic ? " س " : "h ") + ((sec % 3600) / 60) + (I18n.arabic ? " د" : "m");
    }

    public static String kindIcon(int kind, String mime) {
        switch (kind) {
            case Model.KIND_IMAGE: return "🖼";
            case Model.KIND_VIDEO: return "🎬";
            case Model.KIND_AUDIO: return "🎵";
            case Model.KIND_APP: return "📱";
            case Model.KIND_CONTACT: return "👤";
            case Model.KIND_TEXT: return "📝";
            case Model.KIND_DOC: return "📄";
            default:
                if (mime != null && mime.startsWith("image/")) return "🖼";
                if (mime != null && mime.startsWith("video/")) return "🎬";
                if (mime != null && mime.startsWith("audio/")) return "🎵";
                return "📦";
        }
    }
}
