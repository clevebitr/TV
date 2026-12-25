# 平板旧布局残留导致绑定误判

## 现象

在平板横屏或大屏打开播放页时，`VideoActivity` 启动即崩溃，栈顶为
`ActivityVideoBinding.bind` 的 `ClassCastException: AppCompatImageView cannot be cast to DanmakuView`。

## 根因

播放页两处布局都曾把弹幕视图 id 设为 `danmaku`，而控制条里的弹幕按钮也使用同名 id。
更关键的是本地 `app/build` 残留了旧版本的 `layout-sw600dp-land/activity_video.xml`（没有弹幕视图），
增量打包把它带进 APK，大屏横向命中了这份旧布局，于是 `findViewById(R.id.danmaku)`
只找到控制条里的 `AppCompatImageView`。

## 证据

`app/src/mobile/res/layout/activity_video.xml` 与 `layout-w600dp-land/activity_video.xml`
均包含 `<master.flame.danmaku.ui.widget.DanmakuView>`，但打包产物曾同时包含
`res/layout-sw600dp-land-v13/activity_video.xml` 且其中没有弹幕视图。

## 处置

- 将弹幕视图 id 改为唯一的 `danmakuView`，并在 `VideoActivity` 中同步引用。
- 删除旧布局限定符或调整布局资源后必须清理 `app/build` 再完整构建，避免增量打包旧布局文件。
