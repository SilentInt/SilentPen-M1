package com.silentint.silentpen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

/**
 * 全局笔迹服务（天语 M1 / T1000）。
 *
 * M1 与博越不同：T1000 的自动绘制不绑定任何应用窗口，只要
 *   epadapi.setDrawingArea(...) 注册区域
 *   epadapi.setT1000AutoDrawEnable(true, pkg)
 * 笔在区域内落下，墨水屏控制器就直接出墨；关闭自动绘制时
 * 控制器会把该区域刷回帧缓冲内容，等于清屏。
 *
 * 所以这里不需要常驻透明遮罩：
 *   穿透 —— 不拦截触摸，手指照常；抬笔 penUpMs 后关闭自动绘制，墨迹消失
 *   批注 —— 自动绘制保持开启，墨迹一直保留，点「清」才擦除
 */
public class PenOverlayService extends Service implements PenWatcher.Listener {

    private static final String TAG = "SilentPen/Service";

    public static final String ACTION_START = "com.silentint.silentpen.START";
    public static final String ACTION_STOP = "com.silentint.silentpen.STOP";
    public static final String ACTION_CLEAR = "com.silentint.silentpen.CLEAR";
    public static final String ACTION_TOGGLE_MODE = "com.silentint.silentpen.TOGGLE_MODE";

    public static volatile boolean running = false;
    public static volatile String status = "未启动";
    public static volatile String penChannel = "";

    private PenConfig cfg;
    private EpadHw hw;
    private InkOverlay ink;
    private FloatingBar bar;
    private PenWatcher watcher;
    private Handler handler;
    private WindowManager wm;
    private String pkg;

    private int screenW, screenH;
    private int lastMode = -1;
    private int rotation = -1;

    private volatile boolean inkOn = false;
    private volatile boolean screenOff = false;
    private long lastPenAt = 0;

    private BroadcastReceiver screenReceiver;

    private final Runnable clearTask = new Runnable() {
        @Override
        public void run() {
            disableInk();
        }
    };

    /** 批注模式：抬笔后延迟关掉硬件自动绘制，让软件笔迹先合成进帧缓冲 */
    private final Runnable hwOffTask = new Runnable() {
        @Override
        public void run() {
            if (cfg != null && cfg.isAnnotate()) disableInk();
        }
    };

    /**
     * 看门狗：
     *  - 工具条移动后刷新不绘制区域
     *  - 批注模式下自动绘制被别人关掉时重新接管
     *  - 穿透模式下笔事件丢失/漏掉抬笔时兜底清屏
     */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                if (screenOff) {
                    if (inkOn) disableInk();
                } else if (cfg != null && cfg.isAnnotate()) {
                    // 批注不再常开硬件层：空闲时关掉，避免工具条等小面积 UI 不刷新
                    if (inkOn && SystemClock.uptimeMillis() - lastPenAt > 1200) disableInk();
                } else if (inkOn && SystemClock.uptimeMillis() - lastPenAt > cfg.penUpMs + 1000) {
                    disableInk();
                }
                updateUnWriteHole();
            } catch (Throwable t) {
                Log.w(TAG, "watchdog: " + t);
            }
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        pkg = getPackageName();
        startForeground(1, buildNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_START.equals(action)) {
            startOverlay();
        } else if (ACTION_STOP.equals(action)) {
            stopOverlay();
            stopSelf();
        } else if (ACTION_CLEAR.equals(action)) {
            clearInk();
        } else if (ACTION_TOGGLE_MODE.equals(action)) {
            toggleMode();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopOverlay();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- 启停 ----------

    private void startOverlay() {
        if (running) {
            applyConfig();
            return;
        }
        cfg = PenConfig.load(this);
        lastMode = cfg.mode;

        hw = EpadHw.connect();
        if (hw == null) {
            status = "找不到 epadapi（T1000 笔迹服务），硬件笔迹不可用";
            Log.e(TAG, status);
            return;
        }

        refreshScreenMetrics();
        registerScreenReceiver();
        registerDrawingArea();
        applyHwParams();
        createInk();

        watcher = new PenWatcher(this);
        watcher.start();

        if (bar == null) {
            bar = new FloatingBar(this);
            bar.setOnAction(new FloatingBar.OnAction() {
                @Override
                public void onClear() {
                    clearInk();
                }

                @Override
                public void onStop() {
                    stopService(new Intent(PenOverlayService.this, PenOverlayService.class));
                }

                @Override
                public void onSize(int delta) {
                    PenConfig c = PenConfig.load(PenOverlayService.this);
                    int v = Math.max(PenConfig.SIZE_MIN,
                            Math.min(PenConfig.SIZE_MAX, c.penSize + delta));
                    PenConfig.saveInt(PenOverlayService.this, "pen_size", v);
                    applyConfig();
                }

                @Override
                public void onToggleMode() {
                    toggleMode();
                }

                @Override
                public void onMoved() {
                    updateUnWriteHole();
                }
            });
        }
        bar.show();

        running = true;
        if (ink != null) {
            ink.setPenSize(cfg.penSize);
            ink.setActive(cfg.isAnnotate());
        }
        refreshStatusText();
        handler.postDelayed(watchdog, 1200);
        Log.i(TAG, status);
    }

    private void toggleMode() {
        PenConfig c = PenConfig.load(this);
        PenConfig.saveInt(this, "mode",
                c.mode == PenConfig.MODE_PASS ? PenConfig.MODE_ANNOTATE : PenConfig.MODE_PASS);
        applyConfig();
    }

    /** 批注用软件笔迹层；先于工具条添加，保证工具条在它上面 */
    private void createInk() {
        if (ink != null) return;
        ink = new InkOverlay(this, screenW, screenH);
        ink.setPenSize(cfg == null ? 3 : cfg.penSize);
        ink.setListener(new InkOverlay.Listener() {
            @Override
            public void onStrokeStart() {
                lastPenAt = SystemClock.uptimeMillis();
                handler.removeCallbacks(hwOffTask);
                if (!inkOn) enableInk();
            }

            @Override
            public void onStrokeEnd() {
                lastPenAt = SystemClock.uptimeMillis();
                scheduleHwOff(450);
            }
        });
        ink.attach();
    }

    private void scheduleHwOff(int ms) {
        handler.removeCallbacks(hwOffTask);
        if (cfg != null && cfg.isAnnotate()) handler.postDelayed(hwOffTask, ms);
    }

    private void applyConfig() {
        handler.removeCallbacks(clearTask);
        handler.removeCallbacks(hwOffTask);
        cfg = PenConfig.load(this);
        if (hw == null) hw = EpadHw.connect();
        if (hw == null) return;

        // 穿透 / 批注切换时清屏：清掉软件层笔迹，关闭硬件自动绘制
        if (lastMode != cfg.mode) {
            if (ink != null) ink.clear();
            disableInk();
            lastMode = cfg.mode;
        }

        applyHwParams();
        if (ink != null) {
            ink.setPenSize(cfg.penSize);
            ink.setActive(cfg.isAnnotate());
        }
        if (!cfg.isAnnotate()) {
            // 切回穿透：清掉硬件残留
            disableInk();
        } else if (inkOn && SystemClock.uptimeMillis() - lastPenAt > 1500) {
            // 批注：空闲时硬件层保持关闭，软件层负责保留墨迹
            disableInk();
        }
        refreshStatusText();
        if (bar != null) bar.refresh();
        Log.i(TAG, status);
    }

    private void refreshStatusText() {
        status = "运行中 · " + cfg.modeName() + " · 笔宽" + cfg.penSize
                + (cfg.isAnnotate() ? " · 墨迹保留(软件层)" : " · 抬笔" + fmtMs(cfg.penUpMs) + "清屏")
                + (penChannel.length() > 0 ? " · 笔事件:" + penChannel : "");
    }

    private void stopOverlay() {
        handler.removeCallbacks(clearTask);
        handler.removeCallbacks(hwOffTask);
        handler.removeCallbacks(watchdog);
        if (watcher != null) {
            watcher.stop();
            watcher = null;
        }
        if (ink != null) {
            ink.detach();
            ink = null;
        }
        if (hw != null) {
            hw.setAutoDraw(false, pkg);
            inkOn = false;
            hw.clearUnWriteRect();
            // 248: 清掉本服务注册的绘制区域，恢复原厂状态
            hw.setRefreshMode(248, pkg);
            hw = null;
        }
        if (bar != null) {
            bar.hide();
            bar = null;
        }
        unregisterScreenReceiver();
        running = false;
        penChannel = "";
        status = "已停止";
    }

    // ---------- 屏幕尺寸 / 旋转 ----------

    private void refreshScreenMetrics() {
        Display d = wm.getDefaultDisplay();
        Point real = new Point();
        d.getRealSize(real);
        rotation = d.getRotation();
        // getRealSize 已按当前旋转返回，逻辑坐标与 DisplayManagerService 一致
        screenW = real.x;
        screenH = real.y;
        Log.i(TAG, "screen " + screenW + "x" + screenH + " rotation=" + rotation
                + " real=" + real.x + "x" + real.y);
    }

    private void registerDrawingArea() {
        if (hw == null) return;
        hw.setDrawingArea(0, 0, screenW, screenH);
        updateUnWriteHole();
    }

    /** 工具条区域不绘制笔迹（避免墨迹盖住按钮） */
    private void updateUnWriteHole() {
        if (hw == null) return;
        hw.clearUnWriteRect();
        Rect r = bar == null ? null : bar.getBounds();
        if (r != null && !r.isEmpty()) hw.addUnWriteRect(r);
    }

    private void onScreenSizeChanged() {
        int oldW = screenW, oldH = screenH;
        int oldRot = rotation;
        refreshScreenMetrics();
        if (screenW != oldW || screenH != oldH || rotation != oldRot) {
            boolean wasOn = inkOn;
            boolean wasAnnotate = cfg != null && cfg.isAnnotate();
            // 清空旧区域后按新尺寸重新注册（旋转后逻辑坐标会变）
            if (hw != null) hw.setRefreshMode(248, pkg);
            inkOn = false;
            if (ink != null) {
                ink.detach();
                ink = null;
            }
            registerDrawingArea();
            applyHwParams();
            createInk();
            if (bar != null) {
                // 重新添加工具条，保证它仍在新的软件笔迹层之上
                bar.hide();
                bar.show();
            }
            if (ink != null) {
                ink.setPenSize(cfg == null ? 3 : cfg.penSize);
                ink.setActive(wasAnnotate);
            }
            if (wasOn) enableInk();
        }
    }

    private void registerScreenReceiver() {
        if (screenReceiver != null) return;
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String a = intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                    screenOff = true;
                    disableInk();
                } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                    screenOff = false;
                    if (ink != null) ink.invalidateAll();
                } else if (Intent.ACTION_CONFIGURATION_CHANGED.equals(a)) {
                    onScreenSizeChanged();
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        registerReceiver(screenReceiver, f);
    }

    private void unregisterScreenReceiver() {
        if (screenReceiver == null) return;
        try {
            unregisterReceiver(screenReceiver);
        } catch (Throwable ignored) {
        }
        screenReceiver = null;
    }

    // ---------- 硬件笔迹层 ----------

    private void applyHwParams() {
        if (hw == null) return;
        hw.setToolType(EpadHw.TOOL_PEN);
        hw.setPenWidthRange(cfg.widthMin(), cfg.widthMax());
    }

    private void enableInk() {
        if (!running || hw == null || screenOff) return;
        hw.setToolType(EpadHw.TOOL_PEN);
        hw.setPenWidthRange(cfg.widthMin(), cfg.widthMax());
        hw.setAutoDraw(true, pkg);
        inkOn = true;
        lastPenAt = SystemClock.uptimeMillis();
        Log.i(TAG, "ink on (" + cfg.penSize + ")");
    }

    private void disableInk() {
        if (hw == null) return;
        hw.setAutoDraw(false, pkg);
        inkOn = false;
        Log.i(TAG, "ink off");
    }

    /** 手动清屏：批注清软件层，穿透关掉硬件自动绘制 */
    private void clearInk() {
        handler.removeCallbacks(clearTask);
        handler.removeCallbacks(hwOffTask);
        if (cfg != null && cfg.isAnnotate() && ink != null) ink.clear();
        disableInk();
    }

    private void scheduleClear() {
        handler.removeCallbacks(clearTask);
        if (cfg == null || cfg.isAnnotate()) return;
        handler.postDelayed(clearTask, cfg.penUpMs);
    }

    // ---------- 笔事件 ----------

    @Override
    public void onPenNear() {
        lastPenAt = SystemClock.uptimeMillis();
        handler.removeCallbacks(clearTask);
        handler.removeCallbacks(hwOffTask);
        if (!inkOn) handler.post(new Runnable() {
            @Override
            public void run() {
                enableInk();
            }
        });
    }

    @Override
    public void onPenFar() {
        lastPenAt = SystemClock.uptimeMillis();
        if (cfg == null) return;
        if (cfg.isAnnotate()) scheduleHwOff(350);
        else scheduleClear();
    }

    @Override
    public void onTouchDown() {
        lastPenAt = SystemClock.uptimeMillis();
        handler.removeCallbacks(clearTask);
        handler.removeCallbacks(hwOffTask);
        if (!inkOn) handler.post(new Runnable() {
            @Override
            public void run() {
                enableInk();
            }
        });
    }

    @Override
    public void onTouchUp() {
        lastPenAt = SystemClock.uptimeMillis();
        if (cfg == null) return;
        if (cfg.isAnnotate()) scheduleHwOff(450);
        else scheduleClear();
    }

    @Override
    public void onWatcherReady(String how) {
        penChannel = how;
        Log.i(TAG, "笔事件通道：" + how);
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (running) refreshStatusText();
            }
        });
    }

    @Override
    public void onWatcherError(String msg) {
        Log.w(TAG, msg);
        handler.post(new Runnable() {
            @Override
            public void run() {
                penChannel = "";
                if (running) {
                    status = "运行中 · " + cfg.modeName() + " · 读不到笔事件：" + msg
                            + "（可点「申请 root 权限」）";
                    if (!cfg.isAnnotate()) disableInk();
                }
            }
        });
    }

    private static String fmtMs(int ms) {
        return ms < 1000 ? ms + "ms" : String.format("%.1fs", ms / 1000f);
    }

    // ---------- 通知 ----------

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    "pen", "SilentPen-M1", NotificationManager.IMPORTANCE_LOW));
        }

        Intent stop = new Intent(this, PenOverlayService.class).setAction(ACTION_STOP);
        PendingIntent piStop = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT);

        Intent clear = new Intent(this, CmdReceiver.class).setAction(ACTION_CLEAR);
        PendingIntent piClear = PendingIntent.getBroadcast(this, 2, clear, PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "pen")
                : new Notification.Builder(this);
        return b.setContentTitle("SilentPen-M1")
                .setContentText("SilentInt 出品 · T1000 全局笔迹运行中")
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "清屏", piClear)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", piStop)
                .build();
    }
}
