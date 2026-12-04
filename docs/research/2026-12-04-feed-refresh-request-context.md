# 刷剧冷启动、刷新与推荐过滤上下文

日期：2026-12-04。

## 官方源码依据

本次读取本机 `红果官方源码/output/sources/` 与对应 smali，版本为 `7.4.5.32 / 74532`。以下均为相对此目录的静态源码定位；未取得官方运行时抓包，不能据此断言所有账号、设备或实验组采用相同策略。

- `com/dragon/read/component/shortvideo/impl/feedtab/FeedTabDataStrategyAgency.java`：`i3()` 从 `recommendGroupId` 取过滤 ID；`b3()` 合并消费记录、落地缓存和待播放候选；`h3()` 合并原始 `RecFilterInfo`；`d3()` 返回近期曝光的推荐组。
- `com/dragon/read/component/biz/impl/bookmall/ob.java` 的 `Je()`：手动刷新使用 `ClientReqType.Refresh`，清空服务端会话，携带上述过滤数据。
- `com/dragon/read/component/biz/impl/bookmall/holder/video/vm/VideoTabVMModel`：单列刷新偏移归零，传 `filter_ids`、`rec_filter_info_list`、`first_screen_impression_gids`、`session_uuid`、`screen_width_px` 和 `refresh_action_info`。反编译缺失部分以 `apktool_out/smali_classes16/.../VideoTabVMModel.smali` 和同目录 `a.smali` 为依据。
- `j24/d1.java`：从 `cell_extra_data.rec_filter_info` 收集服务端过滤信息，并与请求过滤列表合并。
- `com/dragon/read/component/biz/impl/BsHongguoFirstColdStartPreloadImpl.java`：`video_feed` 冷启动后的首次请求设置 `is_video_feed_tab_first_request_cold_start=true`。
- `py6/a.java`：生成推荐会话 UUID，进程内复用；官方另有进入后台超过配置时长后重建会话的逻辑。
- `FeedTabDataStrategyAgency.F3()` 将当前位置之后的候选交给落地缓存；`com/dragon/read/component/shortvideo/impl/landingcache/f.java` 对已消费候选提供重复清理路径。续看上一部另受 `VideoFeedContinueWatchClientConfigV739` 实验控制。

## 原实现的问题

1. 解析推荐时仅保留作品 ID、剧名和封面，丢失推荐组 ID 与原始过滤模型。
2. 刷新只带已浏览作品 ID 和 `refresh_type=2`，没有携带推荐组、未消费候选和曝光上下文。
3. 刷剧历史只存在内存中；冷启动重复播放缓存第一部，长列表落盘也始终截取最前面的 120 部。
4. 没有单元上下文的点击刷新退化成 `Open(3)`；非无限流刷新沿用了旧 tab 偏移。

## 请求变化

仅刷剧入口注入新增上下文，频道、账号 Cookie、签名和服务端分页仍沿用原有链路。

| 参数 | 冷启动首屏 | 点击底部首页刷新 |
| --- | --- | --- |
| 接口 | `bookmall/tab/v` | 有无限流上下文走 `cell/change/v`，否则走 `tab/v` |
| `client_req_type` | `3` | `1` |
| `offset` | `0` | `0` |
| `session_id` | 不继承旧进程服务端会话 | 显式清空 |
| `session_uuid` | 当前进程生成的 UUID | 复用同一 UUID |
| `video_tab_cold_start` | 本进程首次刷剧请求为 `1` | 不伪造新的冷启动 |
| `is_video_feed_tab_first_request_cold_start` | 本进程首次请求推荐频道时为 `true` | 已请求过推荐频道后不再设置 |
| `cold_start_session` | 仅首次安装启动满足条件时为 `1` | 首次安装启动且偏移为零时保留官方条件 |
| `filter_ids` | 已保存记录与缓存候选的推荐组 ID | 近期消费记录与待播放候选的推荐组 ID，另带当前作品 ID |
| `rec_filter_info_list` | 透传记录和候选中的服务端过滤模型 | 同左 |
| `screen_width_px` | 当前设备真实屏幕宽度 | 同左 |
| `refresh_action_info` | 普通打开不设置 | `refresh_type=2`、首屏推荐组、近期曝光组、`has_active_refresh=false` |

`first_screen_impression_gids` 使用首屏返回的推荐组作为会话基线；普通续页保持该基线，最近曝光则仅来自真实选页。推荐组缺失的旧缓存保留作品 ID 兜底，不构造假的 `RecFilterInfo`。服务端没有下发的 `latest_refresh_data` 不自行补造。

## 页面与缓存变化

- 推荐材料随作品快照保留；近期实际浏览记录按账号与频道隔离，最多保存 60 部，最近曝光请求取其中最后 10 个有效推荐组。
- 每次真实选页保存当前位置及后续未浏览候选，最多保留 120 部；冷启动跳过已浏览作品，并限制候选缓存有效期为一天。
- 冷启动网络返回时保留已经开始播放的未看缓存候选，过滤其余已浏览作品，避免普通内容更新打断播放。
- 刷新保留当前及此前浏览内容，将未浏览响应接在后面并定位到第一部；如果本批响应均已浏览，允许继续消费本频道缓存的未看候选。没有可用候选时保留当前剧并明确提示。
- 候选、过滤模型和请求现场不会借用其他频道或账号；预加载、仅收到列表、后台页面均不写入实际浏览记录。

60 部历史、120 部候选、一天有效期和缓存兜底是本项目的有界实现取值，不宣称等于官方全部实验参数。当前继续采用普通网络刷新，没有开启官方依赖实验配置的刷新缓存优化，也未接入官方私有曝光上报、续看实验和后台会话超时配置。

本次按用户要求只修改源码及说明，不执行编译、构建、测试、接口探测或实机操作。
