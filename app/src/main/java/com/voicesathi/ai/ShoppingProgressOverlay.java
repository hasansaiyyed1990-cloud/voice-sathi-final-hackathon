package com.voicesathi.ai;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

final class ShoppingProgressOverlay {
    private final Context context;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout banner;

    ShoppingProgressOverlay(Context context) {
        this.context = context;
        wm = context.getSystemService(WindowManager.class);
    }

    void show(String title, String... columns) {
        hide();
        if (!Settings.canDrawOverlays(context)) return;
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xff10263c);
        int pad = Math.round(12 * context.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.addView(label(title, 21, 0xffffffff));
        if (columns.length > 0) {
            LinearLayout row = new LinearLayout(context);
            for (String column : columns)
                row.addView(label(column, 17, 0xffffdf7b), new LinearLayout.LayoutParams(0, -2, 1));
            box.addView(row);
        }
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP;
        try {
            wm.addView(box, p);
            banner = box;
        } catch (RuntimeException unavailable) { /* Voice feedback remains available. */ }
    }

    private TextView label(String text, int size, int color) {
        TextView v = new TextView(context);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return v;
    }

    void dismissLater() { main.postDelayed(this::hide, 12000); }

    void hide() {
        main.removeCallbacksAndMessages(null);
        if (banner != null) {
            try { wm.removeViewImmediate(banner); } catch (IllegalArgumentException ignored) {}
            banner = null;
        }
    }
}
