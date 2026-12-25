# DanmakuContext / DrawHandler 内核改造说明

## 外部时钟适配

上游 DFM 的计时器按自身 uptime 推进，并通过 `AbsDanmakuSync` 以 1.5 秒阈值纠偏，无法贴合倍速
播放与精确 seek。改造后在 `DanmakuContext` 增加 `TimeSource`，`DrawHandler.syncTimer` 发现
外部时钟时直接把 timer 更新为外部位置并清零 `mRemainingTime`；空闲休眠分支在外部时钟下跳过，
避免无弹幕时停止轮询导致位置不同步。`getCurrentTime()` 依赖 `mRemainingTime`，漏清零会让
`onDanmakuAdd` 的延迟判断偏移。

## 自定义时长窗口

`DanmakuFactory.updateMaxDanmakuDuration` 只统计内部默认时长，最长 9 秒。外部把弹幕时长设到
15 秒时，DrawTask 的时间窗口会提前丢弃待显示弹幕，因此在工厂增加 `customMaxDuration` 并参与
最大值计算；解析器在解析完成后仍会调用 `updateMaxDanmakuDuration`，该字段不会被
`resetDurationsData` 清零。

## 轨道水平间距

`scrollGapRatio` 不改变弹幕宽度与测量结果，只在 `DanmakuUtils.willHitInDuration` 的碰撞判断中
把前后两条弹幕的矩形间距放宽；`DanmakusRetainer` 的两个静态内部类需要各自持有 `DanmakuContext`
引用，不能访问外部实例字段。

## 移除NDK位图路径

原实现通过反射 `Bitmap.Config.nativeInt` 与可选 `libndkbitmap.so` 绕过老系统位图限制，仅在
SDK 11–22 生效。项目 minSdk 为 24 且不携带该 so，保留反射与 `DeviceUtils` 只增加 R8 与
可读性风险，因此统一退回系统 `Bitmap.createBitmap`，并删除 `DeviceUtils`，`DrawHandler`
的空闲休眠默认开启。
