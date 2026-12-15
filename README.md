# Scrcpy Android

Android → Android 投屏控制端：控制手机装本 APK，经无线 ADB 推送官方 `scrcpy-server`，镜像、触控、传文件。

基于 **scrcpy 4.1** 协议 + [dadb](https://github.com/mobile-dev-inc/dadb)。

## 下载安装（推荐）

到 [Releases](https://github.com/dick129418/scrc-android/releases) 下载最新 `Scrcpy-Android-*.apk`，装到**控制手机**。

被控手机**不用装**本 App，只需打开无线调试（或 OTG / 电脑开一次 `5555`）。

小米等机型若装不上：开发者选项里打开「USB 安装」，按弹窗允许。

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

1. 安装 Releases 里的 APK
2. 用「无线配对」连上被控机，或手动填 IP / 端口后点「连接」
3. 被控端弹出授权时点允许
4. 在「投屏」页开始镜像；触控画面，悬浮窗可返回 / Home / 断开
5. 「文件传输」可互传 APK；「无障碍」可查看对方已启用的无障碍服务

可选：被控端黑屏省电、声音转发（被控 Android 11+）、性能档位、连接时自动解锁。

更细的步骤与排错见 [使用指南.md](使用指南.md)。

## 工程说明

| 模块 | 作用 |
|------|------|
| `ScrcpySession` | dadb 连接、推送 server、建链、收流 |
| `VideoDecoder` | MediaCodec 硬解 H.264/H.265 |
| `ControlMessageWriter` | 触控 / 按键注入 |
| `WirelessPairing` / `WirelessDiscovery` | 无线调试配对与端口发现 |
| `assets/scrcpy-server-v4.1` | 官方服务端（须与协议版本一致） |

## 自行构建

```bash
# Linux / macOS（需 JDK 17+、Android SDK）
./gradlew assembleRelease
# APK：app/build/outputs/apk/release/app-release.apk

# Windows
gradlew.bat assembleRelease
```

开发机一键装到指定设备：改 `build-and-install.sh`（或 Windows 的 `build-and-install-161.ps1`）里的变量后执行。

## 限制

- 需要被控端打开「无线调试」，或用 OTG / `adb tcpip 5555` 打开 5555
- 第一次无线配对要在被控端点开配对码窗口；配过一次后，同一把密钥可直接连
- 协议随 scrcpy 版本变化，升级 server 时需同步改客户端解析逻辑

## 捐赠

微信扫码支持开发：

![微信收款码](docs/wechat-pay.jpg)
