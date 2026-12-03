# ByteVC2 片源的兼容取流

移植参考：[N3urda/hongguoTV](https://github.com/N3urda/hongguoTV/tree/4b6cb2a7ef4b6bc6bbf7638ce8eed8168c1ebabd)，固定提交 `4b6cb2a7ef4b6bc6bbf7638ce8eed8168c1ebabd`（2026-12-03）。沿用其 GPL-3.0-only 授权。

## 现行 App 接口

`MobilePlayback.videoModelRequest` 的扁平请求体对齐上游 `MobilePlayback.ladder`，默认使用 `device_level=4`、`video_platform=1024`，补齐 `source=4`、`from_video_id=""`。请求体仍先 gzip，再对实际发送字节签名。旧 GET、旧批量 POST 与 openhongguo PR #25 的请求体保持各自的协议口径。

## VOD 编码协商

参考上游 `MobilePlayback.compatibleLadder` 与旧 `ContentRepository` 的兼容回退，在现有取址流程内处理：

1. 模型已有兼容档位时直接使用，不增加请求。
2. 旧模型仅提供 `fallback_api` 时，先读取其原始 VOD 模型。
3. 模型已有清晰度列表但没有兼容档位，或原始 VOD 模型仍不可用时，依次请求 `codec_type=1`、`codec_type=3`，最后尝试旧接口的 `codec_type=0&force_codec=h264`。
4. 始终根据实际返回的编码筛选，不把请求参数视为成功保证；继续排除 `bytevc2` / `bvc2`，同时检查嵌套元数据与档位标签。

每轮最多四个不同的 VOD 地址，共用正式播放或预取的现有预算；取消立即中止。VOD 使用无 Cookie 的客户端，不附带账号或播放签名头，实际响应限制为 2 MiB。

新旧模型共用地址、备用地址和内容密钥解析，支持数组和对象清晰度列表，以及明文、Base64、Spade 地址。单个档位损坏不丢弃其余档位；兼容源沿用清晰度上限与最低兼容档回退，并取原模型、VOD 模型及 CDN 地址中最早的有效期。

## 算法失败隔离

编码协商与同算法有界重取后仍抛出 `UnplayableVideoException` 时，清理该集模型并返回片源不兼容，不调用 `PlaybackAlgorithmPolicy.addressFailed`。单集不兼容不会消耗全局算法失败次数、触发算法冷却或手动模式告警，也不作为兼容取址成功的恢复证据。

继续使用现有 Media3 / CENC 播放链路，不增加第三方依赖、原生视频解码库或伴机服务。平台若仅提供 ByteVC2，当前播放链路仍会明确返回片源不兼容。
