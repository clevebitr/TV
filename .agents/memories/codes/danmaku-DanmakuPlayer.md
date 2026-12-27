# DanmakuPlayer 渲染与同步注意点

## 准备回调先于启动

`DanmakuView.prepare(parser, context)` 只是向绘制线程发送 PREPARE 消息，`start(long)` 会先执行
`handler.removeCallbacksAndMessages(null)` 清空消息队列。若在 `prepare` 后立刻 `start`，PREPARE
尚未执行就被移除，绘制线程不会创建 DrawTask，弹幕完全不显示。因此启动必须等到
`DrawHandler.Callback.prepared()` 回调回到主线程后再调用 `start`，暂停状态下只等待，不提前启动。

## 外部时钟避免跨线程

Media3 的 `Player` 应在应用主线程访问，而 DFM 的 `syncTimer` 运行在独立 HandlerThread。
若在 `AbsDanmakuSync.getUptimeMillis()` 里直接读 `player.getCurrentPosition()`，会跨线程调用。

当前方案由主线程 `Choreographer` 每帧采样位置并写入 volatile `clockPositionMs`，DFM 通过
`DanmakuContext.timeSource` 读取该值。播放位置已包含倍速与一起看 tempo；暂停/缓冲时停止
时钟循环并调用 `view.pause()`；seek 时调用 `view.seekTo(clockPositionMs)` 后按播放状态恢复暂停。
修改时间偏移后同样要先 `updateClock()` 再 seek，否则绘制线程仍读旧位置。

## 视图尺寸与行数需在布局后重算

`DanmakuView` 在 `@id/video` 中按视频比例留出黑边，视频尺寸变化和外层高度动画都会改动布局；
`applyVideoBounds` 通过布局监听重算 margin。`applyMaxLines` 依赖 `view.getHeight()`，首次
`startPrepared` 时高度可能为 0，所以布局监听中也需要重新应用最大行数，否则滚动区域设置不生效。

## 全屏弹幕铺满整屏

全屏时不再按视频宽高比给 `DanmakuView` 留黑边，弹幕层铺满整个屏幕容器，使黑边区域也能参与
排布；`applyMaxLines` 随整屏高度自动计算滚动区域与各类型最大行数。非全屏仍按视频比例收缩，
避免小窗或平板分栏里弹幕跑到画面外的黑边上。`setFullscreen` 切换后立即重算 margin 与行数，
后续尺寸变化由布局监听兜底。

## 类型显隐需要重建解析结果

DFM 只提供顶部/底部/滚动/特殊类型的过滤接口，定位弹幕与池类型（字幕/特效）没有独立过滤器。
解析阶段按 `DanmakuConfig` 跳过不可见类型，切换这些开关时必须 `stop -> prepare -> start`
重建解析结果，并沿用当前播放位置。
