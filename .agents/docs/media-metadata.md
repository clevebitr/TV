# 影视资料补全与详情页展示

## 综述

详情页在现有爬虫数据之外，自动从公开影视资料源补全导演、编剧、制片公司、演员、评分、热门短评、类型与简介，
结果缓存到本地 Room，并对所有外部请求统一限流、去重、重试与熔断。免 Key 源默认启用：
Bangumi、AniList（动画）、TVmaze（剧集）、Wikidata/维基（通用兜底）、豆瓣非官方接口（中文资料）；
TMDB 保留为可选高优先源，仅在用户填写 API Key 后参与。英文源结果在写入缓存前自动汉化
（标题、简介、类型），人名保留原文。移动端详情页使用补全结果升级展示，TV 端不接入详情页 UI 与相关渲染。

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
- UI 层负责：`VideoActivity` 详情区域布局与渲染、字段展示与空值回退、调用 `MediaMetadataService` 的
  `load` / `refresh` / `candidates` / `select`；新增字段与面板只改移动端布局与渲染代码。
- 数据层负责候选汇总、匹配与锁定缓存，不修改 `activity_video.xml` 与渲染顺序。
- 所有代码须通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。

### 对外模型与调用

公开包 `com.fongmi.android.tv.metadata`：

- `MediaMetadata`：不可变展示模型，提供 getter：
  `getTitle()`、`getOriginalTitle()`、`getOverview()`、`getPosterUrl()`、`getBackdropUrl()`、
  `getYear()`、`getArea()`、`getGenres()`、`getDirectors()`、`getWriters()`、
  `getProductionCompanies()`、`getCast()`、`getComments()`、`getRating()`、`getRatingCount()`、`getRatingSource()`、
  `getContentRating()`、`getRuntimeMinutes()`、`getProvider()`、`getExternalId()`、
  `getAttribution()`、`getFetchedAt()`。
  列表字段永不返回 null；无评分时 `getRating()` 返回 null。
- `CastMember`：`getName()`、`getRole()`、`getAvatarUrl()`（可为 null）。
- `MediaComment`：`getAuthor()`、`getContent()`、`getRating()`（1~5 星，可为 null）、`getTime()`、`getVotes()`；
  当前仅豆瓣短评提供，其余数据源返回空列表。
- `MediaCandidate`：选择面板条目，提供 `getProvider()`、`getSource()`、`getExternalId()`、`getMediaType()`、
  `getTitle()`、`getOriginalTitle()`、`getYear()`、`getArea()`。
- `MediaMetadataService`：
  - `public static MediaMetadataService get()`
  - `public void load(Vod vod, Callback callback)`：在后台按标题/年份/类型匹配，命中缓存先回调节点，
    网络刷新后再回调一次；回调在主线程；无数据时回调 null；相同 `vod` 重复请求需 single-flight 去重。
  - `public void refresh(Vod vod, Callback callback)`：清掉该条目的搜索、映射与未命中缓存后重新匹配，
    并排除上一次命中的候选；若已手动锁定，则只重拉该条目的详情。
  - `public void candidates(Vod vod, CandidatesCallback callback)` / `candidates(Vod vod, String keyword, CandidatesCallback callback)`：
    并行搜索全部启用数据源；**每个源返回后立即回调一次累计结果**（去重、中文源优先），
    全部源返回后再回调一次 `onComplete()`，供 UI 增量渲染；
    传入关键词时按 `VodQuery.fromKeyword` 构造查询（沿用类型与动画标记，年份与季号取关键词中的值，不限制地区）。
  - `public void select(Vod vod, MediaCandidate candidate, Callback callback)`：写入手动锁定与映射后拉详情。
  - `public void cancel(Object tag)`（可选实现，供页面销毁释放回调）。
  - `public interface Callback { void onResult(@Nullable MediaMetadata metadata); }`、
    `public interface CandidatesCallback { void onResult(List<MediaCandidate> candidates); }`
- 数据层不得在 `Vod` 上写回网络结果，UI 展示时自行与 `Vod` 现有字段合并：百科字段优先用于展示，
  缺失时回退 `Vod.getName/getYear/getArea/getTypeName/getDirector/getActor/getContent/getPic`。
- UI 需保留现有选集、线路、清晰度、简介等交互；新字段为空时隐藏对应区域，不显示空标题。

### 数据源与匹配

- 多源顺序：按类型分主源串行回退，命中即停。动画 `Bangumi → AniList → TMDB → 豆瓣 → Wikidata`；
  剧集 `TMDB → TVmaze → 豆瓣 → Wikidata`；电影 `TMDB → 豆瓣 → Wikidata`。TMDB 未配置 Key 时直接跳过。
- 分季：`VodQuery` 从标题/备注解析季号（第N季 / 第八季 / Season N / S0N，取不到为 0）；评分时季号相同加分、不同重罚，
  有季号查询优先带季号的条目（如豆瓣的分季条目）。
- 季级详情：剧集命中且季号 > 0 时，TMDB 追加 `/tv/{id}/season/{n}`（zh-CN）、TVmaze 追加 `/shows/{id}/seasons`，
  用季简介、季海报、首播年（与 TMDB 季评分）覆盖整部剧字段，其余沿用剧集；季号参与详情缓存键
  （`detail:provider:externalId[:sN]`）与 `MediaMetadata.getSeason()`。
- 中文转英文：TVmaze 不认中文关键词，先由 `WikidataTitle` 走 Wikidata `wbsearchentities` + `wbgetentities`
  取英文标签，带 `VodQuery.withAlias` 别名按原名搜索；解析失败或无结果时回落原关键词。
- TMDB：`https://api.themoviedb.org/3`，v3 `api_key` 来自设置 `tmdb_api_key`；按 `Vod.typeName`
  与标题判断 movie/tv，`/search/movie` 或 `/search/tv`（`language=zh-CN`），详情使用
  `append_to_response=credits,external_ids,release_dates,content_ratings`（电影）或
  `aggregate_credits,external_ids,content_ratings`（剧集）；详情图 `https://image.tmdb.org/t/p/w500`。
  必须遵守：署名、缓存不超过 6 个月、商用需另行授权。
- Bangumi：`https://api.bgm.tv`，User-Agent 必须为
  `clevebitr/TV/5.9.8 (Android) (https://github.com/clevebitr/TV)`；搜索用 `/v0/search/subjects`
  （`type` 取动画/三次元，按类型决定），详情 `/v0/subjects/{id}`；优先用于动画/番剧。
- AniList：`https://graphql.anilist.co` GraphQL，免 Key，仅动画；搜索 `Page.media(search, type: ANIME)`，
  详情 `Media(id)` 取标题组、简介、制作公司、`staff`（导演/编剧）与 `characters`（声优与角色）；
  评分 `averageScore / 10`，`format=MOVIE` 视为电影。
- TVmaze：`https://api.tvmaze.com`，免 Key；`/search/shows?q=` 搜索，`/shows/{id}?embed[]=cast` 取详情与演员；
  仅处理剧集，简介去除 HTML；需按 CC BY-SA 署名。
- Wikidata：`https://www.wikidata.org/w/api.php`，免 Key，CC0；`wbsearchentities` 搜索后以 `wbgetentities`
  取标签与 `P31`（按常见影视类 QID 过滤电影/剧集）、`P577` 年份；详情取 `P57/P58/P161/P136/P495/P272/P2047/P18`
  并经 `wbgetentities` 解析实体标签，`sitelinks.zhwiki` 存在时取 `zh.wikipedia.org` 摘要作简介。
  Wikimedia 域名在部分网络环境不可达，故置于各类型末尾兜底。
- 豆瓣（非官方）：`movie.douban.com/j/subject_suggest?q=` 搜索，`m.douban.com/rexxar/api/v2/{movie|tv}/{id}`
  取详情，需移动端 UA 与 `Referer`；接口无官方保障，失败时交由后续源处理。
  详情成功后再取其 `/{movie|tv}/{id}/interests?count=5&order_by=hot` 作为热门短评，
  短评请求失败或解析为空只回落为空列表，不影响详情返回。
- 匹配：标题繁简与符号归一化（复用 `Trans.t2s` 或项目已有工具），去除“第X季/第X集/HD/国语”等尾缀；
  评分加权标题相似度、年份差、类型与地区；低于阈值返回 null；命中后缓存 `provider + externalId`
  映射，后续直接拉详情。
- 图片缺失时返回 null，由 UI 回退 `Vod.getPic()`；简介为空时回退 `Vod.getContent()`。

### 自动汉化

- `MetadataTranslator` 在详情写入缓存前处理：标题与简介走 MyMemory 免 Key 接口
  （`api.mymemory.translated.net/get`，`langpair=en|zh-CN`），类型优先查内置英文→中文词典，
  未命中再走同一接口；导演、编剧、演员、公司等人名与专有名词保留原文。
- 仅在文本"含拉丁字母且不含汉字"时翻译；长简介按段落与 450 字符分块串行请求后拼接；
  请求失败或返回额度警告时保留原文，不影响详情返回。
- 翻译结果随 `MediaMetadata` 一并写入 Room 详情缓存，同一 `provider + externalId` 只翻一次；
  内存另有 256 条文本级 LRU 去重。翻译前先回调一次原文，翻译完成后再回调译文，
  避免翻译耗时阻塞详情展示。关闭设置项 `metadata_translate_enabled` 时清空缓存并跳过翻译。

### 加载状态提示

- 详情页影视资料区顶部提供 `statusRow`：加载时显示进度圈与「正在加载影视资料…」，
  未命中时显示「未找到匹配的影视资料，点击重试」，点击后以 `MANUAL` 优先级重新请求；
  自动补全关闭时不显示提示。已有缓存结果时不再显示加载态。
- 资料区底部的 `footerRow` 展示署名与「刷新」「选择资料」按钮，长按资料区（含署名文本）或点击刷新按钮
  都会以 `MANUAL` 优先级重新匹配，并显示「正在刷新影视资料…」状态；刷新失败回到重试提示。
- 未匹配时自动弹出 `MetadataSelectDialog`（每个条目自动弹一次，刷新后允许再弹），点击「选择资料」随时可再次打开；
  面板顶部有片名输入框与搜索按钮（默认填当前条目名，可改关键词重搜），并行拉取各源候选，选中后锁定并拉详情。

### 缓存与限流

- Room 新表 `MediaMetadataCache` 或等价实现，字段至少包含：`cacheKey` 主键、`provider`、
  `externalId`、`payloadJson`、`fetchedAt`、`expiresAt`。数据库版本递增并提供 Migration，
  不得清空既有 History/Keep/Site/Config 表；缓存表不参与备份恢复。
- 缓存策略：内存 L1（按 key 的短时 Map）+ Room L2；详情 TTL 默认 14 天（可在设置中调整，最大 180 天），
  搜索结果 TTL 24 小时，空结果/失败缓存 1 小时；支持过期后先返回旧值再后台刷新（stale-while-revalidate）。
- 手动锁定：`kind=lock`、键 `lock:<queryKey>`，不过期；自动匹配、刷新均优先使用锁定条目且不回退其它源，
  直到用户重新选择或清空缓存。
- 请求调度：每个 Provider 独立令牌桶与单并发（建议 TMDB 4 req/s、Bangumi 1 req/s），
  全局队列优先级为当前观看 > 手动刷新 > 预取；请求连接/读取超时 8 秒；429 遵循 `Retry-After`，
  5xx/超时指数退避加抖动，最多重试 2 次；连续失败触发短时熔断；相同 key single-flight。
- 未配置 TMDB Key 时跳过 TMDB，不得用空 Key 发起请求；Bangumi 请求失败不得影响详情页其它数据。

### 设置项

- 新增 `setting/MediaMetadataSetting`，偏好键：
  `metadata_enrich_enabled`（默认 true）、`metadata_tmdb_key`（默认空）、`metadata_tmdb_enabled`（默认 true）、
  `metadata_bangumi_enabled`、`metadata_anilist_enabled`、`metadata_tvmaze_enabled`、`metadata_wikidata_enabled`、
  `metadata_douban_enabled`、`metadata_translate_enabled`（均默认 true）、
  `metadata_override`（默认 false，false 为仅补空）、
  `metadata_cache_days`（默认 14，范围 1~180）。提供对应 get/put 方法与缓存清理入口。
- 移动端播放设置新增「影视资料」入口页 `SettingMetadataFragment`（`HomeActivity` 位置 7，返回父页 2），
  沿用 `SettingSectionView`/`SettingGroupView`/`SettingItemView` 风格，包含：自动补全开关、
  TMDB Key 编辑（复用 `DialogSingleInputBinding` 安全输入）、各数据源开关、优先覆盖开关、缓存天数编辑、
  清除缓存、汇总署名声明文本 `metadata_attribution`。
- 设置页不得改动详情页布局与渲染代码。
- 汉化开关位于「常规」分组，署名声明补充机器翻译来源 MyMemory。

### 详情页 UI 约束

- 目标：移动端视频详情页（竖屏单栏与 `layout-w600dp-land` 双栏 infoPanel）升级，风格克制高级：
  沿用白字深底、Material 3 控件、现有圆角/描边资源与 16dp 边距；不做夸张动效、不使用外部新库。
- 展示内容：标题与年份/地区/类型元信息、评分（分数 + 来源）、导演、编剧、制片公司、演员
  （姓名与角色，水平滚动或网格，不抢选集区）、短评、简介（超长可展开/收起）、来源署名。
- 短评区位于演员区与署名行之间，默认只显示前 2 条，超过时由尾部按钮在「展开全部短评/收起」间切换；
  单条展示星级、作者、正文（最多 4 行）、日期与有用数，切换条目时回到折叠态。
- 竖屏详情页把线路、画质、选集三个选择区放在影视资料区（含评分）之前，标题与元信息之后；宽屏双栏保持不变。
  仅显示有数据的分区；加载中不阻塞播放与选集；切换视频/换源时忽略过期回调。
- 数据加载：在 `VideoActivity.renderDetail` 与 `renderVodUpdate` 调用
  `MediaMetadataService.get().load(item, callback)`，UI 线程更新；使用代次/令牌丢弃旧结果；
  `onDestroy` 时取消；合并规则：百科优先，缺失回退 `Vod` 现有字段；设置 `metadata_override=false`
  时仅用百科补空，`true` 时百科覆盖展示字段。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适布局；
  TV leanback 布局与代码不加入这些区块。

### 验收

- 无 API Key 时仍可通过免 Key 源补全资料，且不会发起 TMDB 请求；TMDB 开关或 Key 为空时不进入其队列。
- 配好 TMDB Key 后打开任意影片/剧集详情，先显示原有数据，随后补全导演、演员、评分、类型、简介；
  断网或接口失败时回退原有展示且无崩溃、无重复请求风暴。
- 豆瓣命中时详情页展示热门短评，折叠/展开正常；短评接口失败时评分与其余资料照常展示。
- 点刷新会重新匹配并跳过上次结果；匹配不到时自动弹候选面板，手动选定后再刷新不会被自动匹配覆盖。
- 剧集标题带季号（如「嗜血法医 第八季」）时，TMDB/TVmaze 命中后详情换成该季的简介、海报与首播年；
  美剧中文名能经 Wikidata 转英文原名在 TVmaze 命中（网络不可达时回落原关键词）；
  候选面板各源结果先回先显，不用等最慢的源。
- Bangumi/AniList 对动画条目有效，TVmaze 对剧集有效，豆瓣与 Wikidata 作为中文条目兜底；相同条目二次打开命中缓存不再发网络请求；设置中可清缓存、关自动补全、
  调缓存天数；移动端竖屏、大屏双栏和 leanback 编译均通过。
