# Scrcpy Android

Android → Android 投屏控制端（方案 A）：控制手机安装本 APK，通过无线 ADB 推送并启动官方 `scrcpy-server`，实现镜像与触控。

基于 **scrcpy 4.1** 协议 + [dadb](https://github.com/mobile-dev-inc/dadb)。

## 使用前准备（被控手机）

两机需同一 Wi‑Fi，或由控制端开热点。

### 推荐：无线调试配对（无需电脑、无需 OTG）

1. 被控手机打开「开发者选项 → 无线调试」
2. 点「使用配对码配对设备」，记下 6 位配对码
3. 控制端 App 点「无线配对」，填入配对码后连接
4. 以后这台手机不用再填配对码：点历史里的「无线调试」，或「无线配对」留空直接连接

无线调试的端口每次打开都会变，由 App 自动发现。

### 备选：OTG 首次激活

1. 被控手机开启「开发者选项 → USB 调试」
2. 控制手机用 **OTG 线** 连接被控手机
3. 在本 App 点「OTG 首次激活」，被控端弹出授权时点允许
4. 成功后拔掉 OTG，两机连同一 Wi‑Fi / 热点，用填入的 IP:5555 投屏

也可直接点「OTG 连接」在 USB 上镜像（线不要拔）。

### 备选：用电脑开一次 5555

```bash
adb tcpip 5555
adb connect <被控手机IP>:5555
```

这是明文 5555，和无线调试页面上那个会变的端口不是一回事。

## 使用（控制手机）

1. 用 Android Studio 打开本项目，运行到控制手机
2. 输入被控手机 IP 与端口（默认 `5555`）
3. 点「连接并投屏」
4. 被控端弹出授权时点允许
5. 在画面上触控；底部可返回 / Home / 断开

## 工程说明

| 模块 | 作用 |
|------|------|
| `ScrcpySession` | dadb 连接、推送 server、建链、收流 |
| `VideoDecoder` | MediaCodec 硬解 H.264/H.265 |
| `ControlMessageWriter` | 触控 / 按键注入 |
| `assets/scrcpy-server-v4.1` | 官方服务端（须与协议版本一致） |

## 构建

```bash
# Windows 示例
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew.bat assembleDebug
```

APK：`app/build/outputs/apk/debug/app-debug.apk`

## 限制

- 需要被控端打开「无线调试」，或用 OTG / `adb tcpip 5555` 打开 5555
- 第一次无线配对要在被控端点开配对码窗口；配过一次后，同一把密钥可直接连
- 协议随 scrcpy 版本变化，升级 server 时需同步改客户端解析逻辑

## 捐赠

微信扫码支持开发：

![微信收款码](docs/wechat-pay.jpg)
