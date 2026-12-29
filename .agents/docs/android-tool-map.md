# Android 工具类地图

## 综述

本文列出项目已有的网络、并发、JSON、存储、界面与业务工具，供新会话与 subagent 开工前查阅。
动手前先查本图与目标包周边实现；已有能力直接复用，不得重复造轮子。发现新工具或接口变化时同步更新本图。

## 目录

- 使用约定
- 网络与下载
- 并发与线程
- JSON 与数据模型
- 配置与存储
- 文本、编码与文件
- 界面、图片与提示
- 站点、事件与播放
- 影视资料、字幕与弹幕
- 常见需求对照表

## 细节

### 使用约定

- 先搜后写：新增工具类前用 `rg` 搜索关键词与本图，确认项目没有现成实现。
- 优先复用 `catvod`、`app/src/main/java/.../utils`、`app/src/main/java/.../setting` 的公开方法，
  不在业务类里复制常量、正则、格式化器或解析循环。
- 第三方依赖以现有 `gradle/libs.versions.toml` 为准，不随意引入新库。

### 网络与下载

- `com.github.catvod.net.OkHttp`：HTTP 客户端与统一入口。
  `client()` / `client(timeout)`、`newCall(url[, headers][, body][, tag])`、`string(url)`、
  `toBody(params)`、`cancel(tag)`；共享代理、DNS 与请求/响应拦截器，默认超时 30 秒。
  普通请求优先用它的 `newCall` 并带 `tag`，便于通过 `cancel(tag)` 取消。
- `com.github.catvod.net.Download`：文件下载、进度回调与缓存清理；`SubtitleArchive.createDownload` 用于字幕压缩包。
- `com.github.catvod.net.Net`、`NetOptions`、`NetRequest`：需要完整请求选项或流式响应时使用。
- 影视资料请求经 `metadata.RequestScheduler`（按来源令牌桶、单并发、优先级、重试、熔断），Provider 不得绕过；
  请求带 tag `metadata:<provider>:<key>`，丢弃旧任务时可用 `cancel`/`cancelPrefix` 取消对应调度键。

### 并发与线程

- `com.github.catvod.utils.Task`：共享线程池入口，`execute`、`executeSerial`、`submit`、`submitLarge`、
  `schedule`、`executor`、`largeExecutor`、`scheduler`。一般后台任务优先用它，不自建 `Executors`。
- `com.fongmi.android.tv.App.post(runnable[, delayMillis])`、`removeCallbacks`：切主线程与延迟投递。
- `com.github.catvod.utils.CallTimeout`：可中断的调用超时跟踪。
- 只有需要常驻 worker 或独立看门狗的模块（如 `sync`、`metadata.RequestScheduler`）才持有专用线程池，
  且应使用可识别的线程名与守护线程，新增前先评估是否可复用 `Task.scheduler()`。

### JSON 与数据模型

- `com.github.catvod.utils.Json`：容错解析入口，`parse`、`safeString`、`safeObject`、`safeListString`、
  `safeListElement`、`toMap`、`isObj`、`isArray`。解析接口响应优先用它，不要再写一套空值判断。
- `App.gson()`：全进程共享 Gson 实例，用于 DTO 序列化/反序列化。
- `metadata.JsonSupport`：Provider 专用薄封装，内部复用 `Json`，仅补充数值容错、数组取值、
  HTML 清理、日期格式化与解析失败日志；新代码优先直接复用，不再新增同名工具。
- 业务模型位于 `bean/`（`Vod`、`Flag`、`Episode`、`Result`、`History`、`Keep`、`Site`、`Config`、
  `MediaMetadataCache` 等），带 Gson 注解与 getter/setter；不要在业务包里另建重复模型。

### 配置与存储

- `com.github.catvod.utils.Prefers`：全局 SharedPreferences 封装；各业务设置集中在 `setting/`
  （`Setting`、`PlayerSetting`、`LiveSetting`、`MediaMetadataSetting`、`SubtitleSetting`、`DanmakuSetting`、
  `SpeedSetting`、`PreloadSetting` 等），不要在业务代码直接读写 SharedPreferences。
- `AppDatabase.get()` 与 `db/dao/*`：Room 数据库与 DAO；新增表需同步数据库版本与 Migration，
  不得清空现有 History/Keep/Site/Config 表；缓存表不参与备份恢复。
- `com.github.catvod.utils.Path`：应用目录（cache、files、logs、backup、wall 等）；`Asset` 读取内置资源；
  `FileUtil` 处理打开文件、显示名、缓存大小与分享 URI；`RuntimeModule` 管理运行时模块。

### 文本、编码与文件

- `com.github.catvod.utils.Trans`：繁简转换（`t2s`/`s2t`/`convert`），标题归一化与搜索预处理统一用它。
- `com.github.catvod.utils.Crypto`：`md5`、`sha256`、随机串、AES/DES/RSA；不要在生产代码里手写摘要。
- `com.github.catvod.utils.Util`：Base64、hex、文本截取与正则匹配；`UriUtil`：URL/Host/Path/Query 解析与合并。
- `com.github.catvod.utils.Archive`：gzip/zip 解压；`utils.SubtitleArchive`：字幕压缩包识别与解压。
- `utils.Formatters`：统一日期时间格式器；`utils.SubtitleName`/`SubtitleLanguage` 清洗字幕名与语言标签。

### 界面、图片与提示

- `utils.ResUtil`：dp/sp 换算、屏幕尺寸、`capContentWidth` 等内容限宽；自适应分档用
  `ui/adaptive/AdaptiveWindow`（窗口宽度分档与网格列数），不要用整屏尺寸或 `sw600dp` 判断。
- `utils.ImgUtil`：`load`、`loadCandidates`、`prefetch`、`cache`，统一 Glide 加载、占位、多候选回退与并发控制。
- `utils.Notify`：`show` 提示、`progress`/`dismiss`、`getError(Throwable)`；`utils.Util` 提供全屏、系统栏、
  键盘与剪贴板操作。
- 设置页统一使用 `SettingSectionView`/`SettingGroupView`/`SettingItemView` 与 Material 3 样式；
  文案放 `strings.xml`，需同步 `values/`、`values-zh-rCN/`、`values-zh-rTW/` 三套。
- 布局与窗口约束见 `tablet-layout.md`、`adaptive-xml-reference.md`。

### 站点、事件与播放

- `api.SiteApi`：站点详情/搜索/线路等请求入口；`api.config.VodConfig`：当前站点配置与"站点/配置"查询。
- `model.SiteViewModel`：`detailContent`、`searchContent` 等 LiveData 异步入口，页面只观察结果。
- `bean.Result`/`Vod`/`Flag`/`Episode`：站点数据结构；`SiteViewModel` 返回的 `Result` 中 `Vod` 已带站点信息。
- 事件：`EventBus` + `event.RefreshEvent`（`home`、`category`、`history`、`keep`、`size`、`theme`、`live`、
  `detail`、`player`、`subtitle`、`danmaku` 等）与 `ConfigEvent`；页面刷新通过事件通知，不互相持有引用。
- 播放：`playback.vod.VodPlaybackController`、`VodPlaybackMedia`、`player.PlayerManager`、`service.PlaybackService`、
  `PlaybackActivity`；改动前先读对应 `.agents/docs/` 文档。
- 日志与爬虫调试：应用日志统一用 `log.AppLog`（保留 `android.util.Log` 方法签名，始终写 logcat，
  仅在 `setting.LogSetting` 本地记录开关开启时写入 `log.LogStore`）；不要直接调用 `android.util.Log` 记录业务日志。
  `log.LogStore` 负责有界内存与滚动文件，`log.LogExporter` 生成报告，`log.AppLogAdapter` 捕获 orhanobut Logger 输出；
  爬虫侧 `SpiderDebug.log` 经 Logger 接入；不要静默吞异常。

### 影视资料、字幕与弹幕

- 影视资料统一走 `metadata.MediaMetadataService`（`load`/`refresh`/`prefetch`/`peekCached`/`select`/
  `candidates`/`scrapeState`/`retryProvider`/`setPrimarySource`/`reaggregate`/`saveScrapeConfig`/`resetEntry`/
  `cancel`/`clearCache`），页面会话通过 `tag` 绑定并在销毁时调用 `cancel(tag)`；`clearCache` 在后台取消全部活动任务并清空缓存；
  缓存键、匹配准入、阶段管线、聚合与调度规则见 `media-metadata.md`；不要绕过服务直接请求资料源。
- `metadata.MediaIdentity`：清洗后的片名、季、集、年份与译名/IMDb 预取，字幕与弹幕搜索的预填内容取自它。
- `metadata.TitleDictionary`：双向译名解析；`metadata.ImdbDictionary`：IMDb 编号解析与回写；
  `setting.MediaMetadataSetting`：只读写开关、Key 与缓存天数等偏好；清除缓存由设置页调用异步 `MediaMetadataService.clearCache()`，
  完成后清理 `LibraryRepository` 进程内资料缓存并触发 `RefreshEvent.history()`。
- 字幕：`api.SubtitleApi`、`SubtitleQuery`、`SubtitleServiceSource`、`player.subtitle.ExternalSubtitleOverlay`、
  `SubtitleSetting`、`SubtitleCache`，细节见 `subtitle-style.md`。
- 弹幕：`api.DanmakuApi`、`setting.DanmakuSetting`/`DanmakuConfig`、`player/danmaku/DanmakuFetcher`/
  `DanmakuPlayer`，细节见 `danmaku-mobile.md`。

### 常见需求对照表

| 需求 | 复用已有实现 |
| --- | --- |
| HTTP GET/POST、带 Header 或取消 | `OkHttp.newCall` / `string` / `cancel(tag)` |
| 后台执行、定时、序列任务 | `Task`；主线程回调 `App.post` |
| 解析 JSON 字段 | `Json.safeString/safeObject`、`App.gson()`、`JsonSupport` |
| 读写设置项 | `Prefers` + `setting/*Setting` 类 |
| 繁简转换、标题清洗 | `Trans.t2s` 与目标模块的清洗方法 |
| 摘要、加解密 | `Crypto` |
| URL 解析、拼接、去查询串 | `UriUtil`、`okhttp3.HttpUrl` |
| 下载文件、解压 zip | `Download`、`Archive`、`SubtitleArchive` |
| 日期时间格式 | `Formatters` |
| 图片加载、多 URL 回退、预取 | `ImgUtil` |
| 提示、错误文案 | `Notify`、`Notify.getError` |
| 窗口分档、网格列数 | `AdaptiveWindow`；内容限宽 `ResUtil.capContentWidth` |
| 页面刷新联动 | `RefreshEvent` + `EventBus` |
| 版本号与 User-Agent | `BuildConfig.VERSION_NAME`，不硬编码版本号 |
| 影视资料匹配、缓存、限流 | `MediaMetadataService`、`RequestScheduler`、`TitleDictionary`、`ImdbDictionary` |
| 应用日志记录、查看与导出 | `log.AppLog`、`log.LogStore`、`log.LogExporter`、`ui.activity.LogActivity` |
| 字幕名/语言/压缩包处理 | `SubtitleName`、`SubtitleLanguage`、`SubtitleArchive` |
