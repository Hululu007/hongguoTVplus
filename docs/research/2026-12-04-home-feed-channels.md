# 刷剧首页三频道与底部首页刷新对照

日期：2026-12-04。

## 官方资料与边界

本轮读取本机 `C:/Users/wiggins.wang/Desktop/红果/base.apk` 及其现存反编译资料。包名 `com.phoenix.read`，版本 `7.3.9.32`，版本号 `73932`。REA 检查的 APK SHA-256：

```text
638379a3b0009bd900d9b22368e31a1e7d3c23cd106b7b1756469bd1d189b9f1
```

以下源码定位均相对于 `C:/Users/wiggins.wang/Desktop/红果/decompile2/jadx_sources/`。这是本机保存的版本，不据此宣称为当前最新官方版本。未操作官方 App 界面，未取得三频道切换和刷新流程的完整运行时抓包。

## 单列频道

`com/dragon/read/rpc/model/BookstoreTabType.java:50` 附近分别定义：

| 本项目分类 | 官方枚举 | `tab_type` |
| --- | --- | --- |
| 漫剧 | `motion_comic_feed` | `36` |
| 真人剧 | `real_person_feed` | `39` |
| 推荐 | `video_feed` | `16` |

`comic_series=32`、`real_person_series=38` 是独立的片库频道，不用于本次刷剧单列。上述单列类型来自官方枚举；本轮没有取得它们与本机当前服务端中文页签配置的一一对应抓包。

`com/dragon/read/rpc/rpc/c.java:439`、`:454` 声明书城接口。项目继续使用已有签名链的实际路径：

- 首屏：`GET /reading/bookapi/bookmall/tab/v`，`client_req_type=3`。
- 续页：`GET /reading/bookapi/bookmall/cell/change/v`，`client_req_type=2`。

`VideoFeedTabFragment.java:3301` 将当前频道写入首屏参数；`holder/video/vm/VideoTabVMModel.java:1449` 附近将所属频道、单元、计划、会话、版本和分页位置写入续页请求。完整相对目录均位于 `com/dragon/read/component/biz/impl/bookmall/`。

## 点击底部首页的刷新

已追通的直接请求支路：

1. `VideoFeedTabFragment.Kh()` → `VideoFeedTabFragmentImpl.W6()`，派发强制刷新动作。
2. `cx4/j.java:501`、`:511` 的点击刷新处理调用 `z(SaasClientReqType.Refresh, 1)`。
3. `com/dragon/read/component/biz/impl/bookmall/s8.java:393` 将其归为 `TYPE_CLICK_REFRESH`，设置 `jVar.d=""`，保留频道、书城计划、版本和模板。
4. `VideoTabVMModel.java:1436` 附近对 `Refresh` 使用偏移 `0`；`:1472` 将类型写入最终 `clientReqType`；`:1538` 写入 `refreshActionInfo`。
5. `RefreshType` 将内部原因 `1` 转成 `BookstoreTabRefreshType.ClickBottomTab=2`。`VideoTabVMModel.java:965`、`:1029` 组装和序列化 `UserRefreshActionData`，确保 `refresh_type` 为 JSON 整数。

因此，本项目在已有首屏上下文时发送：

```text
GET /reading/bookapi/bookmall/cell/change/v
client_req_type=1
offset=0
session_id=
refresh_action_info={"refresh_type":2}
```

同时携带当前频道的 `cell_id`、`tab_type`、`plan_id`、`version_tag`、`client_template`、`show_type` 和实际已浏览的 `filter_ids`。请求会话清空，由服务端响应建立新的续页状态。没有首屏上下文时先重新取得该频道首屏，不能借用另一频道的单元。

海报页既有下拉刷新继续使用 `PullRefresh=1026`，不与点击底部首页混用。

## 页面与请求状态

- 模式切换仅保留在设置页；刷剧顶部按“漫剧、真人剧、推荐、搜索”排列。
- 列表、续页游标和刷新上下文按“模式＋频道”隔离。续页结束时只停止分页，保留点击首页刷新所需的单元上下文。
- 刷剧单列交付当前服务端页面；海报网格继续沿游标补足原有批次。
- 首屏、切频道和手动刷新用 20dp 渐变圆环临时替换当前分类文字，保留文字占位；分页不触发顶部刷新圈。成功、失败、取消、离页或关闭均有停圈路径。
- 手动刷新保留当前及此前浏览内容，新内容接在其后；失败保留当前列表。模式或账号变化清理刷剧历史。
- 生命周期恢复走页面恢复路径，只有刷剧底栏的“首页”点击调用手动刷新。
- 登录态复用项目现有 `feedAccount`、账号 Cookie 覆盖及独立 CookieJar 处理；本轮未重新核验官方账号注入的完整调用链。

## 顶部频道与刷新视觉补充

本次视觉对照另使用本地 `红果官方源码/output/`，其 `apktool_out/apktool.yml` 标注版本为 `7.4.5.32 / 74532`。以下路径均相对此目录，仅作为静态布局和动效依据。

- 短剧页在 `sources/com/dragon/read/component/biz/impl/seriesmall/SeriesMallFragment.java` 的 `Oi()` 中覆盖通用布局参数；`ComicBookTabOptConfigV719` 分支选中与普通字号均默认为 18sp、标签间距 24dp、普通标签透明度 0.7。本项目采用这组参数，三个频道整体居中，搜索入口独立靠右，并保留至少 44dp 的触摸宽度。
- 根据用户对官方 App 实际样式的反馈，选中频道下方保留居中的白色圆角短条，本项目尺寸为 16dp × 3dp；切换频道或刷新时不放大字体。`aw7.xml` / `b0m.xml` 中的 24sp 通用默认值不代表短剧页最终运行字号。
- `sources/yu7/c.java` 的 `w()` / `t()`：刷新时文字设为不可见并保留尺寸，在原标签位置展示 20dp 旋转控件，结束后恢复文字。
- `apktool_out/assets/pull_to_refresh_rotation.json`：白色渐变圆环匀速旋转，约一秒一圈。本项目用原生渐变圆环资源及旋转动画实现，在控件移除时停止动画。

## 验证结果与未覆盖内容

已完成静态调用链对照、接口参数与游标归属检查、资源引用检查及差异空白检查。新增 `RecommendationsTest.kt` 覆盖三频道选择、点击刷新、普通续页、末页刷新上下文、海报下拉刷新、账号 Cookie 和跨频道游标拒绝。

按用户要求，未执行测试、构建、编译、打包、安装或实机验收。官方还存在实验开关控制的缓存优化支路，以及曝光历史、推荐实验与其他可选上下文；本轮未复刻这些分支，刷新动作仅发送已确认的 `refresh_type`。因此本次实现对齐已核验的三频道与直接网络请求支路，不能宣称与任意版本、账号、设备或实验配置下的官方 App 完全一致。

## 后续核对与本机 debug 构建结果

用户随后明确要求构建 debug 包。2026-12-04 17:46（北京时间），使用 Android Studio 自带的完整 JDK 21 和本机 Android SDK 运行：

```text
gradlew.bat :app:assembleStandardDebug :core:test --tests com.hongguotv.core.RecommendationsTest --console=plain
```

结果为 `BUILD SUCCESSFUL`，`RecommendationsTest` 共 13 个用例全部通过，失败、错误、跳过均为 0。APK 路径为 `kotlin-tv/app/build/outputs/apk/standard/debug/app-standard-debug.apk`，大小 8,076,321 字节，版本 `0.30.10`，包名 `com.huluwa.nativeapp`，最低 API 24，已确认可调试及 APK v2 签名验证通过。

本次构建还包含后续核对发现的修正：单列 cell 偏移与普通 tab 偏移分别保存；按响应 `bottom_unlimited` 选择续页接口；响应会话直接写回，空会话不回退旧值；续页是否结束服从服务端 `has_more`，刷剧模式不再因偏移未增长、整页重复或达到本地海报数量上限而停止；网络层不自动跨空页连发请求；透传 `tab_version` 和 `nps_insert_rank_json`；移除官方视频请求链没有赋值的 `limit=20`、`show_type` 等查询参数。界面补充实际浏览记录和真实选页时的加载触发条件，并在刷新完成时按当时的当前项保留历史。

`PortraitImmersiveHome.tryRefreshFromCache()` 已有缓存分支方法，但 Activity 尚未按官方实验开关接入；曝光及推荐过滤的全部上下文也尚未补齐。上述构建和模拟接口测试只能证明当前代码可编译、打包及指定协议用例通过，不能代替官方 App 的运行时抓包和实机交互验收。未执行安装。

APK SHA-256：

```text
AE1FA408135EF77DDF14744B43DAE4FA11066089723C6287D19D0BDD9F98DBC7
```
