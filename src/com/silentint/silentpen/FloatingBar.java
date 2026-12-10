package com.silentint.silentpen;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.util.Log;

/**
 * 悬浮工具条。
 *
 * 墨水屏风格：浅灰底、细边、圆角、深灰字，没有阴影和渐变。
 * 可以收起成一枚小按钮，展开后是完整操作条。
 */
public class FloatingBar {

    public interface OnAction {
        void onClear();

        void onStop();

        void onSize(int delta);

        void onToggleMode();

        /** 工具条移动/尺寸变化，用于刷新硬件层的不绘制区域 */
        void onMoved();
    }

    private static final int BG = 0xFFF7F7F7;
    private static final int BORDER = 0xFFC9C9C9;
    private static final int TEXT = 0xFF2F2F2F;
    private static final int BTN_BG = 0xFFE9E9E9;
    private static final int BTN_BG_MAIN = 0xFFDCDCDC;
    private static final String TAG = "SilentPen/Bar";

    private final Context ctx;
    private final WindowManager wm;
    private LinearLayout root;
    private WindowManager.LayoutParams lp;
    private OnAction action;
    private boolean shown;
    private boolean expanded = true;

    private TextView btnToggle;
    private TextView btnMode;
    private TextView btnSize;
    private TextView handle;
    private TextView btnClear;
    private TextView btnMinus;
    private TextView btnPlus;
    private TextView btnStop;

    public FloatingBar(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    public void setOnAction(OnAction a) {
        this.action = a;
    }

    public void show() {
        if (shown) {
            refresh();
            return;
        }
        int d = (int) ctx.getResources().getDisplayMetrics().density;

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setBackground(rounded(BG, BORDER, 20 * d));
        int pad = 8 * d;
        root.setPadding(pad, pad, pad, pad);

        handle = btn("⠿", BTN_BG, 26, 14, 18);
        handle.setOnTouchListener(dragListener());

        btnToggle = btn("✎", BTN_BG_MAIN, 32, 20, 22);
        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setExpanded(!expanded);
            }
        });

        btnMode = btn("", BTN_BG, 24, 20, 20);
        btnSize = btn("", Color.TRANSPARENT, 24, 8, 14);
        btnClear = btn("清", BTN_BG, 24, 20, 20);
        btnMinus = btn("−", BTN_BG, 26, 18, 18);
        btnPlus = btn("+", BTN_BG, 26, 18, 18);
        btnStop = btn("停", BTN_BG, 24, 20, 20);

        root.addView(handle);
        root.addView(btnToggle);
        root.addView(btnMode);
        root.addView(btnMinus);
        root.addView(btnSize);
        root.addView(btnPlus);
        root.addView(btnClear);
        root.addView(btnStop);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = 12 * d;
        lp.y = 140 * d;

        try {
            wm.addView(root, lp);
            shown = true;
        } catch (Throwable t) {
            shown = false;
        }
        setExpanded(true);
        refresh();
        root.post(new Runnable() {
            @Override
            public void run() {
                notifyMoved();
            }
        });
    }

    /**
     * 工具条显示后不再重建窗口。
     * 之前用 remove/add 抢占层级，点击切换模式的回调里重建自身窗口，
     * 会出现层级/触摸状态错乱，所以这里只保留一个稳定的窗口。
     */
    public void hide() {
        if (!shown || root == null) return;
        try {
            wm.removeView(root);
        } catch (Throwable ignored) {
        }
        root = null;
        shown = false;
    }

    /** 工具条在屏幕上的逻辑坐标；未显示或尚未布局时返回 null */
    public Rect getBounds() {
        if (!shown || root == null) return null;
        int w = root.getWidth();
        int h = root.getHeight();
        if (w <= 0 || h <= 0) return null;
        int[] loc = new int[2];
        root.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
    }

    public void refresh() {
        if (btnMode == null) return;
        PenConfig c = PenConfig.load(ctx);
        btnMode.setText(c.isAnnotate() ? "批注" : "穿透");
        btnSize.setText(String.valueOf(c.penSize));
    }

    private void setExpanded(boolean on) {
        expanded = on;
        int vis = on ? View.VISIBLE : View.GONE;
        handle.setVisibility(vis);
        btnMode.setVisibility(vis);
        btnSize.setVisibility(vis);
        btnClear.setVisibility(vis);
        btnMinus.setVisibility(vis);
        btnPlus.setVisibility(vis);
        btnStop.setVisibility(vis);
        btnToggle.setText("✎");
        notifyMoved();
    }

    private void notifyMoved() {
        if (action != null) action.onMoved();
    }

    private GradientDrawable rounded(int fill, int stroke, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (stroke != Color.TRANSPARENT) g.setStroke(1, stroke);
        return g;
    }

    private View.OnTouchListener dragListener() {
        return new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + (int) (e.getRawX() - touchX);
                        lp.y = startY + (int) (e.getRawY() - touchY);
                        try {
                            wm.updateViewLayout(root, lp);
                        } catch (Throwable ignored) {
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        notifyMoved();
                        return true;
                    default:
                        return true;
                }
            }
        };
    }

    private TextView btn(String text, int bgColor, int textSize, int padH, int padV) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(TEXT);
        tv.setTextSize(textSize);
        tv.setGravity(Gravity.CENTER);
        int d = (int) ctx.getResources().getDisplayMetrics().density;
        tv.setPadding(padH * d, padV * d, padH * d, padV * d);
        tv.setMinWidth(26 * d);
        if (bgColor != Color.TRANSPARENT) {
            tv.setBackground(rounded(bgColor, Color.TRANSPARENT, 14 * d));
        }

        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpBtn.leftMargin = 6 * d;
        tv.setLayoutParams(lpBtn);

        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (action == null) return;
                String t = ((TextView) v).getText().toString();
                Log.i(TAG, "click " + t);
                if ("清".equals(t)) action.onClear();
                else if ("停".equals(t)) action.onStop();
                else if ("−".equals(t)) action.onSize(-1);
                else if ("+".equals(t)) action.onSize(1);
                else if ("穿透".equals(t) || "批注".equals(t)) action.onToggleMode();
            }
        });
        return tv;
    }
}
