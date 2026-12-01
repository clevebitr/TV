# 背景模糊的作用范围

## 现象

为壁纸背景设置 `View.setRenderEffect` 后，静态图片与 GIF 壁纸正常模糊，视频壁纸可能完全不模糊。

## 根因

`RenderEffect` 只作用于视图的绘制结果。`SurfaceView` 的画面由独立图层直接合成，不经过视图绘制，
因此无法被该效果覆盖；`TextureView` 的画面在视图绘制阶段合成，可以被模糊。

## 证据

`app/src/main/res/layout/view_wall_video.xml` 显式声明 `app:surface_type="texture_view"`，
`CustomWallView.ensureVideoView` 按该布局创建播放器视图。

## 处置

保持视频壁纸使用 `texture_view`。若改为 `surface_view`，视频壁纸的模糊会失效，
需要在壁纸布局与模糊实现两处同步调整。
