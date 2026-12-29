# 移动端弹幕实现

## 综述

移动端弹幕由 app 侧数据与界面、DanmakuFlameMaster 渲染内核和独立的播放同步控制器组成，
不依赖私有 Media3 AAR，也不改动官方 Media3 的 `PlayerView`。TV flavor 不接入弹幕界面与播放页挂载。
弹幕文件来自爬虫 `Result.danmaku`、本地文件或用户在设置中填写的搜索接口模板；若来源是视频平台页面链接，则由 app 侧 Fetcher 抓取对应平台弹幕接口。

## 目录

- 分层与文件
- 数据与设置
- 界面入口
- 渲染与同步
- 开源内核改造
- 边界场景与已知取舍

## 细节

### 分层与文件

- 数据与设置（main）：`bean/Danmaku`、`setting/DanmakuConfig`、`setting/DanmakuSetting`、`api/DanmakuApi`。
- 平台抓取（mobile）：`player/danmaku/DanmakuFetcher` 处理优酷、腾讯、B 站、芒果与爱奇艺页面链接。
- 播放业务（main）：`player/PlayerManager` 持有当前弹幕列表、配置与开关，经 `PlaybackService`
  的 `PlayerCallback` 转发给播放页；`PlaybackActivity` 提供默认空实现的弹幕回调与播放器绑定钩子。
- 渲染内核（main vendored）：`app/src/main/vendored/java/master/flame/danmaku` 为 DanmakuFlameMaster
  0.9.25 源码，Apache-2.0，随仓库内嵌并按需改造；`app/src/main/vendored/java/tv/cjump/jni`
  只保留简化的位图创建封装。
- 移动端渲染与界面（mobile）：`player/danmaku/DanmakuPlayer`、`DanmakuParser`、`DanmakuPainter`，
  设置页 `SettingDanmakuFragment`、源接口编辑 `DanmakuApiDialog`，播放页弹幕选择、搜索与设置
  对话框 `DanmakuDialog`、`DanmakuSearchDialog`、`DanmakuSettingDialog`、`DanmakuSettingPanel`。

### 数据与设置

- `Result.danmaku` 经 `PlaySpec` 进入 `PlayerManager`；`Site.danmaku == 0` 时启动前清空爬虫弹幕。
- 旧版 `danmaku_api_url` 偏好与配置下发的 `Config.danmaku` 继续作为可选搜索接口模板：
  含 `{name}`/`{episode}` 占位符走 GET，否则以表单参数 POST，响应仍解析 `Danmaku` 列表。
- 自动搜索受 `danmaku_load`、`danmaku_auto`、接口地址三者约束；`danmaku_spider_first` 决定结果追加或替换。
- `DanmakuSetting` 完整保留旧版弹幕设置项与取值边界，输出不可变 `DanmakuConfig` 供渲染层读取。

### 界面入口

- 设置页入口：`SettingFragment` 的播放分组包含弹幕设置，对应 `HomeActivity` 位置 3 的
  `SettingDanmakuFragment`；页面含总开关、搜索接口、自动搜索、爬虫优先与播放页弹幕设置面板入口。
- 播放页控制条：底部操作条的「弹幕」打开 `DanmakuDialog`，左侧小图标切换显示开关；
  仅移动端布局添加 `DanmakuView` 覆盖层，TV 布局不包含该视图。
- `DanmakuDialog` 支持选择已有弹幕、选择本地文本文件、搜索接口查询与进入弹幕设置面板。

### 渲染与同步

- `DanmakuPlayer` 在 `@id/video` 容器内挂载 `DanmakuView`（index 在 `PlayerView` 之后、其他叠层之前），
  非可点击、不可聚焦；非全屏按视频宽高比设置上下或左右黑边偏移，全屏则铺满整屏并随屏幕高度
  自动重算滚动区域与最大行数。
- 弹幕时间轴不交给 DFM 内部计时：主线程用 `Choreographer` 每帧读取 `Player.getCurrentPosition()`，
  扣除 `timeOffsetMs` 后写入 volatile，`DanmakuContext.timeSource` 让绘制线程直接读取该值。
  因此暂停、缓冲、seek、倍速与一起看 tempo 都自然对齐，且不跨线程调用 Player。
- `Player.Listener` 只负责播放状态切换与 `onPositionDiscontinuity`；`DanmakuView.prepare` 是异步的，
  必须在 `DrawHandler.Callback.prepared` 回调后才调用 `start`，否则 `start` 会清掉尚未执行的 PREPARE 消息。
- 配置变更映射：字号缩放、透明度、粗体、阴影/描边/投影、滚动与固定时长、同屏上限、滚动区域、
  行数、间距、各类型显隐与时间偏移；颜色覆盖与渐变、阴影透明度由 `DanmakuPainter` 补充。
- 华为/Android 播放边界：Web 播放切换与 Enter PiP、Activity 停止时隐藏弹幕层；退出后恢复；
  播放器引擎重建时通过 `onPlaybackPlayerChanged` 重新绑定。

### 开源内核改造

- 移除可选 NDK 位图库与设备机型判断，位图统一使用系统 `Bitmap.createBitmap`，避免不存在的 so
  与反射路径在 minSdk 24 以上触发问题。
- `DanmakuContext` 增加外部时钟 `TimeSource` 与 `scrollGapRatio`，`DrawHandler` 在外部时钟下
  跳过空闲休眠并按外部位置更新计时器。
- `DanmakuFactory` 增加 `customMaxDuration`，保证 15 秒级弹幕时长仍落在绘制时间窗口内。
- 轨道碰撞在 `DanmakusRetainer`/`DanmakuUtils` 中支持水平间距系数；类型显隐在解析阶段过滤，
  切换类型显隐会重建解析结果以保持一致。

### 边界场景与已知取舍

- 关闭 `danmaku_load` 时不加载渲染；关闭 `danmaku_show` 时剧集弹幕改挂空解析器隐藏，房间弹幕仍可用，
  重新打开后按当前播放位置重新准备剧集弹幕。
- 本地文件与 `content://` URI 通过 `FileChooser.getFileUri` 解析后读取，支持剥离 UTF-8 BOM 与 GB18030 回退；
  直链与平台抓取均限制 32 MB，切换源会取消带 tag 的 OkHttp 请求并在分段循环间检查代次。
- 一起看房间聊天由 `DanmakuPlayer.showRoomDanmaku` 渲染为房间弹幕：昵称前缀、固定标识色，
  跳过颜色覆盖/渐变与类型显隐，固定基色仍受全局字号、透明度等样式影响；源切换或加载失败时清空待显示队列，
  仅在画中画、Web 播放或页面隐藏时不显示。
- 平台页面链接支持优酷、腾讯视频、哔哩哔哩、芒果 TV 与爱奇艺：`DanmakuFetcher` 按旧版私有 AAR 的
  接口逻辑抓取分段弹幕后统一转成文本行交给 `DanmakuParser`；直链仍支持 B 站 XML、`[p属性]文本`、
  腾讯/芒果/优酷/爱奇艺数据格式。
- 平台页面抓取依赖各站点公开接口，接口变更会导致抓取失败，此时会提示弹幕加载失败或未解析到弹幕。
