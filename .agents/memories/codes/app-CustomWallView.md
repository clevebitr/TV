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

# 底色与壁纸的层叠关系

## 现象

新增「背景颜色」后，若把底色直接当成背景顶层，选了壁纸的用户会看不到颜色变化；
若把壁纸当成唯一样式，源壁纸缺失时又会露出内置渐变，与所选颜色不一致。

## 处置

底色始终 `setBackgroundColor` 铺在 `CustomWallView` 自身这一层，壁纸图片、GIF、视频都是它的子 View：

- 纯色模式（`Setting.isWallSolid()`）不加载任何图片，直接露出底色；
- 源壁纸未加载或失败时 `loadImage` 置空图片，同样露出底色，不再退回 `wallpaper_1`；
- 纯色模式下 `Setting.getWallColor()` 返回背景色，主题种子色因此跟随，壁纸模式不受影响。
