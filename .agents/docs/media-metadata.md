# 影视资料补全与详情页展示

## 综述

详情页在现有爬虫数据之外，自动从公开影视资料源补全导演、编剧、制片公司、演员、评分、类型与简介，
结果缓存到本地 Room，并对所有外部请求统一限流、去重、重试与熔断。第一阶段接入 TMDB 与 Bangumi：
TMDB 需要用户在设置中填写 API Key，Bangumi 匿名可用；不内置豆瓣抓取。移动端详情页使用补全结果
升级展示，TV 端不接入详情页 UI 与相关渲染。

## 目录

- 契约与职责边界
- 对外模型与调用
- 数据源与匹配
- 缓存与限流
- 设置项
- 详情页 UI 约束
- 验收

## 细节

### 契约与职责边界

- 数据层与 UI 层通过 `com.fongmi.android.tv.metadata` 的公开类交互，UI 不得直接调用 HTTP、Room 或 Provider。
- 数据层负责：Provider、标题归一化与匹配、Room 缓存、限流调度、设置偏好、设置页。
- UI 层负责：`VideoActivity` 详情区域布局与渲染、字段展示与空值回退、调用 `MediaMetadataService.load`，
  不改动数据层文件。
- 数据层不修改 `app/src/mobile/res/layout*/activity_video.xml` 与 `VideoActivity` 的详情渲染逻辑。
- 所有代码须通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。

### 对外模型与调用

公开包 `com.fongmi.android.tv.metadata`：

- `MediaMetadata`：不可变展示模型，提供 getter：
  `getTitle()`、`getOriginalTitle()`、`getOverview()`、`getPosterUrl()`、`getBackdropUrl()`、
  `getYear()`、`getArea()`、`getGenres()`、`getDirectors()`、`getWriters()`、
  `getProductionCompanies()`、`getCast()`、`getRating()`、`getRatingCount()`、`getRatingSource()`、
  `getContentRating()`、`getRuntimeMinutes()`、`getProvider()`、`getExternalId()`、
  `getAttribution()`、`getFetchedAt()`。
  列表字段永不返回 null；无评分时 `getRating()` 返回 null。
- `CastMember`：`getName()`、`getRole()`、`getAvatarUrl()`（可为 null）。
- `MediaMetadataService`：
  - `public static MediaMetadataService get()`
  - `public void load(Vod vod, Callback callback)`：在后台按标题/年份/类型匹配，命中缓存先回调节点，
    网络刷新后再回调一次；回调在主线程；无数据时回调 null；相同 `vod` 重复请求需 single-flight 去重。
  - `public void cancel(Object tag)`（可选实现，供页面销毁释放回调）。
  - `public interface Callback { void onResult(@Nullable MediaMetadata metadata); }`
- 数据层不得在 `Vod` 上写回网络结果，UI 展示时自行与 `Vod` 现有字段合并：百科字段优先用于展示，
  缺失时回退 `Vod.getName/getYear/getArea/getTypeName/getDirector/getActor/getContent/getPic`。
- UI 需保留现有选集、线路、清晰度、简介等交互；新字段为空时隐藏对应区域，不显示空标题。

### 数据源与匹配

- TMDB：`https://api.themoviedb.org/3`，v3 `api_key` 来自设置 `tmdb_api_key`；按 `Vod.typeName`
  与标题判断 movie/tv，`/search/movie` 或 `/search/tv`（`language=zh-CN`），详情使用
  `append_to_response=credits,external_ids,release_dates,content_ratings`（电影）或
  `aggregate_credits,external_ids,content_ratings`（剧集）；详情图 `https://image.tmdb.org/t/p/w500`。
  必须遵守：署名、缓存不超过 6 个月、商用需另行授权。
- Bangumi：`https://api.bgm.tv`，User-Agent 必须为
  `clevebitr/TV/5.9.8 (Android) (https://github.com/clevebitr/TV)`；搜索用 `/v0/search/subjects`
  （`type` 取动画/三次元，按类型决定），详情 `/v0/subjects/{id}`；优先用于动画/番剧。
- 匹配：标题繁简与符号归一化（复用 `Trans.t2s` 或项目已有工具），去除“第X季/第X集/HD/国语”等尾缀；
  评分加权标题相似度、年份差、类型与地区；低于阈值返回 null；命中后缓存 `provider + externalId`
  映射，后续直接拉详情。
- 图片缺失时返回 null，由 UI 回退 `Vod.getPic()`；简介为空时回退 `Vod.getContent()`。

### 缓存与限流

- Room 新表 `MediaMetadataCache` 或等价实现，字段至少包含：`cacheKey` 主键、`provider`、
  `externalId`、`payloadJson`、`fetchedAt`、`expiresAt`。数据库版本递增并提供 Migration，
  不得清空既有 History/Keep/Site/Config 表；缓存表不参与备份恢复。
- 缓存策略：内存 L1（按 key 的短时 Map）+ Room L2；详情 TTL 默认 14 天（可在设置中调整，最大 180 天），
  搜索结果 TTL 24 小时，空结果/失败缓存 1 小时；支持过期后先返回旧值再后台刷新（stale-while-revalidate）。
- 请求调度：每个 Provider 独立令牌桶与单并发（建议 TMDB 4 req/s、Bangumi 1 req/s），
  全局队列优先级为当前观看 > 手动刷新 > 预取；请求连接/读取超时 8 秒；429 遵循 `Retry-After`，
  5xx/超时指数退避加抖动，最多重试 2 次；连续失败触发短时熔断；相同 key single-flight。
- 未配置 TMDB Key 时跳过 TMDB，不得用空 Key 发起请求；Bangumi 请求失败不得影响详情页其它数据。

### 设置项

- 新增 `setting/MediaMetadataSetting`，偏好键：
  `metadata_enrich_enabled`（默认 true）、`metadata_tmdb_key`（默认空）、`metadata_tmdb_enabled`（默认 true）、
  `metadata_bangumi_enabled`（默认 true）、`metadata_override`（默认 false，false 为仅补空）、
  `metadata_cache_days`（默认 14，范围 1~180）。提供对应 get/put 方法与缓存清理入口。
- 移动端播放设置新增「影视资料」入口页 `SettingMetadataFragment`（`HomeActivity` 位置 7，返回父页 2），
  沿用 `SettingSectionView`/`SettingGroupView`/`SettingItemView` 风格，包含：自动补全开关、
  TMDB Key 编辑（复用 `DialogSingleInputBinding` 安全输入）、数据源开关、优先覆盖开关、缓存天数编辑、
  清除缓存、TMDB 署名声明文本。
- 设置页不得改动详情页布局与渲染代码。

### 详情页 UI 约束

- 目标：移动端视频详情页（竖屏单栏与 `layout-w600dp-land` 双栏 infoPanel）升级，风格克制高级：
  沿用白字深底、Material 3 控件、现有圆角/描边资源与 16dp 边距；不做夸张动效、不使用外部新库。
- 展示内容：标题与年份/地区/类型元信息、评分（分数 + 来源）、导演、编剧、制片公司、演员
  （姓名与角色，水平滚动或网格，不抢选集区）、简介（超长可展开/收起）、来源署名。
  仅显示有数据的分区；加载中不阻塞播放与选集；切换视频/换源时忽略过期回调。
- 数据加载：在 `VideoActivity.renderDetail` 与 `renderVodUpdate` 调用
  `MediaMetadataService.get().load(item, callback)`，UI 线程更新；使用代次/令牌丢弃旧结果；
  `onDestroy` 时取消；合并规则：百科优先，缺失回退 `Vod` 现有字段；设置 `metadata_override=false`
  时仅用百科补空，`true` 时百科覆盖展示字段。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适布局；
  TV leanback 布局与代码不加入这些区块。

### 验收

- 无 API Key 时详情页仍正常展示爬虫原有数据，且不会发起 TMDB 请求。
- 配好 TMDB Key 后打开任意影片/剧集详情，先显示原有数据，随后补全导演、演员、评分、类型、简介；
  断网或接口失败时回退原有展示且无崩溃、无重复请求风暴。
- Bangumi 对动画条目有效；相同条目二次打开命中缓存不再发网络请求；设置中可清缓存、关自动补全、
  调缓存天数；移动端竖屏、大屏双栏和 leanback 编译均通过。
