package com.silentint.silentpen;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 参数。
 *
 * 穿透：不拦截触摸，手指照常操作下层应用；抬笔后按设定时间关闭
 *       硬件自动绘制，T1000 随之把笔迹刷掉。
 * 批注：悬浮遮罩接管触摸，硬件笔迹一直保留，点「清」才擦除。
 *
 * 笔宽沿用厂家范围 1..10（epadNote 的 setPenWidthRange）。
 */
public final class PenConfig {

    public static final String PREFS = "pen_overlay_prefs";

    public static final int MODE_PASS = 0;
    public static final int MODE_ANNOTATE = 1;

    public static final int SIZE_MIN = 1;
    public static final int SIZE_MAX = 10;

    public int penSize;
    public int penUpMs;
    public int mode;

    public static PenConfig load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, 0);
        PenConfig c = new PenConfig();
        c.penSize = clamp(sp.getInt("pen_size", 3), SIZE_MIN, SIZE_MAX);
        c.penUpMs = clamp(sp.getInt("pen_up_ms", 1500), 300, 10000);
        c.mode = clamp(sp.getInt("mode", MODE_PASS), 0, 1);
        return c;
    }

    public static void saveInt(Context ctx, String key, int value) {
        ctx.getSharedPreferences(PREFS, 0).edit().putInt(key, value).apply();
    }

    public boolean isAnnotate() {
        return mode == MODE_ANNOTATE;
    }

    public String modeName() {
        return isAnnotate() ? "批注" : "穿透";
    }

    /**
     * 硬件笔宽：压感在「目标笔宽的 30% ~ 100%」之间变化。
     *
     * 厂家默认 1..max，轻压时细到 1，实际写起来太细；
     * 这里把下限抬到目标值的 30%，保证最细处也不至于过细。
     */
    public int widthMin() {
        int min = (int) Math.round(penSize * 0.3);
        return Math.max(SIZE_MIN, Math.min(min, penSize));
    }

    public int widthMax() {
        return Math.max(SIZE_MIN, penSize);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
