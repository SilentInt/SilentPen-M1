package com.silentint.silentpen;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

public class MainActivity extends Activity {

    private static final int REQ_OVERLAY = 1001;

    private PenConfig cfg;
    private TextView status;
    private TextView btnToggle;
    private TextView sizeValue;
    private TextView modeValue;
    private TextView penUpValue;
    private TextView probe;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = PenConfig.load(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int d = (int) getResources().getDisplayMetrics().density;
        root.setPadding(12 * d, 12 * d, 12 * d, 12 * d);
        root.setBackgroundColor(Color.WHITE);
        scroll.addView(root);
        setContentView(scroll);

        root.addView(title("SilentPen-M1"));
        root.addView(credit("SilentInt 出品 · 天语 M1 全局笔迹（E Ink T1000）"));
        root.addView(note("调用厂商 epadapi 服务，笔迹由 T1000 墨水屏控制器直接绘制，"
                + "不经过 Android 合成；任何界面都能用笔书写。手指操作不受影响。"));

        status = note("");
        root.addView(status);

        btnToggle = bigButton("启动", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle();
            }
        });
        root.addView(btnToggle);

        root.addView(section("笔迹参数"));
        sizeValue = value(String.valueOf(cfg.penSize));
        root.addView(stepper("笔宽", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changeSize(-1);
            }
        }, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changeSize(1);
            }
        }, sizeValue));

        modeValue = value(cfg.modeName());
        root.addView(cycleRow("模式", modeValue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cfg.mode = cfg.mode == PenConfig.MODE_PASS
                        ? PenConfig.MODE_ANNOTATE : PenConfig.MODE_PASS;
                PenConfig.saveInt(MainActivity.this, "mode", cfg.mode);
                modeValue.setText(cfg.modeName());
                applyLive();
            }
        }));
        root.addView(note("穿透：手指照常操作下层，抬笔后按设定时间自动擦除。\n"
                + "批注：笔迹绘制在常驻覆盖层并保留，切换模式或点「清」时清屏。"));

        root.addView(section("清屏"));
        penUpValue = value(fmtMs(cfg.penUpMs));
        root.addView(stepper("抬笔清屏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changePenUp(-500);
            }
        }, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changePenUp(500);
            }
        }, penUpValue));
        root.addView(note("抬笔后等这么久，关闭硬件自动绘制，T1000 随之把笔迹刷掉。"));

        root.addView(section("操作"));
        root.addView(bigButton("清屏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(PenOverlayService.ACTION_CLEAR);
            }
        }));

        root.addView(bigButton("悬浮窗权限", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestOverlay();
            }
        }));

        root.addView(bigButton("申请 root 权限", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestRoot();
            }
        }));
        root.addView(note("本机 /dev/input/event3 权限 0666，SELinux 为 Permissive 时可直接读；"
                + "读不到时点这里给 Magisk 授权。没有笔事件就无法判断抬笔。"));

        root.addView(bigButton("硬件笔迹自检", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hwTest();
            }
        }));
        root.addView(note("不启动服务，直接开 8 秒硬件笔迹，用来确认 T1000 通道。请先在服务停止状态使用。"));

        root.addView(bigButton("自检", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                probe();
            }
        }));

        probe = note("");
        root.addView(probe);

        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        cfg = PenConfig.load(this);
        updateValues();
        handler.post(tick);
        if (!PenOverlayService.running && Settings.canDrawOverlays(this)) {
            send(PenOverlayService.ACTION_START);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY) {
            probe.setText(Settings.canDrawOverlays(this) ? "悬浮窗权限：已授予" : "悬浮窗权限：未授予");
        }
    }

    // ---------- 行为 ----------

    private void toggle() {
        if (PenOverlayService.running) {
            send(PenOverlayService.ACTION_STOP);
        } else {
            if (!Settings.canDrawOverlays(this)) requestOverlay();
            send(PenOverlayService.ACTION_START);
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshStatus();
            }
        }, 400);
    }

    private void send(String action) {
        Intent i = new Intent(this, PenOverlayService.class);
        i.setAction(action);
        startService(i);
    }

    private void applyLive() {
        if (PenOverlayService.running) send(PenOverlayService.ACTION_START);
    }

    private void changeSize(int delta) {
        cfg.penSize = Math.max(PenConfig.SIZE_MIN,
                Math.min(PenConfig.SIZE_MAX, cfg.penSize + delta));
        PenConfig.saveInt(this, "pen_size", cfg.penSize);
        sizeValue.setText(String.valueOf(cfg.penSize));
        applyLive();
    }

    private void changePenUp(int delta) {
        cfg.penUpMs = Math.max(300, Math.min(10000, cfg.penUpMs + delta));
        PenConfig.saveInt(this, "pen_up_ms", cfg.penUpMs);
        penUpValue.setText(fmtMs(cfg.penUpMs));
        applyLive();
    }

    private void requestOverlay() {
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
        } catch (Throwable t) {
            probe.setText("无法打开悬浮窗权限页面：" + t);
        }
    }

    private void requestRoot() {
        probe.setText("正在请求 root…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String result;
                try {
                    Process p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
                    java.io.InputStream in = p.getInputStream();
                    byte[] buf = new byte[256];
                    int n = in.read(buf);
                    String out = n > 0 ? new String(buf, 0, n) : "";
                    p.waitFor();
                    result = out.contains("uid=0") ? "root 已授权，重启服务后即可读取笔事件"
                            : "root 未授权：" + out.trim();
                } catch (Throwable t) {
                    result = "root 请求失败：" + t;
                }
                final String msg = result;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        probe.setText(msg);
                    }
                });
            }
        }).start();
    }

    /** 不开服务，直接验证 T1000 硬件笔迹通道 */
    private void hwTest() {
        if (PenOverlayService.running) {
            probe.setText("服务正在运行，请先停止再自检。");
            return;
        }
        final EpadHw hw = EpadHw.connect();
        if (hw == null) {
            probe.setText("epadapi：未找到，硬件笔迹层不可用");
            return;
        }
        Display d = getWindowManager().getDefaultDisplay();
        Point p = new Point();
        d.getRealSize(p);
        hw.setDrawingArea(0, 0, p.x, p.y);
        hw.setToolType(EpadHw.TOOL_PEN);
        hw.setPenWidthRange(cfg.widthMin(), cfg.widthMax());
        hw.setAutoDraw(true, getPackageName());
        probe.setText("硬件笔迹已开启 8 秒（屏幕 " + p.x + "x" + p.y + "），请用笔书写…");
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                hw.setAutoDraw(false, getPackageName());
                hw.setRefreshMode(248, getPackageName());
                probe.setText("测试结束，笔迹已清除。");
            }
        }, 8000);
    }

    private void probe() {
        StringBuilder sb = new StringBuilder();
        EpadHw hw = EpadHw.connect();
        if (hw == null) {
            sb.append("epadapi：未找到，硬件笔迹层不可用");
        } else {
            sb.append("epadapi：已连接\n");
            String ver = hw.getT1000Version();
            sb.append("T1000 版本：").append(ver == null ? "未知" : ver).append('\n');
            sb.append("刷新模式：").append(hw.getCurrentRefreshMode()).append('\n');
            sb.append("笔形：").append(hw.getToolType()).append('\n');
        }
        Display d = getWindowManager().getDefaultDisplay();
        Point p = new Point();
        d.getRealSize(p);
        sb.append("显示：").append(p.x).append('x').append(p.y)
                .append(" · rotation=").append(d.getRotation()).append('\n');
        File f = new File("/dev/input/event3");
        sb.append("笔事件通道：")
                .append(PenOverlayService.penChannel.length() == 0 ? "未连接" : PenOverlayService.penChannel)
                .append('\n');
        sb.append("event3 可直接读：").append(f.canRead()).append('\n');
        sb.append("悬浮窗权限：").append(Settings.canDrawOverlays(this));
        probe.setText(sb.toString());
    }

    private void refreshStatus() {
        status.setText(PenOverlayService.status);
        btnToggle.setText(PenOverlayService.running ? "停止" : "启动");
    }

    private void updateValues() {
        sizeValue.setText(String.valueOf(cfg.penSize));
        modeValue.setText(cfg.modeName());
        penUpValue.setText(fmtMs(cfg.penUpMs));
    }

    private static String fmtMs(int ms) {
        return ms < 1000 ? ms + "ms" : String.format("%.1fs", ms / 1000f);
    }

    // ---------- 界面小工具 ----------

    private TextView title(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(26);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.BLACK);
        tv.setPadding(0, 0, 0, 8);
        return tv;
    }

    private TextView credit(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(14);
        tv.setTextColor(Color.DKGRAY);
        tv.setPadding(0, 0, 0, 12);
        return tv;
    }

    private TextView section(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.DKGRAY);
        tv.setPadding(0, 20, 0, 6);
        return tv;
    }

    private TextView note(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(16);
        tv.setTextColor(Color.BLACK);
        tv.setPadding(0, 4, 0, 8);
        tv.setLineSpacing(6, 1f);
        return tv;
    }

    private TextView value(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(20);
        tv.setTextColor(Color.BLACK);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(120);
        tv.setPadding(8, 8, 8, 8);
        return tv;
    }

    private TextView bigButton(String s, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(20);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.WHITE);
        tv.setBackgroundColor(Color.BLACK);
        int d = (int) getResources().getDisplayMetrics().density;
        tv.setPadding(0, 16 * d, 0, 16 * d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 8 * d;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(l);
        return tv;
    }

    private View stepper(String label, View.OnClickListener minus, View.OnClickListener plus, TextView valueView) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 10, 0, 10);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(20);
        l.setTextColor(Color.BLACK);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(l);

        row.addView(smallButton("−", minus));
        row.addView(valueView);
        row.addView(smallButton("+", plus));
        return row;
    }

    private View cycleRow(String label, TextView valueView, View.OnClickListener onTap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 10, 0, 10);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(20);
        l.setTextColor(Color.BLACK);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(l);

        valueView.setOnClickListener(onTap);
        row.addView(valueView);
        return row;
    }

    private TextView smallButton(String s, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(22);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Color.WHITE);
        tv.setBackgroundColor(Color.DKGRAY);
        int d = (int) getResources().getDisplayMetrics().density;
        tv.setPadding(20 * d, 8 * d, 20 * d, 8 * d);
        tv.setOnClickListener(l);
        return tv;
    }
}
