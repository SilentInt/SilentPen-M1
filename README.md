# SilentPen-M1

把 [SilentPenOverlay](https://github.com/SilentInt/SilentPenOverlay) 适配到 **天语 M1** 的全局笔迹应用。

硬件相关部分全部换成 M1 实测接口，不再兼容博越的 `by_hw_mgr`。

## 设备

- TIANYU M1（MT6765 / MT8768），Android 9
- 墨水屏 1404×1872（逻辑坐标），260 dpi，E Ink T1000 控制器
- 主动笔 `touch_pen 2D1F:007F`：I2C 数字笔，压力 0–4095，X 0–20967 / Y 0–15725

## 硬件接口对照

| 原项目（博越） | M1 |
|---|---|
| `by_hw_mgr` / `IFastDrawInterface` | `epadapi` / `com.android.server.IEpadApi` |
| 打开硬件绘制 | `setT1000AutoDrawEnable(true, pkg)`（事务 7） |
| 关闭硬件绘制 | `setT1000AutoDrawEnable(false, pkg)`（事务 7） |
| 绘制区域 | `setDrawingArea(l,t,r,b)`（事务 13） |
| 笔形 | `setToolType(1=笔, 0=橡皮)`（事务 14） |
| 笔宽 | `setPenWidthRange(min,max)`（事务 21），厂家范围 1–10 |
| 不绘制区域 | `addUnWriteRect` / `clearUnWriteRect`（事务 19/20） |
| 笔事件 | `/dev/input/event3`，`BTN_TOOL_PEN`(0x140) 邻近、`BTN_TOUCH`(0x14a) 接触，24 字节事件 |

实测结论：

1. 关闭自动绘制时，T1000 会把绘制区域刷回帧缓冲，墨迹立即消失——所以「关」就是清屏。
2. 自动绘制**常开**时 T1000 由应用接管，小面积 UI 更新（比如工具条文字）不会及时刷到面板；厂商笔记应用也只在书写期间打开自动绘制。
3. Android 输入层把 `touch_pen` 识别为 **direct touchScreen**，MotionEvent 坐标已是屏幕坐标（X 0–1403、Y 0–1871），压力 0–1，因此软件笔迹直接用 MotionEvent，无需再标定。

## 两种模式

- **穿透**：不拦截触摸。笔靠近时打开硬件自动绘制；抬笔 `penUpMs` 后关闭并清屏。手指始终操作下层应用。
- **批注**：全屏透明软件笔迹层（`InkOverlay`）接管触摸，MotionEvent 直接画进位图并保留。硬件自动绘制只做书写预览（笔靠近开、抬笔 450ms 后关），保证工具条等 UI 正常刷新。点「清」或切换模式会清掉软件层。
- **工具条**：普通悬浮窗，添加在软件笔迹层之后，因此在其上方；工具条范围通过 `addUnWriteRect` 从硬件绘制区挖掉，避免墨迹盖住按钮。

## 笔宽

- 硬件：压感范围 = 目标笔宽的 **30%–100%**（厂家默认 1..max，轻压太细）。
- 软件：最大宽度取 `penSize` 像素（T1000 笔宽单位约为 1 像素），同样 30% 下限，与硬件预览保持一致；不一致时可调 `InkOverlay.strokeWidth()`。

## 构建

```bash
./build.sh
```

`aapt2 + javac + d8 + zipalign + apksigner`，无需 Gradle。依赖 JDK 8+、Android SDK（build-tools / platforms/android-34）、python3。

可用 `ANDROID_SDK_ROOT` / `BUILD_TOOLS` / `ANDROID_JAR` 覆盖路径。产物 `SilentPen-M1.apk`，用本地 `keystore.jks` 签名（首次构建自动生成）。

## 安装

```bash
adb install -r SilentPen-M1.apk
adb shell appops set com.silentint.silentpen SYSTEM_ALERT_WINDOW allow
```

打开应用后服务自动启动。抬笔检测读 `/dev/input/event3`：本机节点 0666 且 SELinux 为 Permissive 时可直接读；否则点「申请 root 权限」由 Magisk 授权，watcher 改用 `su -c dd`。

## 已知限制

- 只实现黑色笔；橡皮、颜色未做。
- 批注模式是软件笔迹，延迟高于硬件层。
- 穿透模式依赖笔事件通道，读不到就无法判断抬笔。
- 工具条是 `APPLICATION_OVERLAY`；系统级悬浮窗（如本机 EInkBar 的 `TYPE_SYSTEM_ERROR` 快捷面板）展开时可能盖住它。
- 旋转屏幕会重建软件层并重新注册绘制区域。

## 目录

```
AndroidManifest.xml
build.sh
src/com/silentint/silentpen/
  EpadHw.java             epadapi / T1000 硬件笔迹层客户端
  PenWatcher.java         /dev/input/event3 抬落笔检测
  InkOverlay.java         批注模式的软件笔迹层
  PenOverlayService.java  前台服务 / 模式与清屏逻辑
  FloatingBar.java        悬浮工具条
  PenConfig.java          参数
  MainActivity.java       界面与自检
  CmdReceiver.java        通知栏「清屏」
```

本机调研资料（非本仓库）：`../jadx_pi`（framework services）、`../removed/app/epadNote`（厂家笔记应用）、`../framework_patch`。

## 许可与署名

基于 SilentInt 的 [SilentPenOverlay](https://github.com/SilentInt/SilentPenOverlay)，MIT License。
