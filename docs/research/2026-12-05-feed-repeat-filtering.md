# 刷剧推荐重复与官方请求过滤对照

后续缓存与去重实现已更新，当前策略见 [刷剧数据缓存与去重默认分支对齐](2026-12-05-feed-cache-default-alignment.md)。

日期：2026-12-05。对照本地 `红果官方源码/output/sources/`，对应官方版本 `7.4.5.32 / 74532`。

## 确认的差异与修改

| 环节 | 修改前 | 修改后 |
| --- | --- | --- |
| 消费过滤窗口 | 仅回传最近 10 条 | 官方 `VideoFeedFiterIdsCountConfig` 的默认构造参数为 20；按最近 20 条组装 |
| 待播放候选 | 过滤材料截断为 120 部 | 与官方 `FeedTabDataStrategyAgency.b3/h3` 一样纳入全部待播放候选；磁盘缓存继续独立限容 |
| 嵌套推荐材料 | `video_detail_list` 的子项遗漏中间 `video_detail` 上的推荐组；`book_data` 无推荐材料 | 按子项、详情、视频、单元和祖先顺序继承服务端推荐组与过滤信息；不拿作品 ID 代替推荐组 |
| 分页载体 | 只解析 `cell_view` | 同时处理 `cell_view_list`，保留其作品、推荐材料及服务端续页状态 |
| 客户端已看过滤 | 首屏、翻页、刷新分别处理；翻页只在当前结果列表中去重 | 新响应统一参照交付时的已看记录过滤，已存在列表保留供回滑查看 |
| 切换频道 | 清空刷剧视图状态，再从频道列表首部开始 | 分频道保存当前位置、已浏览集合与回滑前缀；账号和模式重置时清理 |
| 全已看首批重试 | 可能重新开启同一首屏 | 首批无可显示作品且仍有服务端游标时，点击重试继续分页 |

先前 `2026-12-04-feed-refresh-request-context.md` 中“默认消费记录窗口取最近十条”的结论不准确，以本次核对的默认 20 条为准。构造代码中另有 `count <= 0` 时回退 10 的分支，不能把异常配置的回退值当作默认配置。

## 官方源码依据

以下路径相对于 `红果官方源码/output/sources/`：

- `com/dragon/read/component/shortvideo/impl/config/VideoFeedFiterIdsCountConfig.java`：默认构造参数 20。
- `com/dragon/read/component/shortvideo/impl/feedtab/FeedTabDataStrategyAgency.java`：构造器读取窗口；`i3/b3/h3` 提取推荐组并合并消费队列和后续候选。
- `com/dragon/read/rpc/model/CellExtraData.java` 与 `sa5/q0.java` 的 `c/l`：原始 `rec_filter_info` 随模型进入推荐请求材料。
- `com/dragon/read/rpc/model/GetBookMallCellChangeResponse.java` 对应的响应数据模型保留单元载体；项目继续使用服务端的 `next_offset`、`has_more` 与 `session_id`，不会把本地过滤后的数量当作服务端偏移。

## 一致性范围

首屏、刷新、续页仍沿官方书城单列接口，频道继续为推荐 16、真人剧 39、漫剧 36，排序沿用服务端返回顺序。上述窗口和候选组装依据可确认的默认请求链修正。

本地统一过滤已看作品属于防重复兜底。官方 `VideoFeedClientFilterConfig` 的客户端会话去重受实验开关控制且静态默认关闭，本次不把该实验宣称为所有官方客户端默认行为。官方推荐排序还依赖账号、设备画像、曝光和播放行为上报以及服务端实验；静态源码不能证明两端将收到逐条相同的推荐，也不能保证作品永久不再出现。

补充了嵌套推荐材料回传、列表型分页、书籍卡片过滤材料的回归用例源码。本次未执行编译、构建、测试或实机操作。
