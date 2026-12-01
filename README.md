# 红果 TV

面向 **Android TV、电视盒子和安卓手机**的非官方短剧与漫剧客户端。标准版 APK **约 1.5 MiB**，电视用遥控器从找剧到选集，手机用独立的竖屏触控界面。安装后联网即可浏览和播放，支持游客使用。

**[下载 APK](https://github.com/superhuluwa/hongguoTV/releases/latest)** · [问题反馈](https://github.com/superhuluwa/hongguoTV/issues) · [发布记录](https://github.com/superhuluwa/hongguoTV/releases)

## 小包体与快速播放

- 应用使用 **Kotlin 和 Android 原生 View**，标准版复用系统解码器。发行构建通过 R8 裁剪代码和资源，并精简 Media3 控件、压缩内置背景。
- 启动时**先显示首页**，本机记录和设置在后台加载。首页优先复用已有数据和封面缓存，浏览时按显示尺寸和焦点位置加载封面。
- **切集复用 Media3 播放器**，减少重复初始化。当前集缓冲充足时预加载相邻剧集，切集时优先复用已准备的媒体数据。缓冲不足时暂停预加载，把带宽留给当前集。
- **老电视和盒子也有兼容包**，为 Android 5 的 AAC 音频和 HEIC 封面提供软件解码补充。应用会根据设备内存调整预加载策略，视频播放使用设备的系统解码器。

## 下载与安装

打开发布页，在 **Assets** 中按设备选择 APK。

| 设备系统 | 安装包 | 体积参考 |
| --- | --- | --- |
| Android 7.0 及以上 | **标准版** `hongguotv-kotlin-<版本号>.apk`，优先选此包 | 约 1.5 MiB |
| Android 5.0–6.0 的 ARM32 / ARM64 设备 | **兼容版** `hongguotv-kotlin-<版本号>-android5.apk` | 约 3.9 MiB |

> 体积取自 1.3.35 版的双包构建产物，具体大小以下载页附件为准。

电视和盒子可把 APK 拷到 U 盘，用设备的文件管理器打开。安卓手机可直接打开下载的 APK。首次安装时按系统提示授权该应用安装未知来源的 APK。正式包使用相同签名时，可覆盖安装并保留本机记录。

## 电视和手机怎么用

- **用遥控器追剧**时，在首页左右切换推荐，进入全集可接着试看进度播放。播放中按确认键暂停或继续，短按左右键调整进度，长按预览目标位置、松手跳转，按方向键 ↓ 或菜单键打开播放菜单。浏览返回时恢复原来的焦点位置。
- **手机版竖屏布局**支持浏览推荐、榜单和新剧。上下滑动切集，拖动进度条预览目标位置，也可切换到横屏全屏播放。支持按剧选择要下载的集数，下载完成后可离线观看。
- **找剧**可以按剧名搜索，也可以逛排行榜、新剧日历，或按分类筛选短剧和漫剧。支持收藏、预约、稍后看和逐集已看标记。可选用红果 App 扫码登录，查看云端观看记录或手动上传本机观看进度。
- 播放器支持**断点续播和跨季连播**，可调整倍速、清晰度和画面比例，也可跳过片头片尾或定时停止。弹幕可调字号、速度、透明度，并支持关键词屏蔽。

## 从源码构建

准备 JDK 17 和 Android SDK Platform 36。设置 `ANDROID_HOME`，或在 `kotlin-tv/local.properties` 中配置 `sdk.dir`。在仓库根目录运行以下命令生成标准版调试包。

```bash
./kotlin-tv/gradlew -p kotlin-tv :app:assembleStandardDebug
```

产物位于 `kotlin-tv/app/build/outputs/apk/standard/debug/app-standard-debug.apk`。

| 模块 | 用途 |
| --- | --- |
| `kotlin-tv/app` | Android 原生界面、遥控与触屏交互、Media3 播放、本机数据和离线下载 |
| `kotlin-tv/core` | Kotlin/JVM 核心模块，负责内容请求、搜索、播放解析和缓存 |
| `kotlin-tv/decoder-ffmpeg` 与 `kotlin-tv/decoder-heif` | Android 5 兼容版的音频和封面解码 |

双包构建使用 `-PHONGGUOTV_BUILD_ANDROID5=true`，并将任务改为 `:app:assembleDebug`。额外工具链和签名流程见[双包构建与发布说明](docs/GITHUB_RELEASE.md)。

## 反馈与开源许可

反馈请附设备型号、Android 版本、应用版本和复现步骤。播放问题可补充剧名、集数，以及设置中的接口自检结果或已去除个人信息的日志。[提交问题](https://github.com/superhuluwa/hongguoTV/issues)

本项目以 GPL-3.0-only 发布。分发 APK 时，请按协议提供对应版本的完整源码和构建说明。视频版权归原平台及相关权利人所有，项目仓库仅提供客户端源码和安装包。[许可证全文](LICENSE)

- 电视界面参考 `N3urda/hongguoTV`，手机界面参考 `kadaliao/kaixinguo-ios`。[电视端参考](https://github.com/N3urda/hongguoTV) · [手机端参考](https://github.com/kadaliao/kaixinguo-ios)
- 部分请求与播放实现沿用了开源参考，相关授权随源码和安装包保留。[beilunyang/openhongguo](https://github.com/beilunyang/openhongguo) · [随包许可证](kotlin-tv/app/src/main/assets/licenses)
- AAC 和 HEIC 兼容组件的上游源码、许可及重新链接说明分别见[音频模块](kotlin-tv/decoder-ffmpeg/README.md)和[图片模块](kotlin-tv/decoder-heif/README.md)。
