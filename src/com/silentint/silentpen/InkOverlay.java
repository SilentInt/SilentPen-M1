package com.silentint.silentpen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * 批注用的软件笔迹层。
 *
 * 一张全屏透明悬浮窗，内部维护一张 ARGB 位图；笔的 MotionEvent
 * （M1 输入层已把 touch_pen 映射成屏幕坐标，压力 0..1）逐段画进
 * 位图，只刷新笔迹附近的脏区。
 *
 * 窗口在工具条之前添加，所以工具条始终在它上面；批注模式下窗口
 * 可触摸（接管笔和手指），穿透模式下隐藏且不可触摸。
 */
public final class InkOverlay {

    private static final String TAG = "SilentPen/Ink";

    public interface Listener {
        void onStrokeStart();

        void onStrokeEnd();
    }

    private final Context ctx;
    private final WindowManager wm;
    private final int width;
    private final int height;
    private final Bitmap bitmap;
    private final Canvas canvas;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final View view;
    private final WindowManager.LayoutParams lp;

    private Listener listener;
    private boolean attached;
    private boolean touchable;
    private int penSize = 3;

    private boolean stroking;
    private float lastX, lastY;
    private int lastTool = -1;

    public InkOverlay(Context ctx, int width, int height) {
        this.ctx = ctx;
        this.width = width;
        this.height = height;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);

        this.bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        this.canvas = new Canvas(bitmap);
        paint.setColor(Color.BLACK);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);

        view = new View(ctx) {
            @Override
            protected void onDraw(Canvas c) {
                super.onDraw(c);
                c.drawBitmap(bitmap, 0, 0, null);
            }

            @Override
            public boolean onTouchEvent(MotionEvent e) {
                return handleTouch(e);
            }
        };
        view.setBackgroundColor(Color.TRANSPARENT);

        lp = new WindowManager.LayoutParams(
                width, height,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setPenSize(int size) {
        this.penSize = Math.max(1, size);
    }

    /** 必须在工具条窗口之前调用，保证批注层在工具条下面 */
    public void attach() {
        if (attached) return;
        try {
            wm.addView(view, lp);
            attached = true;
        } catch (Throwable t) {
            Log.w(TAG, "attach 失败: " + t);
        }
        view.setVisibility(View.GONE);
    }

    public void detach() {
        if (!attached) return;
        try {
            wm.removeView(view);
        } catch (Throwable ignored) {
        }
        attached = false;
        touchable = false;
    }

    public boolean isAttached() {
        return attached;
    }

    public void setActive(boolean active) {
        if (!attached) return;
        if (active) {
            view.setVisibility(View.VISIBLE);
            setTouchable(true);
        } else {
            setTouchable(false);
            view.setVisibility(View.GONE);
            stroking = false;
            lastTool = -1;
        }
    }

    public void setTouchable(boolean t) {
        if (!attached || touchable == t) return;
        touchable = t;
        if (t) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try {
            wm.updateViewLayout(view, lp);
        } catch (Throwable th) {
            Log.w(TAG, "updateViewLayout 失败: " + th);
        }
    }

    public void clear() {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        view.invalidate();
        stroking = false;
    }

    public void invalidateAll() {
        view.invalidate();
    }

    // ---------- 触摸 ----------

    private boolean handleTouch(MotionEvent e) {
        int action = e.getActionMasked();
        int tool = e.getToolType(0);
        float x = e.getX();
        float y = e.getY();
        float pressure = e.getPressure(0);

        if (lastTool != tool) {
            lastTool = tool;
            Log.i(TAG, "toolType=" + tool);
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                stroking = true;
                lastX = x;
                lastY = y;
                drawDot(x, y, pressure);
                if (listener != null) listener.onStrokeStart();
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!stroking) return true;
                int n = e.getHistorySize();
                for (int i = 0; i < n; i++) {
                    float hx = e.getHistoricalX(0, i);
                    float hy = e.getHistoricalY(0, i);
                    float hp = e.getHistoricalPressure(0, i);
                    drawSegment(lastX, lastY, hx, hy, hp);
                    lastX = hx;
                    lastY = hy;
                }
                drawSegment(lastX, lastY, x, y, pressure);
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (stroking) {
                    drawSegment(lastX, lastY, x, y, pressure);
                    stroking = false;
                    if (listener != null) listener.onStrokeEnd();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                stroking = false;
                if (listener != null) listener.onStrokeEnd();
                return true;
            default:
                return true;
        }
    }

    private void drawDot(float x, float y, float p) {
        float r = strokeWidth(p) / 2f;
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(x, y, Math.max(0.6f, r), paint);
        paint.setStyle(Paint.Style.STROKE);
        invalidateAround(x, y, r + 2);
    }

    private void drawSegment(float x0, float y0, float x1, float y1, float p) {
        if (x0 == x1 && y0 == y1) return;
        float w = strokeWidth(p);
        paint.setStrokeWidth(w);
        canvas.drawLine(x0, y0, x1, y1, paint);
        invalidateAround(Math.min(x0, x1), Math.min(y0, y1),
                Math.abs(x1 - x0), Math.abs(y1 - y0), w / 2f + 2);
    }

    /**
     * 与硬件层统一：T1000 的笔宽单位约等于 1 像素（260dpi 下 0.1mm），
     * 所以软件笔迹的最大宽度直接用 penSize 像素，压感下限 30%。
     * 之前用 2 倍宽度，抬笔后软件层明显比硬件预览粗。
     */
    private float strokeWidth(float pressure) {
        float max = penSize;
        float min = Math.max(1f, max * 0.3f);
        float p = Math.max(0f, Math.min(1f, pressure));
        return min + (max - min) * p;
    }

    private void invalidateAround(float cx, float cy, float r) {
        view.invalidate((int) (cx - r), (int) (cy - r), (int) (cx + r) + 1, (int) (cy + r) + 1);
    }

    private void invalidateAround(float x, float y, float dx, float dy, float r) {
        view.invalidate((int) (x - r), (int) (y - r),
                (int) (x + dx + r) + 1, (int) (y + dy + r) + 1);
    }
}
