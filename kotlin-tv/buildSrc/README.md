# Media3 预加载崩溃补丁

应用固定使用 Media3 1.8.0，以继续支持 Android 5。该版本的
`PreloadMediaSource.PreloadMediaPeriodCallback` 在异步任务真正执行时只检查播放器是否
正在使用媒体源；预加载对象被 `clear()` 清空后，之前排队的 `onPrepared` 任务仍可能
读取空的 `preloadingMediaPeriodAndKey`，使整个播放线程崩溃。

2026-11-30 的 1.3.65 崩溃堆栈 `G.p.run(SourceFile:112)` 与本地归档混淆映射中的
`onPrepared` 延迟任务、`Assertions.checkNotNull(preloadingMediaPeriodAndKey)` 相符。

`Media3PreloadGuard` 使用 Android Gradle Plugin 的依赖字节码插桩，在 D8/R8 之前为
`onPrepared` 和 `onContinueLoadingRequested` 的延迟任务补充入口保护：当前预加载对象
必须存在，而且必须与回调携带的对象相同。对象已经清空、释放、交接给播放器或被新对象
替换时，旧回调直接返回。正常任务继续执行原有 Media3 流程。

空值保护参考上游 Media3 1.10.1 的对应实现，并额外检查对象归属，避免旧回调操作替换后的
对象。只修改两个指定的依赖类，不改变预加载深度、节流策略和资源释放时机，也不引入
运行时反射或全局异常吞噬。

- 现用源码：<https://github.com/androidx/media/blob/1.8.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/source/preload/PreloadMediaSource.java>
- 上游保护：<https://github.com/androidx/media/blob/1.10.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/source/preload/PreloadMediaSource.java>

补丁依赖 1.8.0 的字段与回调结构。将来升级 Media3 时应检查并移除或更新插桩；回调方法
不再匹配时会在构建中明确报错。构建逻辑的 Android Gradle Plugin API 版本须与根项目一致。
