# 红果 TV

非官方红果短剧、漫剧客户端，使用 **Kotlin + Android 原生 View + Media3** 开发。一个 APK 同时适配 Android TV、电视盒子和安卓手机，支持遥控器、键盘、鼠标与触屏操作。

**[下载最新版 APK](https://github.com/superhuluwa/hongguoTV/releases/latest)** · **[问题反馈与功能建议](https://github.com/superhuluwa/hongguoTV/issues)** · [更新日志](docs/CHANGELOG.md)

当前实现直接接入红果官方业务接口，浏览、搜索、榜单、详情和播放在端内完成；默认本地算法模式不需要用户另行搭建内容服务。本项目与红果官方无关联。

> 本说明以当前 `main` 分支源码为准。已发布安装包的功能以对应 Release 说明为准；文档目录中的早期调研、交付记录和更新日志不代表当前功能现状。

## 下载与安装

安装包发布在 [Release 页面](https://github.com/superhuluwa/hongguoTV/releases/latest)。电视、电视盒子和安卓手机共用同一套功能，请根据设备系统选择安装包：Android 7.0 及以上优先下载标准版；Android 5.0 或 5.1 只能下载兼容版。浏览和首次播放需要联网；已经完整缓存的剧集可从离线缓存入口本地播放。

GitHub 会按附件文件名展示 Assets，兼容版名称排在标准版前面，因此列表中先出现的 `-android5.apk` 并不是通用包；系统和架构满足条件时，请选择不带 `-android5` 后缀的标准版。

| 安装包 | 系统要求 |
| --- | --- |
| 标准版 `hongguotv-kotlin-<版本号>.apk` | Android 7.0（API 24）及以上，沿用当前配置 |
| 兼容版 `hongguotv-kotlin-<版本号>-android5.apk` | Android 5.0（API 21）及以上，仅 ARM32 / ARM64 |
| 历史版本中以 `-android8.apk` 结尾的文件 | 历史 Android 8.0 及以上版本 |

- **CPU 架构**：标准版不含 JNI 库，可在 ARM32、ARM64、x86、x86_64 设备上运行；Android 5 兼容版包含 ARM32 / ARM64 的精简 AAC 音频库及 HEIC 图片解码库。实际视频解码能力取决于设备。
- **共用代码与数据**：两种安装包共用界面、业务、算法和包名，同版本使用同一份签名，可覆盖安装并保留数据。兼容版仅在 Android 5.0/5.1 优先启用 AAC 软解，更新系统继续使用系统音频解码器。
- **统一包名**：应用包名为 `com.huluwa.nativeapp`；维护者发布的正式包使用同一份签名，可直接覆盖升级。
- **附件说明**：最新 Release 的 Assets 只提供 APK；部分历史 Release 另附 `build-info.json` 与 `SHA256SUMS`，可用于核对版本号和文件校验值。
- **权限精简**：应用只声明网络访问和网络状态权限，不要求存储、定位、通讯录等权限。视频和离线内容保存在应用自己的存储空间中。

安装方式：

1. **电视与电视盒子**：把 APK 拷贝到 U 盘并插入设备，用系统文件管理器或自带安装器打开；首次安装需在系统设置中允许「未知来源应用」，或对文件管理器开启「允许安装未知应用」。
2. **安卓手机**：下载后直接点击 APK 安装，同样需要允许浏览器或文件管理器安装应用。
3. **ADB 安装或覆盖安装**：

```bash
adb install -r hongguotv-kotlin-<版本号>.apk
```

更新时下载新版 APK 手动覆盖安装，覆盖安装需保持包名与签名一致。从开发包切换到正式包，或卸载后重新安装，需要先卸载旧版；卸载会清除本机的收藏、观看记录、设置和离线内容。当前版本已移除应用内检查、下载与安装更新功能。

## 功能总览

| 分类 | 当前能力 |
| --- | --- |
| 内容浏览 | 首页推荐、随机荐剧、短剧 / 漫剧搜索、条件筛选、官方排行榜、新剧日历、多季详情与相关推荐 |
| 双端界面 | 电视横屏焦点导航、手机竖屏触屏布局、横屏全屏播放、主题和界面缩放 |
| 播放追剧 | 断点续播、自动连播、跨季连播、倍速、清晰度、画面比例、片头片尾跳过和定时停止 |
| 弹幕 | 官方弹幕加载、透明度、字号、速度、行数、表情、关键词屏蔽和同屏去重 |
| 缓存 | 播放时自动缓存后续剧集；手机端另支持按剧选集下载、管理并播放完整离线内容 |
| 个人数据 | 本机收藏分组、稍后看、观看历史、逐集已看状态和观看统计 |
| 红果账号 | 红果 App 扫码登录，读取云端观看记录，支持手动或自动上传观看进度 |
| 可维护性 | 本地 / 远程签名模式、接口自检、运行日志和异常日志查看 |

## 电视端

- **首页推荐**：大卡片展示当前作品并自动播放，左右切换作品、确认键暂停或继续；进入全集时延续首页播放进度。保留接着看、收藏更新、稍后看和热门推荐，并支持随机荐剧、隐藏不感兴趣的内容。
- **找剧与搜索**：遥控器字母和数字键盘、中文联想、搜索历史与结果同屏展示；支持漫剧、短剧切换，以及按类型、主题、设定、背景、受众、时间和状态等条件筛选。
- **榜单与上新**：展示漫剧、短剧和 AI 剧榜单的名次与热度，电视榜单使用红果官方接口；支持子榜切换、最新上架时间筛选和 AI 剧分类浏览。
- **详情与选集**：海报、简介和集数分栏展示，每组 20 集，支持跳转集数、多季切换和相关推荐；播放中可打开侧边选集面板。
- **追剧管理**：独立收藏、观看历史和设置页面，支持收藏分组、收藏更新检查、记录管理和稍后看。
- **界面外观**：深夜影院、暖玉白双主题，内置背景风格；标准 / 大 / 特大 / 极大四档界面缩放，设置采用左右分栏布局。

## 手机端

- **独立触屏布局**：推荐、排行榜、新剧和我的四个主页面，搜索入口位于推荐页；不是把电视焦点界面简单缩放到手机上。
- **推荐与搜索**：推荐流分页加载和下拉刷新；搜索提供联想词、搜索历史、热搜榜与热点话题，并支持搜索合集及其分集。
- **榜单与新剧**：按内容类型和子榜切换，榜单首屏使用明确的子榜选择；新剧日历按日期浏览。排行榜和新剧支持下拉刷新、横向滑动切换标签与分批加载。
- **最近观看**：「我的」页常驻「最近观看 / 云端记录」页签，本机无记录时显示「暂无最近观看」。云端未登录时可直接扫码登录，登录后自动读取记录，支持下拉刷新和按云端进度续播。
- **详情与返回**：支持收藏、选集、评分展示和离线缓存入口；封面使用共享元素过渡，返回列表时尽量保留原滚动位置和已加载封面。
- **触屏播放**：轻点画面切换控制条、双击暂停或播放、拖动进度条定位、上滑下一集与下滑上一集；支持选集弹层和横屏全屏。
- **恢复现场**：重新打开时恢复所在页面、滚动位置、搜索草稿、榜单选择和详情；播放现场按上次进度恢复为暂停状态，详情页逐集显示已看标记。
- **外观与方向**：手机外观可跟随系统或固定为浅色、深色；启动方向可跟随系统、强制横屏或强制竖屏，电视端保持横屏。

## 播放、缓存与离线观看

### 播放与追剧

- **连续观看**：自动连播、系列剧跨季连播、断点续播、按剧跳过片头片尾，以及播完后的推荐。
- **播放偏好**：0.75 / 1 / 1.25 / 1.5 / 1.75 / 2× 倍速，480P / 720P / 1080P 清晰度上限，完整画面 / 等比铺满 / 拉伸铺满；设置页保存全局默认值，播放页临时调整只在本次播放会话中生效。片头片尾跳过时间按剧本机保存。
- **定时停止**：按分钟或剩余集数设置停止条件，到点暂停并保存进度。
- **官方弹幕**：可调不透明度、字号、移动速度与展示行数，支持表情、关键词屏蔽和同屏去重；开关与显示参数全局保存。
- **异常恢复**：网络故障时支持重新取址和自动重试，解码失败时尝试降低清晰度；平台未提供兼容视频的集数可手动跳过，也可开启自动跳过。

### 自动预缓存与手动离线缓存

这是两种不同用途的缓存，不应混为一谈：

| 方式 | 用途 | 管理方式 |
| --- | --- | --- |
| 播放预缓存 | 默认开启，当前集缓冲充足后缓存后续三集，改善起播和切集体验 | 自动调度，播放页以分段进度显示后续缓存状态 |
| 手动离线缓存 | 按剧选择需要的集数，长期保留并集中管理，供应用内本地播放 | 手机详情页进入缓存选集，在「我的 → 离线缓存」查看任务和已缓存内容 |

自动预缓存优先保障正在观看的剧集：当前集起播、缓冲不足、设备存储或内存紧张时会暂停后台任务，恢复后再继续。完整缓存和有效的部分缓存可被播放与切集直接复用；未缓存完整的内容不能视为离线视频。该缓存池上限为 500 MiB，每剧最多保留 5 集，缓冲充足时最多三路下载；可用空间低于 1 GiB 或设备内存受限时停止预缓存。

手动离线缓存支持点选或全选分集、追加缓存、查看总进度和各集进度、暂停或继续任务、失败重试、删除内容，以及调整下载并发数。默认同时下载 3 集，可设为 1–5 集。下载仍需要网络，支持断点续传和退出应用后的任务恢复；它不是独立系统下载服务，退出页面不会取消任务。下载完成后可直接使用本地媒体，不依赖原在线地址继续有效。下载选集每组展示 60 集，已缓存内容的本地选集每组展示 200 集。缓存内容仅供应用内播放，不提供通用视频文件导出功能。

自动预缓存池与手动离线库分别管理；普通清理缓存不会删除离线库。当前手动离线缓存入口位于手机竖屏界面。

## 收藏、记录与红果账号

- **本机数据**：收藏分组、稍后看、观看进度、逐集已看状态和观看统计保存在当前设备；支持收藏更新自动检查与提示。
- **扫码登录**：使用红果 App 扫码登录，可读取并刷新云端观看记录。登录凭证在应用私有空间中加密保存，受支持的 Android 版本使用 Android Keystore 管理密钥。
- **自动同步**：「自动同步观看进度到红果」默认开启，可在电视「设置 → 设备与数据」或手机设置的账号卡片中调整，手动关闭的选择会保留。登录后每 1 分钟上传最新进度，暂停、切集、看完一集、退出播放或切到后台时立即同步；首页播放与全屏播放共用此设置。失败会保留本机进度并自动重试，重启后继续处理本账号尚未确认的记录。
- **手动同步**：仍可在观看历史中将本机进度主动同步到红果账号。手动和自动同步都会先保护云端较新的进度，再从平台回读确认保存结果；同步方向为本机上传，云端进度不会自动覆盖本机记录。
- **数据分离**：本机与云端记录分开展示，云端记录带标记；切换账号不会覆盖本机数据。
- **同步边界**：红果账号功能针对观看记录和进度，不代表本机收藏、稍后看、设置或离线文件会自动同步到其他设备。

## 操作说明

| 场景 | 操作 |
| --- | --- |
| 电视列表页 | 方向键移动焦点，确认进入，返回回到上一级 |
| 电视首页预览 | 左右换剧，确认暂停或继续，从「播放全集」进入播放器 |
| 电视播放页 | 确认暂停或播放，短按左右快退或快进，按住左右预览位置、松手跳转，上下打开更多操作或选集 |
| 播放快捷面板 | 长按菜单键调整清晰度、倍速、弹幕等设置 |
| 鼠标播放 | 点击画面切换控制条，双击暂停或播放，拖动进度条定位，上滑下一集、下滑上一集 |
| 手机播放 | 双击暂停或播放，拖动进度条定位，滑动换集，点击选集或全屏按钮 |

遥控器快进步长、临时快进倍速等可在「设置 → 播放与观看 → 遥控器按键」中调整。播放时按住遥控器的专用快进键可临时倍速播放，松手恢复。拖动进度条时显示目标时间。播放中返回会优先取消定位或收起控制条。

设置页提供缓存清理、恢复隐藏推荐、接口自检、运行日志和异常日志查看；版本号显示在设置页底部。手机遥控、手机快传、备份与恢复、局域网扫码输入与传图功能已移除，红果账号扫码登录仍可使用。

## 签名模式

默认使用**本地算法**，在设备上完成请求签名并复用本机匿名设备身份。三种内置算法的来源不同：本地算法参考 [beilunyang/openhongguo](https://github.com/beilunyang/openhongguo) 实现，远程计算-unidbg 的签名服务同样参考该项目，远程计算-frida 的签名服务则为本项目自行实现。电视和手机均可在「设置 → 算法模式」中选择内置算法，也可以点击「＋ 自定义算法」填写名称和 openhongguo-signer 兼容地址；自定义项会出现在算法列表中，并和一键检测一起参与测速；列表先验证真实播放是否可用，再显示播放签名耗时，选择保存后立即生效，收藏和观看记录保留。播放取址优先本地，实在不行才降级远程：网络超时不算算法失败，不会触发切换；本地算法连续三次取址失败（空响应或错误码）才切到远程计算-unidbg，切换前的正式播放会先用远程算法救当次取址；使用远程计算时每次取址都会并行探测本地，本地连续两次探测成功才切回，避免半坏的本地算法被反复拉回。自动切换会同步保存设置，正在播放的已缓冲内容不中断，下一次取址使用新算法。

- **本地计算**：播放优先使用 V5 协议 `/novel/player/multi_video_model/v1/`，本机生成 Helios / Medusa 签名并处理 gzip 请求体，直接解析当前集的多档视频地址与内容密钥。正式播放、预取和离线缓存共用取址链路，使用 Media3 播放及 CENC 媒体处理。
- **远程计算-unidbg**：签名服务参考 [beilunyang/openhongguo](https://github.com/beilunyang/openhongguo)，通过 [openhongguo-signer](../openhongguo/signer/README.md) 在 unidbg 里运行 App 自带的 `libmetasec_ml.so`，通过 `POST /feature-hash` 把完整 URL 与请求体字节换成六个签名头。设备身份仍由本机匿名注册，与本地计算共用同一份档案。服务地址与访问凭据由部署者在本地配置，不在文档中公开；服务开启 `SIGNER_TOKEN` 时需在 `UnidbgSigner` 里填入相同的 token。播放优先使用 `video_tab` GET 接口。
- **远程计算-frida**：使用本项目自行实现的内置明文 HTTP 远程签名服务，通过 `/info` 获取设备参数、通过 `/sign` 获取签名；POST 请求体以 `body_base64` 原样提交，服务需声明 `supportsBodySigning=true`。播放优先使用 `video_tab` GET 接口，沿用现有媒体处理链路。该模式依赖本项目维护的远程服务；远程模式的可用性与传输安全边界不同于本地算法。
- **自定义算法**：填写名称与服务根地址后保存，调用同一套 openhongguo-signer `/feature-hash` 协议；设备身份仍由本机匿名注册。自定义项会参与算法弹框的一键检测；检测先用真实播放请求判断可用性，再单独统计播放签名耗时。地址只支持 `http://` 或 `https://`，请只填写可信服务。

本地计算是默认且无需额外部署的方式；两种内置远程计算模式依赖各自签名服务，自定义算法依赖用户填写的服务；远程模式都不适用本机 V5 播放取址路由。所有算法都要求上游接口、签名协议和设备档案可用。

### 媒体兼容边界

播放器面向普通 MP4、分片 MP4 及已支持的 CENC 加密媒体，不是支持任意流媒体协议的通用播放器。CENC 媒体要求索引位于文件开头，并依赖 CDN 正确支持 Range / 206 分段读取；索引大小和样本数量也有限制。遇到无法取址、视频索引位置不符或设备缺少对应解码器时，即使能够安装 APK，也不保证所有内容都能播放。

## 本地构建与发布

### 环境要求

- JDK 17。
- Android SDK 36，以及 Android SDK Platform 36 和 Build-Tools 36.0.0。
- 配置 `ANDROID_HOME`，或在 `kotlin-tv/local.properties` 中设置 `sdk.dir`。

在仓库根目录构建开发包，无需正式发布密钥：

```bash
./kotlin-tv/gradlew -p kotlin-tv :app:assembleDebug
```

默认仅启用 `standard` 变体，最低 Android 7.0（API 24），不需要 NDK，也不会构建或打入
FFmpeg。标准版 APK 位于 `kotlin-tv/app/build/outputs/apk/standard/debug/app-standard-debug.apk`，
同时导出到原有的 `kotlin-tv/app/build/outputs/apk/debug/app-debug.apk` 路径，兼容既有打包入口。

需要 Android 5 兼容版时，额外准备 NDK **27.1.12297006**、CMake **3.22.1**、Python **3.12+**、curl 和 make。
同一份源码、同一次 Gradle 调用生成双包：

```bash
./kotlin-tv/gradlew -p kotlin-tv -PHONGGUOTV_BUILD_ANDROID5=true :app:assembleDebug
```

配置原有正式签名后，将任务换成 `:app:assembleRelease` 即可生成正式双包：

```bash
./kotlin-tv/gradlew -p kotlin-tv -PHONGGUOTV_BUILD_ANDROID5=true :app:assembleRelease
```

| 变体 | 正式包路径 | 最低系统 | 音频库 |
| --- | --- | --- | --- |
| `standard` | `kotlin-tv/app/build/outputs/apk/standard/release/app-standard-release.apk` | API 24 | 无原生库 |
| `android5` | `kotlin-tv/app/build/outputs/apk/android5/release/app-android5-release.apk` | API 21 | 双 ARM AAC 软解及 HEIC 图片解码 |

标准版仍会导出 `kotlin-tv/app/build/outputs/apk/release/app-release.apk` 和对应元数据，原有
打包机未开启开关时继续只生成标准版。只构建某一变体可以使用 `:app:assembleStandardRelease`，
或者带上述开关使用 `:app:assembleAndroid5Release`。`HONGGUOTV_MIN_SDK` 仅控制标准版，
不得小于 24；兼容版固定 API 21，不能只通过降低标准版的这个值代替。

冷启动和设置页检查更新都会上报安装包渠道及系统 API 版本。兼容版持续获取 `android5`
渠道更新，标准版获取 `standard`；Android 5/6 设备自动选择兼容渠道。下载文件按渠道分开
缓存，类型或最低系统不匹配时停止下载。后端需同步更新支持该协议；旧兼容客户端需先手动
覆盖安装一次支持新协议的兼容版，此后自动更新才会持续获取对应的兼容包。

兼容版的 AAC 软解仅在 API 21/22 启用；HEIC 图片先尝试系统解码，失败后由 libheif 与
libde265 软件解码，结果继续复用 Glide 位图池和磁盘缓存。为控制老设备内存，HEIC 文件上限
8 MiB、原图上限约 800 万像素、输出边长上限 2048，软件解码串行进行。兼容版不提供视频软解。
源码来源、固定版本及重新链接说明见[音频兼容模块](kotlin-tv/decoder-ffmpeg/README.md)和
[图片兼容模块](kotlin-tv/decoder-heif/README.md)。

核心模块测试与 Android Lint 可分别执行：

```bash
./kotlin-tv/gradlew -p kotlin-tv :core:test
./kotlin-tv/gradlew -p kotlin-tv :app:lintDebug
```

`app/build.gradle.kts` 当前默认 `versionName` 为 `0.30.10`、`versionCode` 为 `12`；可通过 `HONGGUOTV_VERSION_NAME` 和 `HONGGUOTV_VERSION_CODE` 覆盖。正式签名从 `kotlin-tv/keystore.properties` 或相应的 `HONGGUOTV_*` 环境变量读取，密钥文件不进入仓库。

### 发布说明

正式包由维护者的打包服务器构建并签名，开发包与正式包签名不同，不能直接互相覆盖安装。在仓库根目录执行以下命令，可将 Debian 打包服务器上最新成功的 APK 发布到 GitHub Release：

```bash
bash scripts/publish-tv-release.sh
```

也可以在 [GitHub Actions](https://github.com/superhuluwa/hongguoTV/actions/workflows/release.yml) 点击 **Run workflow** 发布。该流程读取已经完成的构建，不重新编译或修改签名；按同一任务的构建记录和 `dual-apks.json`，将标准版 `hongguotv-kotlin-<版本号>.apk` 与兼容版 `hongguotv-kotlin-<版本号>-android5.apk` 一起上传到 Assets；缺包时停止，旧构建可用 `--single-apk` 仅发布当前 APK，标签为 `build-v<versionName>-<versionCode>` 并指向实际构建的源码提交。推送代码不会自动发版。

认证、指定构建任务、模拟执行、断线恢复和 self-hosted runner 配置见 [发布说明](docs/GITHUB_RELEASE.md)。

### 发布包裁剪

Release 构建启用 R8 代码压缩和资源裁剪，播放器只保留普通 MP4 与分片 MP4 提取器。Glide 4.16.0 的默认组件注册由 R8 规则移除，静态封面所需的网络、解码和磁盘缓存组件在 `ArtworkGlideModule` 中显式注册；升级 Glide 时需同步维护该模块与 `app/proguard-rules.pro` 中的方法签名。

## 工程结构与技术栈

### 工程结构

| 路径 | 内容 |
| --- | --- |
| `kotlin-tv/app/` | Android 应用、电视与手机界面、播放器、遥控与触屏交互、本机数据、离线任务和日志 |
| `kotlin-tv/core/` | 纯 Kotlin / JVM 核心：内容浏览、搜索、榜单、新剧、账号、签名、播放解析、媒体处理和缓存 |
| `kotlin-tv/decoder-ffmpeg/` | Android 5 兼容版专用的双 ARM AAC 音频解码与固定源码构建脚本 |
| `kotlin-tv/decoder-heif/` | Android 5 兼容版专用的双 ARM HEIC 图片软件解码、JNI 和固定源码构建脚本 |
| `kotlin-tv/core/src/test/` | 内容仓库、签名、缓存、弹幕、播放策略等 JVM 单元测试 |
| `kotlin-tv/tools/` | 接口、交互和证据校验的维护工具 |
| `scripts/` | 将打包服务器已有 APK 发布到 GitHub Release 的脚本 |
| `.github/workflows/` | 原生工程检查与手动发布流程 |
| `deploy/github-release-runner/` | 内网 GitHub 发布 Runner 的容器配置 |
| `docs/` | 更新日志、技术研究、历史交付与发布文档 |

当前交付目标是 **Android 原生 APK**。`docs/` 中的 React Native、Node 服务、Docker 内容服务、iOS / Web 等描述属于历史方案或调研，不是当前运行依赖，也不代表这些平台仍提供可安装版本。

### 主要技术栈

| 项目 | 当前配置 |
| --- | --- |
| 语言与架构 | Kotlin，Android 原生 View；`app` 负责界面和设备能力，`core` 负责业务与网络协议 |
| Android | 标准版 minSdk 24，Android 5 兼容版 minSdk 21；compileSdk / targetSdk 36 |
| UI | AndroidX RecyclerView、ViewPager2、SwipeRefreshLayout |
| 播放 | AndroidX Media3 / ExoPlayer 1.8.0 |
| 网络 | OkHttp 4.12.0 / Okio；Android 使用系统 `org.json` |
| 图片 | Glide 4.16.0，封面内存 / 磁盘缓存、列表预加载与位图池 |
| 构建 | Android Gradle Plugin 8.11.0、Gradle Wrapper 8.14.3、Kotlin 2.1.20、JVM 17 |
| 兼容处理 | `desugar_jdk_libs_nio`；Media3 解码器回退和特定旧款电视输出窗口兼容处理 |

## 数据与隐私

收藏、观看进度、已看状态、搜索历史和设置保存在本机。目录快照、详情评分、封面和视频也可能在设备上缓存，用于加快展示或播放。登录红果账号后，可主动读取云端记录、手动上传本机进度，或开启自动同步观看进度；离线视频保存在设备上，用于应用内播放。

应用每次进程启动发送一次匿名启动上报，并仅在前台期间每 60 秒发送一次在线心跳；进入后台立即停止。内容仅为随机设备 ID、应用版本名和版本号，用于估算启动量与在线人数，不携带观看、收藏或账号信息。请求失败静默丢弃，不阻塞启动。运行日志与异常记录保存在本机，应用不包含第三方统计、广告或崩溃上报 SDK。

## 问题反馈

问题与功能建议统一提交到 **[本仓库 Issues](https://github.com/superhuluwa/hongguoTV/issues)**。请尽量提供：

- 设备型号、Android 版本及应用版本号。
- 复现步骤、具体剧名与集数，以及相关截图。
- 播放或启动异常时，附设置页中的运行日志或异常日志，并在提交前去除个人信息。

内容、接口、签名或播放可用性可能随上游服务变化；遇到播放异常时，可先使用设置页的接口自检和日志定位。设备能否解码特定清晰度或编码，还取决于其硬件和系统解码器。

## 免责声明与开源协议

本项目仅用于技术交流与学习，不提供视频托管或分发服务。视频内容版权归原平台及相关权利人所有；本机缓存仅用于播放。内容、接口与播放可用性取决于上游服务及设备解码能力。本应用不是内容平台官方客户端。

本项目整体采用 [GNU General Public License v3.0 only](https://www.gnu.org/licenses/gpl-3.0.html) 发布，许可证全文见根目录 [LICENSE](LICENSE)。主源码的 `.kt` 文件带有 `SPDX-License-Identifier: GPL-3.0-only` 声明。分发本项目的二进制（如 APK）时，需遵守 GPL-3.0-only，并提供对应版本的完整源码、Gradle 包装器与构建说明。第三方依赖与参考项目保留各自许可。

## 来源与第三方声明

本仓库不引用、不分发其他仓库的构建产物。以下说明派生关系、界面参考和许可证归属：

- `core` 中的 Spade URL / key 处理与 MP4 CENC 处理（`MediaCrypto.kt`、`VendorConstants.kt`）为 GPL-3.0 源码的 Kotlin 移植；加密媒体通过 Media3 DataSource 直接读取，并增加样本边界检查、子样本处理和 AVC 原始编码恢复。
- `core` 中的请求签名算法（`SignPrimitives.kt`、`SignAlgorithms.kt`、`AesV3.kt`，含 SM3、X-Gorgon / X-Ladon / X-Argus / X-Medusa / X-Helios 与魔改 AES-V3）参考 [beilunyang/openhongguo](https://github.com/beilunyang/openhongguo) 的 Go 实现并改写为 Kotlin，在设备本地离线计算。
- 匿名设备注册协议（`DeviceRegister.kt`）改写自 GPL-3.0-only 授权的开源实现。
- `PlaybackSigning.kt` 的 Argus 551 / Ladon 实现源自以 Apache-2.0 发布的实现，其许可证全文随 APK 打包于 `kotlin-tv/app/src/main/assets/licenses/`。
- 播放 V5 协议（`MobilePlayback.kt`、`PlaybackV5Signer.kt`、`PlaybackV5Aes.kt`、`PlaybackV5Constants.kt`）改写自 GPL-3.0-only 授权的开源实现，包含 V5 的摘要、Helios、Medusa、专用 AES 载波和 gzip 播放请求，并复用本机 SM3、匿名设备档案、模型缓存与 CENC 播放链路。
- 手机推荐流、新剧日历、热搜与排行榜的请求参数和响应字段，参考 [kadaliao/kaixinguo-ios](https://github.com/kadaliao/kaixinguo-ios) 与 [beilunyang/openhongguo](https://github.com/beilunyang/openhongguo)（Apache-2.0）的接口定义；本仓库以 Kotlin 接入相同的公开协议，并复用本机匿名设备签名。手机竖屏页面组织与播放交互也参考了 kaixinguo-ios。
- `UnidbgSigner.kt` 对接的远程签名服务参考 [beilunyang/openhongguo](https://github.com/beilunyang/openhongguo)：服务端在 unidbg 中运行 App 自带的 `libmetasec_ml.so`，本仓库实现客户端调用协议。`FridaSigner.kt` 对接的 Frida 远程签名服务及协议由本项目自行实现，不由上述参考项目提供。
- TV 浏览、详情、选集和播放页的布局及原生绘制样式，参考并改写自 [N3urda/hongguoTV](https://github.com/N3urda/hongguoTV)（GPL-3.0-only）：迁移视觉布局与首页自动播放交互，接入本仓库的收藏、历史、筛选、播放和焦点恢复；背景与控件直接绘制，未引入参考项目的账号业务、字体、噪点位图或媒体资源。

第三方依赖及其许可证：

| 依赖 | 许可证 |
| --- | --- |
| Kotlin 标准库 | Apache-2.0 |
| AndroidX Core / RecyclerView / ViewPager2 / SwipeRefreshLayout | Apache-2.0 |
| AndroidX Media3 | Apache-2.0 |
| OkHttp / Okio / MockWebServer（仅测试） | Apache-2.0 |
| Glide（图片加载、列表预加载、缓存与位图池） | BSD-2-Clause / Apache-2.0 / MIT |
| Android desugar_jdk_libs | GPL-2.0 with Classpath Exception |
| org.json（仅 JVM 工具，APK 使用 Android 内置实现） | 公有领域声明 |
| JUnit（仅测试） | EPL-1.0 |

应用图标和 TV banner 使用本仓库素材。

## 界面参考

- **手机版**：参考 [kadaliao/kaixinguo-ios](https://github.com/kadaliao/kaixinguo-ios) 的竖屏页面组织与播放页交互。
- **TV 版**：参考 [N3urda/hongguoTV](https://github.com/N3urda/hongguoTV) 的电视端导航、首页大卡片轮播、找剧分栏、排行榜海报网格与左右分栏设置；该项目以 GPL-3.0-only 授权，与本仓库许可一致。
