package com.silentint.silentpen;

import android.graphics.Rect;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * 天语 M1 的厂商硬件笔迹层客户端。
 *
 * M1（MT6765 + E Ink T1000）没有 by_hw_mgr，对应接口是系统服务
 * epadapi，描述符 com.android.server.IEpadApi。笔记本 epadNote
 * 用的就是这套：注册绘制区域、设置笔形/笔宽，再由 T1000 控制器
 * 直接在墨水屏上画笔迹，不经过 Android 合成。
 *
 * 事务码来自 EpadApiImpl / IEpadApi.Stub（见 epadNote 反编译）。
 */
public final class EpadHw {

    private static final String TAG = "SilentPen/EpadHw";

    public static final String SERVICE = "epadapi";
    public static final String DESC = "com.android.server.IEpadApi";

    /** setToolType：0=橡皮，1=笔（epadNote 实测） */
    public static final int TOOL_ERASER = 0;
    public static final int TOOL_PEN = 1;

    private static final int TX_GET_MODE = 3;
    private static final int TX_SET_MODE = 4;
    private static final int TX_AUTO_DRAW = 7;
    private static final int TX_SET_AREA = 13;
    private static final int TX_TOOL_TYPE = 14;
    private static final int TX_DRAW_WIDTH = 15;
    private static final int TX_T1000_VER = 17;
    private static final int TX_ADD_UNWRITE = 19;
    private static final int TX_CLEAR_UNWRITE = 20;
    private static final int TX_PEN_WIDTH_RANGE = 21;
    private static final int TX_ALL_UNWRITE = 33;

    private final IBinder binder;

    private EpadHw(IBinder b) {
        this.binder = b;
    }

    public static EpadHw connect() {
        IBinder b = getService(SERVICE);
        if (b == null) {
            Log.w(TAG, SERVICE + " 不存在");
            return null;
        }
        EpadHw hw = new EpadHw(b);
        if (!hw.alive()) {
            Log.w(TAG, SERVICE + " 已失效");
            return null;
        }
        return hw;
    }

    private static IBinder getService(String name) {
        try {
            Class<?> c = Class.forName("android.os.ServiceManager");
            Method m = c.getMethod("getService", String.class);
            return (IBinder) m.invoke(null, name);
        } catch (Throwable t) {
            Log.w(TAG, "取服务失败 " + name + " : " + t);
            return null;
        }
    }

    public boolean alive() {
        try {
            return binder != null && binder.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------- 封送 ----------

    private Parcel begin() {
        Parcel d = Parcel.obtain();
        d.writeInterfaceToken(DESC);
        return d;
    }

    /** 同步事务：服务端 writeNoException，需要读回应答 */
    private void sync(int code, Parcel data) {
        Parcel reply = Parcel.obtain();
        try {
            binder.transact(code, data, reply, 0);
            reply.readException();
        } catch (Throwable t) {
            Log.w(TAG, "transact " + code + " 失败: " + t);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 单向事务（AIDL 里 transact(..., null, FLAG_ONEWAY)） */
    private void oneway(int code, Parcel data) {
        try {
            binder.transact(code, data, null, 1);
        } catch (Throwable t) {
            Log.w(TAG, "transact " + code + " 失败: " + t);
        } finally {
            data.recycle();
        }
    }

    private Parcel request(int code, Parcel data) {
        Parcel reply = Parcel.obtain();
        try {
            binder.transact(code, data, reply, 0);
            reply.readException();
            return reply;
        } catch (Throwable t) {
            Log.w(TAG, "transact " + code + " 失败: " + t);
            reply.recycle();
            return null;
        } finally {
            data.recycle();
        }
    }

    // ---------- 硬件笔迹层 ----------

    /** 13: 设置绘制区域（逻辑坐标，框架会按屏幕旋转换算） */
    public void setDrawingArea(int l, int t, int r, int b) {
        Parcel d = begin();
        d.writeInt(l);
        d.writeInt(t);
        d.writeInt(r);
        d.writeInt(b);
        sync(TX_SET_AREA, d);
    }

    /** 14: 笔形，1=笔，0=橡皮 */
    public void setToolType(int type) {
        Parcel d = begin();
        d.writeInt(type);
        sync(TX_TOOL_TYPE, d);
    }

    /** 15: 绘制宽度（硬件单位） */
    public void setDrawingWidth(int width) {
        Parcel d = begin();
        d.writeInt(width);
        sync(TX_DRAW_WIDTH, d);
    }

    /** 21: 笔宽范围（压感在 min..max 之间变化），厂家 1..10 */
    public void setPenWidthRange(int min, int max) {
        Parcel d = begin();
        d.writeInt(min);
        d.writeInt(max);
        sync(TX_PEN_WIDTH_RANGE, d);
    }

    /** 19: 增加不绘制区域（例如悬浮工具条），逻辑坐标 */
    public void addUnWriteRect(Rect rect) {
        if (rect == null) return;
        Parcel d = begin();
        d.writeInt(1);
        rect.writeToParcel(d, 0);
        sync(TX_ADD_UNWRITE, d);
    }

    /** 20: 清空不绘制区域 */
    public void clearUnWriteRect() {
        sync(TX_CLEAR_UNWRITE, begin());
    }

    /** 33: 整屏不绘制开关 */
    public boolean setAllRegionUnWrite(boolean enable) {
        Parcel d = begin();
        d.writeInt(enable ? 1 : 0);
        Parcel r = request(TX_ALL_UNWRITE, d);
        if (r == null) return false;
        try {
            return r.readInt() != 0;
        } catch (Throwable t) {
            return false;
        } finally {
            r.recycle();
        }
    }

    /**
     * 7: 硬件自动绘制开关。
     * 开 = T1000 直接画笔迹；关 = 停止并把屏幕刷新回帧缓冲内容，
     * 所以在 M1 上「关」就等于清屏（实机验证）。
     */
    public void setAutoDraw(boolean enable, String pkg) {
        Parcel d = begin();
        d.writeInt(enable ? 1 : 0);
        d.writeString(pkg);
        oneway(TX_AUTO_DRAW, d);
    }

    /** 4: 刷新模式（3=自动绘制/手写，17=GC，248=清空全部绘制区域） */
    public void setRefreshMode(int mode, String pkg) {
        Parcel d = begin();
        d.writeInt(mode);
        d.writeString(pkg);
        oneway(TX_SET_MODE, d);
    }

    public int getCurrentRefreshMode() {
        Parcel r = request(TX_GET_MODE, begin());
        if (r == null) return -1;
        try {
            return r.readInt();
        } catch (Throwable t) {
            return -1;
        } finally {
            r.recycle();
        }
    }

    public String getT1000Version() {
        Parcel r = request(TX_T1000_VER, begin());
        if (r == null) return null;
        try {
            return r.readString();
        } catch (Throwable t) {
            return null;
        } finally {
            r.recycle();
        }
    }

    public int getToolType() {
        Parcel r = request(TX_TOOL_TYPE_QUERY, begin());
        if (r == null) return -1;
        try {
            return r.readInt();
        } catch (Throwable t) {
            return -1;
        } finally {
            r.recycle();
        }
    }

    /** 32 = getToolType 的查询事务码（14 是设置） */
    private static final int TX_TOOL_TYPE_QUERY = 32;
}
