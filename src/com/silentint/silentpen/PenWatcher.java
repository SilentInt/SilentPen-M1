package com.silentint.silentpen;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 盯笔的抬落。
 *
 * M1 的笔是 I2C 数字笔 touch_pen 2D1F:007F，节点 /dev/input/event3，
 * arm64 的 input_event 是 24 字节。事件里有：
 *   BTN_TOOL_PEN(0x140) 邻近：笔进入/离开悬停范围
 *   BTN_TOUCH(0x14a)    接触：落笔/抬笔
 * 书写过程中 BTN_TOUCH 会短暂抖动（压力为 0 时抬、再落），
 * 所以抬笔只做定时取消，不立刻清屏。
 *
 * 节点权限 0666；本机 SELinux 为 Permissive 时可直接读。
 * 读不到再走 root（Magisk 授权一次）。
 */
public final class PenWatcher implements Runnable {

    private static final String TAG = "SilentPen/Watcher";
    private static final String DEV = "/dev/input/event3";

    private static final int EV_KEY = 1;
    private static final int BTN_TOOL_PEN = 0x140;   // 与 BTN_DIGI 同码
    private static final int BTN_TOUCH = 0x14a;

    public interface Listener {
        void onPenNear();

        void onPenFar();

        void onTouchDown();

        void onTouchUp();

        void onWatcherReady(String how);

        void onWatcherError(String msg);
    }

    private final Listener listener;

    private volatile boolean running = true;
    private Process proc;
    private Thread thread;
    private String mode = "";

    public PenWatcher(Listener l) {
        this.listener = l;
    }

    public String mode() {
        return mode;
    }

    public void start() {
        thread = new Thread(this, "pen-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (proc != null) {
            try {
                proc.destroy();
            } catch (Throwable ignored) {
            }
            proc = null;
        }
        if (thread != null) thread.interrupt();
    }

    @Override
    public void run() {
        InputStream in = null;
        try {
            File f = new File(DEV);
            if (f.canRead()) {
                in = new FileInputStream(f);
                mode = "direct";
            }
        } catch (Throwable t) {
            Log.i(TAG, "直接打开失败: " + t);
        }

        if (in == null) {
            if (!suAvailable()) {
                listener.onWatcherError("没有 root，读不到笔事件");
                return;
            }
            try {
                proc = new ProcessBuilder("su", "-c", "dd if=" + DEV + " bs=24 2>/dev/null")
                        .redirectErrorStream(true).start();
                in = proc.getInputStream();
                mode = "su";
            } catch (Throwable t) {
                listener.onWatcherError("无法打开笔设备");
                return;
            }
        }

        listener.onWatcherReady(mode);

        byte[] buf = new byte[24];
        int filled = 0;
        boolean near = false;
        boolean down = false;
        try {
            while (running) {
                int n = in.read(buf, filled, 24 - filled);
                if (n < 0) break;
                filled += n;
                if (filled < 24) continue;
                filled = 0;

                if (u16(buf, 16) != EV_KEY) continue;
                int code = u16(buf, 18);
                int value = s32(buf, 20);

                if (code == BTN_TOOL_PEN) {
                    boolean now = value != 0;
                    if (now == near) continue;
                    near = now;
                    if (now) listener.onPenNear();
                    else listener.onPenFar();
                } else if (code == BTN_TOUCH) {
                    boolean now = value != 0;
                    if (now == down) continue;
                    down = now;
                    if (now) listener.onTouchDown();
                    else listener.onTouchUp();
                }
            }
            if (running) listener.onWatcherError("笔事件流中断");
        } catch (Throwable t) {
            if (running) listener.onWatcherError("笔事件读取中断");
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean suAvailable() {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            if (!p.waitFor(8, TimeUnit.SECONDS)) {
                Log.w(TAG, "root 授权超时");
                return false;
            }
            byte[] buf = new byte[256];
            int n = p.getInputStream().read(buf);
            String s = n > 0 ? new String(buf, 0, n) : "";
            Log.i(TAG, "root 探测: " + s.trim());
            return s.contains("uid=0");
        } catch (Throwable t) {
            return false;
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static int s32(byte[] b, int off) {
        return (b[off] & 0xff)
                | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16)
                | ((b[off + 3] & 0xff) << 24);
    }
}
