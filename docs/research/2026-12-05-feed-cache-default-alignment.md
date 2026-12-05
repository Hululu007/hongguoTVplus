# 刷剧数据缓存与去重默认分支对齐

日期：2026-12-05。对照本地官方 `7.4.5.32 / 74532` 的 Java 与 smali；本说明更新此前刷剧缓存和去重实现的结论。范围为推荐数据、请求过滤材料和列表更新，不涉及视频文件缓存或私有 SDK 的埋点实现。

## 官方默认值的实际来源

以下路径均相对于 `红果官方源码/output/sources/`：

| 项目 | 源码依据 | 本次采用的默认行为 |
| --- | --- | --- |
| 落地缓存是否启用 | `com/dragon/read/component/shortvideo/impl/HGColdStartConfigServiceImpl.java`、`mo5/q.java`、`com/dragon/read/ab/VideoFeedLandingCacheConfig.java` | 红果实现的 `enableNewUserOptV711()` 返回 true，经 `mo5.q` 得到实际默认开启；不能只看通用包装类默认构造器的 false |
| 缓存对象和频道 | `FeedTabDataStrategyAgency.x3`、`landingcache/f.k`、`landingcache/strategy/b` | 保存下一条推荐及频道上下文，目标频道默认 16；候选位置只向前推进，回滑不改写候选 |
| 落盘与读取 | `landingcache/f.c.onEnterBackground`、`landingcache/strategy/b.c`、`mo5/k.java` | 进入后台保存；红果自身默认 `disableExpire=true`，读取后保留磁盘副本；只有该开关关闭的支路才初始化后删除 |
| 缓存有效期 | `mo5/q.java`、`t45/r.java` | 默认 24 小时；活跃度分层的覆盖值默认为空，使用相同默认值 |
| 冷启请求 | `bookmall/holder/video/vm/VideoTabVMModel.java` 的 DEFAULT 分支 | 有默认缓存时先交付其内容与所属频道上下文；单列 cell 偏移由新 VM 从 0 开始，再按真实选页续页；无缓存才走 Open |
| 消费过滤队列 | `FeedTabDataStrategyAgency.L3/b3/h3`、`VideoFeedFiterIdsCountConfig.java` | 当前频道实例的内存队列，默认 20 项；同一推荐对象回滑不重复入队，另一个对象即使同作品编号仍可入队；追加全部后续候选 |
| 返回列表去重 | `VideoFeedClientFilterConfig.java`、`FeedTabDataStrategyAgency.D2/E2/z3` | 通用客户端会话去重实验默认关闭；续页直接追加，网络刷新保留当前位置以前的内容并替换后续序列 |
| 缓存刷新优化 | `VideoFeedTabManualRefreshOptV687.java` | 默认关闭，不把手动刷新替换成无条件从本地候选跳转 |

`FeedTabDataStrategyAgency.L3/x3` 的 Java 反编译缺失部分，另对照 `apktool_out/smali_classes17/com/dragon/read/component/shortvideo/impl/feedtab/FeedTabDataStrategyAgency.smali`。

## 代码调整

- 刷剧不再使用海报的 120 项列表快照，不再落盘或恢复 60 项浏览历史。旧刷剧快照在升级读取时清理；海报、榜单等已有快照继续使用自己的协议。
- 独立保存单条落地推荐和频道、单元、计划、模板、版本、服务端会话、tab 偏移及是否可续页。账号代次不跨进程保存，仍按已验证用户摘要分区，避免不同账号共享内容。
- 当前频道用内存消费队列生成 `filter_ids/rec_filter_info_list`，保留顺序和重复材料，不把过滤材料当作客户端删除列表。
- 首屏解析、续页合并和网络刷新移除按作品编号及跨启动已看集合的强制过滤，保持服务端序列。用户主动隐藏作品的既有功能继续生效。
- 翻页锚点、当前推荐项及渲染窗口改按出现位置和对象身份处理，同一作品再次出现时不会跳回第一次出现处或错误隐藏封面。

此前文档中的“120 部候选池、60 条持久化浏览历史、无条件过滤已看作品”已不适用于当前刷剧实现。原有一天有效期恰好与官方默认 24 小时相同，本次修正的是缓存对象、频道、保存时机、读取规则和请求衔接，并非把一天改成另一期限。

本次对齐上述可确认的官方默认分支。服务端动态实验可以改变这些分支，不能由静态默认值推断任意官方账号的线上实验结果。

补充单条缓存上下文、有效期边界、频道限制、内存消费窗口、同作品不同推荐项、重复推荐序列和请求过滤顺序的回归用例源码。按用户要求未执行构建、编译、测试、接口探测或实机操作。
