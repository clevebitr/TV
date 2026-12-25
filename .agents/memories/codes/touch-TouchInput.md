# 小窗边缘坐标误判

## 现象

在自由窗口、分屏或小窗模式下，视频详情页点击播放器不显示控制层，双击也无法进入全屏；
手机全屏与普通竖屏窗口表现正常。

## 根因

`TouchInput` 用 `MotionEvent.getRawX()/getRawY()` 与 `ResUtil.getScreenWidth/Height()`
判断是否靠近边缘。`getRawX/Y` 是屏幕坐标，而 `getScreenWidth/Height` 在 Android 11 以上取自
`WindowManager.getCurrentWindowMetrics().getBounds()` 的当前窗口尺寸；小窗位置偏移后，
屏幕坐标几乎总会落在窗口尺寸之外，所有触摸都被识别为边缘触摸并被 `acceptTap` 丢弃。

此外 `isOuterQuarter` 与音量/亮度左右分区使用屏幕宽度比较视图内的 `getX()`，在分屏、
平板双栏和播放器不占满窗口宽度时同样会偏位。

## 证据

- `TouchInput.isEdgeTouch` 调用 `ResUtil.isEdge(activity, e, dp2px(24))`。
- `TouchInput.isOuterQuarter` 与 `selectScrollAction` 原实现用 `ResUtil.getScreenWidth(activity)`。
- `VideoActivity.onSingleTap/onDoubleTap` 只在 `BaseInput` 接受点击后触发。

## 处置

`ResUtil.isEdge` 增加带 `View` 的重载，用 `view.getLocationInWindow()` 加上事件局部坐标
换算成当前窗口坐标，再与当前窗口宽高比较；`TouchInput` 改用该重载，并把边缘四分之一与
左右半区的判断改为按播放器视图自身宽度计算。禁用双击边缘快进/快退只需让
`VideoActivity.isSeekTapArea` 读取 `PlayerSetting.isSeekTapSwitch()`，关闭后边缘双击回落到
普通双击行为。
