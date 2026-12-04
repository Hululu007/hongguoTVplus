# 竖屏首页与刷剧模式 · 第一版设计提案

日期：2026-12-04。状态：第一版设计已由用户确认并接入代码；实现与待验证项见同目录的 implementation.md。

## 设计图

- `ui-overview.png` / `ui-overview.svg`：首页、刷剧页、设置选择器三屏总览。
- `home.png` / `home.svg`：首页的海报模式。
- `immersive.png` / `immersive.svg`：首页的全屏刷剧模式。
- `settings.png` / `settings.svg`：设置中的首页模式选择器。

封面复用本仓库既有设计素材，画面、剧名、集数均为示意，不代表真实接口数据或官方界面截图。首页图按浅色外观展示，现有浅色／深色设置仍适用；刷剧画面采用固定深色承托。

## 对照依据与取舍

| 对照对象 | 本次从本地文件确认的内容 | 本方案采用方式 |
| --- | --- | --- |
| 当前竖屏首页 | 页面标题及底部首项叫“推荐”；三列海报；绿色选中态；四项玻璃胶囊导航；标题右侧为搜索 | 把页面标题和底部首项改为“首页”，延续海报比例、列数、间距、搜索入口和导航视觉 |
| 克隆项目的“沉浸暗场” | `IMMERSIVE` 属于主题样式；首页使用 `VerticalPager`；停稳页自动播放首集；顶部、底部叠加黑色渐变；剧名能进入详情；提供收藏及进入完整播放器的入口 | 借鉴全屏画面、纵向切剧、底部信息、明确的详情入口；作为本项目首页的一种展示模式 |
| 红果官方本地反编译包 | 版本元数据为 `7.3.9.32 / 73932`；存在独立的推荐视频流 `VideoFeedTabFragmentImpl`、`ViewPager2` 引用、独立的短剧详情页面与详情模型、详情和全屏相关资源文案 | 借鉴推荐流与详情分开的页面结构；上下切换不同短剧按用户本次要求设计 |

官方部分仅完成静态资料对照。本次没有启动官方 App，不能据此声称还原了最新版实机布局、动态行为或全部交互。

### 入口方案比较

| 方案 | 优点 | 代价 | 结论 |
| --- | --- | --- | --- |
| 首页标题旁切换，同时在设置中选择 | 在首页即可发现和切换，设置中也能找到；可记住下次进入方式 | 标题旁增加一个轻量胶囊 | 本版采用 |
| 只在设置中选择 | 首页标题最简洁 | 用户需要离开首页寻找入口，日常来回切换步骤较多 | 备选 |

## 页面一：首页 · 海报模式

页面标题由“推荐”改为“首页”，底部导航也统一为“首页 / 排行榜 / 新剧 / 我的”。其他榜单、推荐数据的含义不随这次命名调整改变。

标题旁增加“刷剧模式”胶囊，搜索保持右上角位置。海报区域继续使用当前三列卡片，不增加新的分类栏、横幅或导航项。

点“刷剧模式”立即进入全屏刷剧，同时保存首页模式。新安装或首次升级仍默认使用海报模式；用户主动切换后，下次进入首页使用其选择。

## 页面二：首页 · 刷剧模式

画面延伸至整屏，状态栏、顶部入口、底部信息和胶囊导航叠加其上。顶部有柔和暗渐变，底部有更强的暗渐变，保证文字清晰。底部沿用本项目绿色选中态，使两种模式有一致的识别。

顶部仍显示“首页”，旁边切换按钮改为“海报模式”。右上角保留搜索，不新增分类页签。

下半屏由少量信息组成：当前播放集数、剧名、内容类型与总集数、收藏、继续观看和详情。剧名及“详情”均可打开现有详情页；“继续观看”进入现有完整播放器并衔接当前进度。

| 操作 | 设计行为 |
| --- | --- |
| 打开刷剧模式 | 当前推荐短剧首集自动播放；首次使用从当前推荐列表第一部开始 |
| 向上滑动 | 下一部不同短剧 |
| 向下滑动 | 返回上一部短剧 |
| 轻点视频画面 | 暂停／继续，暂停时显示中央播放图标 |
| 点击剧名或“详情” | 打开当前短剧的现有详情页，推荐流暂停；返回后保留当前短剧 |
| 点击“继续观看” | 进入现有播放器，从当前观看进度接着播放 |
| 当前首集结束 | 保留当前剧，入口提示继续观看下一集，不自动换到其他剧 |
| 点击“海报模式” | 回到海报首页并保留本次列表位置，同时保存模式选择 |
| 点击底部其他页面或应用进入后台 | 暂停推荐流播放 |

刷剧流的上下滑切换“剧”；现有播放器的上下滑继续切换“集”。这两个层级需要在交互和文案上保持清楚。

竖屏内容等比铺满；遇到横屏内容等比显示，用黑底承托，避免拉伸或裁切主体。

首次进入时短暂显示“上滑，发现下一部”，随后淡出，之后不常驻占据画面。第一版不增加点赞、评论、分享、金币、广告或新频道。

## 页面三：设置 · 首页模式

沿用现有“设置 → 外观与界面”，在“手机外观”下增加“首页模式”，右侧显示当前选择。

点击后从底部弹出两张预览卡：

- 海报模式：保留三列海报，点开后看剧。
- 刷剧模式：打开即看，上下滑动换一部。

整张卡片可点，选中项使用绿色边框和勾选。点选即生效，保存选择并收起面板。标题旁和设置中的入口操作同一个模式偏好，不出现两处状态不一致的情况。

首页模式和手机外观独立：刷剧模式只决定首页布局，不替换其他页面的浅色／深色主题，也不改变启动方向。

## 视觉与尺寸约定

| 元素 | 本版设计值／约定 |
| --- | --- |
| 单屏设计尺寸 | 390 × 844；单屏 PNG 为 780 × 1688 |
| 首页内容边距 | 16；保持当前三列排布 |
| 海报比例 | 3:4，与本项目当前 `POSTER_ASPECT = .75f` 对齐 |
| 首页标题 | 30；刷剧顶部标题略收紧至 28 |
| 顶部模式切换 | 图形胶囊约 125 × 38；实现时触摸区域至少 44 高 |
| 主要动作 | 44 高；全卡片模式选项可点 |
| 主色 | 沿用当前首页绿色；刷剧导航用现有深色外观的浅绿色 |
| 刷剧信息层 | 白字、深色渐变、轻描边半透明按钮 |
| 底部导航 | 保留四项胶囊及系统底部安全距离 |
| 动效 | 纵向整屏吸附；不增加复杂转场；减少动态效果时缩短或取消淡入淡出 |

## 本地参考文件

当前项目：

- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PortraitPages.kt:53`：首页布局与标题。
- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PortraitUi.kt:58`：底部导航名称。
- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PortraitListPage.kt:17`：三列网格。
- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PortraitStyle.kt:57`：现有浅深色及绿色。
- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PhoneSettings.kt:309`：外观与界面分组。
- `E:\hongguoTV\kotlin-tv\app\src\main\kotlin\com\huluwa\nativeapp\PhonePlayer.kt:1090`：现有完整播放器的单击显隐、双击暂停逻辑；本设计未改动该逻辑。

克隆项目：

- `D:\PROJ\hongguo-android\app\src\main\java\com\hongguo\android\AppTheme.kt:46`：沉浸暗场样式定义。
- `D:\PROJ\hongguo-android\app\src\main\java\com\hongguo\android\ImmersiveScreens.kt:116`：沉浸首页；`142` 行为预览启用条件，`151` 行为纵向翻页，`323` 行为可点击剧名。
- `D:\PROJ\hongguo-android\app\src\main\java\com\hongguo\android\MyScreen.kt:764`：外观设置。

官方本地包与反编译资料：

- `C:\Users\wiggins.wang\Desktop\红果\base.apk`。
- `C:\Users\wiggins.wang\Desktop\红果\decompile2\apktool_out\apktool.yml:10`：`73932 / 7.3.9.32`。
- `C:\Users\wiggins.wang\Desktop\红果\decompile2\jadx_sources\com\dragon\read\component\shortvideo\impl\feedtab\VideoFeedTabFragmentImpl.java:165`：推荐视频流页面；`1597` 行附近为 `ViewPager2` 相关静态引用。
- `C:\Users\wiggins.wang\Desktop\红果\decompile2\jadx_sources\com\dragon\read\component\shortvideo\impl\seriesdetail\BaseSeriesDetailFragment.java`：独立短剧详情页面。
- `C:\Users\wiggins.wang\Desktop\红果\decompile2\jadx_sources\com\dragon\read\component\shortvideo\model\VideoDetailModel.java:13`：详情模型。
- `C:\Users\wiggins.wang\Desktop\红果\decompile2\apktool_out\res\values\strings.xml:45`：详情文案资源。仅文案存在不能证明其在某个推荐页的实际位置。

REA 的 APK 静态清单核对：SHA-256 为 `638379a3b0009bd900d9b22368e31a1e7d3c23cd106b7b1756469bd1d189b9f1`；完整父证据为 `ev_af5b82cd14b69f2a66a3b07af3bf841010442b5d072a93ab033d7322e5eab3c3`。该清单能确定本次选择的 APK 身份及容器条目，不证明官方界面运行行为。

## 已完成与验证边界

已生成并检查三屏 PNG 和总览；保留 SVG 矢量稿用于后续调整。已检查文字、层级、按钮位置与手机边界，源 SVG 可正常解析和渲染。

以上为设计阶段的交付记录。随后已按用户确认接入应用代码，并补充官方推荐和刷新后找回已看内容；具体文件及未验证项见 implementation.md。本次实现仍未运行 Android 构建、编译、打包、安装或实机验证。
