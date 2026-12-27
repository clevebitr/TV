# 影视资料补全与详情页展示

## 综述

详情页在现有爬虫数据之外，自动从公开影视资料源补全导演、编剧、制片公司、演员、评分、热门短评、类型与简介，
结果缓存到本地 Room，并对所有外部请求统一限流、去重、重试与熔断。免 Key 源默认启用：
Bangumi、AniList（动画）、TVmaze（剧集）、Wikidata/维基（通用兜底）、豆瓣非官方接口（中文资料）；
TMDB 与 OMDb 为可选高优先源，仅在用户填写各自 API Key 且开关开启时参与。英文源结果在写入缓存前自动汉化
（简介、类型），标题与人名保留原文。移动端详情页使用补全结果升级展示，TV 端不接入详情页 UI 与相关渲染。

## 目录

- 契约与职责边界
- 对外模型与调用
- 数据源与匹配
- 能力模型与任务编排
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
  `getContentRating()`、`getRuntimeMinutes()`、`getProvider()`、`getExternalId()`、`getImdbId()`、
  `getAttribution()`、`getFetchedAt()`。
  列表字段永不返回 null；无评分时 `getRating()` 返回 null；`getImdbId()` 未解析到时返回空串。
- `CastMember`：`getName()`、`getRole()`、`getAvatarUrl()`（可为 null）。
- `MediaComment`：`getAuthor()`、`getContent()`、`getRating()`（1~5 星，可为 null）、`getTime()`、`getVotes()`；
  当前仅豆瓣短评提供，其余数据源返回空列表。
- `MediaCandidate`：选择面板条目，提供 `getProvider()`、`getSource()`、`getExternalId()`、`getImdbId()`、`getMediaType()`、
  `getTitle()`、`getOriginalTitle()`、`getYear()`、`getArea()`；`getImdbId()` 未知时为空串。
- `MetadataCapability`（枚举）：Provider 能力声明，取值为 `REVIEWS`、`EPISODES`、`EPISODE_STILLS`、`IMDB_ID`、
  `ASYNC_ENHANCEMENT`，供编排器、聚合与来源面板判断来源能做什么，不按类型零散判断。
- `MetadataProviderInfo`：指定源重试面板条目，提供 `getProviderId()`、`getSourceName()`、`getState()`
  （`AVAILABLE`/`DISABLED`/`MISSING_KEY`）、`getCapabilities()`、`isLastFailed()`、`isSelectable()`；
  状态由来源的开关、Key 配置与可用性推导，上次失败由编排器的失败来源记录提供。
- `MediaMetadataService`：
  - `public static MediaMetadataService get()`
  - `public void load(Vod vod, Callback callback)`：在后台按标题/年份/类型匹配，命中缓存先回调节点，
    网络刷新后再回调一次；回调在主线程；无数据时回调 null；相同 `vod` 重复请求需 single-flight 去重。
  - `public void refresh(Vod vod, Callback callback)`：优先重拉当前主源的详情并重新聚合补位，不换源（换源用「选择资料」）：
    已手动锁定时只重拉锁定条目的详情；否则先用 `findCachedDetail` 找当前已有的映射与详情，找到就直接强制拉网络并聚合；
    只有找不到当前主源时才清掉该条目的搜索、映射与未命中缓存后重新匹配（`prepareRefresh` 只清 map/search/miss，不再排除旧候选）；
    刷新不清条目级映射 `itemmap`，保证当前来源与锁定条目可用。
    同 key 操作正在进行时先丢弃旧操作再重建，不复用旧结果。
  - `public void prefetch(Vod vod, Callback callback)`：预取，以最低优先级 `PREFETCH` 发起。
  - `public void candidates(Vod vod, CandidatesCallback callback)` / `candidates(Vod vod, String keyword, CandidatesCallback callback)`：
    并行搜索全部启用数据源；**每个源返回后立即回调一次累计结果**，全部源返回后再回调一次 `onComplete()`
    供 UI 增量渲染；增量结果按到达顺序只追加首次出现的条目，已显示的 item 不再重排或被后返回来源替换，
    避免多源先后返回时列表跳动覆盖；增量回调带自增版本号，过时的异步回调被丢弃；
    去重键同时纳入标题与英文原名的归一化结果，中英文同一条目不重复；
    传入关键词时按 `VodQuery.fromKeyword` 构造查询（沿用类型与动画标记，年份与季号取关键词中的值，不限制地区）；
    `CandidatesCallback.onFailedSources` 随增量回调提供请求失败的来源名，面板据此提示「部分来源请求失败」，
    与来源正常返回但无结果区分开。
  - `public void select(Vod vod, MediaCandidate candidate, Callback callback)`：写入手动锁定与映射（同时写条目级
    `itemlock`/`itemmap`，`itemKey` 为空时跳过条目级写入）后拉详情。
  - `public void retryFrom(Vod vod, String providerId, Callback callback)`：指定源重试，只刷新该来源的搜索、映射、
    未命中缓存与对应详情，其它来源缓存不受影响；开始前删除该条目的 `itemmap`（保留 `itemlock`），成功后由详情写回；
    该来源优先且失败可回落其它来源，成功后写入随详情 TTL 过期的主源偏好，不做永久锁定；
    没有任何结果时不回调 null（UI 保留当前展示），只通过 `Callback.onFailed` 回报失败。
  - `public List<MetadataProviderInfo> providers(Vod vod)` / `public String sourceName(String providerId)`：
    供指定源重试面板与重试加载提示使用。
  - `public void cancel(Object tag)`（可选实现，供页面销毁释放回调）。
  - `public interface Callback { void onResult(@Nullable MediaMetadata metadata); default void onSupplementing(); default void onSupplementFinished(); default void onFailed(List<String> sources); }`、
  `onSupplementing/onSupplementFinished` 用于详情页在多源聚合补位阶段展示与收起状态提示，`onFailed` 在无资料、
  关键字段补全失败（仍有缺口且存在失败来源）或指定源重试失败时回调失败来源名，已展示的旧资料保持不变；
    `public interface CandidatesCallback { void onResult(List<MediaCandidate> candidates); }`
- 数据层不得在 `Vod` 上写回网络结果，UI 展示时自行与 `Vod` 现有字段合并：百科字段优先用于展示，
  缺失时回退 `Vod.getName/getYear/getArea/getTypeName/getDirector/getActor/getContent/getPic`。
- UI 需保留现有选集、线路、清晰度、简介等交互；新字段为空时隐藏对应区域，不显示空标题。

### 数据源与匹配

- 多源顺序：按类型分主源串行回退，命中即停；顺序由 `MetadataEnrichmentPolicy.primaryOrder` 统一定义。动画
  `Bangumi → AniList → TMDB → OMDb → 豆瓣 → Wikidata`；
  剧集 `TMDB → OMDb → TVmaze → 豆瓣 → Bangumi → Wikidata`（Bangumi 走 type=6 三次元条目，兜底韩剧、日剧与国产剧）；
  电影 `TMDB → OMDb → 豆瓣 → Wikidata`。TMDB/OMDb 未配置 Key 或开关关闭时直接跳过。
- 分季：`VodQuery` 从标题/备注解析季号（第N季 / 第八季 / Season N / S0N，取不到为 0）；评分时季号相同加分、不同重罚，
  有季号查询优先带季号的条目（如豆瓣的分季条目）。
- 季级详情：剧集命中且季号 > 0 时，TMDB 追加 `/tv/{id}/season/{n}`（zh-CN）、TVmaze 追加 `/shows/{id}/seasons`，
  用季简介、季海报、首播年（与 TMDB 季评分）覆盖整部剧字段，其余沿用剧集；季号参与详情缓存键
  （`detail:v4:provider:externalId[:sN]`）与 `MediaMetadata.getSeason()`；读写详情缓存与发详情请求统一用
  有效季号（映射自带季号 > 0 就用它，否则沿用查询季号，`select()` 写入的映射季号同理），保证读写键一致。
- 统一身份信息：`MediaIdentity`（`metadata` 包公开类）在打开详情或开始播放时由 `Vod`/播放元数据构建，
  一次性准备清洗后的片名、季号、集号、年份，并按主关键词语言调用 `TitleDictionary` 预取对应方向译名
  （中文→外文原名或非汉字→中文译名，结果写入本地别名缓存）；
  启用 OMDb 且配置 Key 时，同时由 `ImdbDictionary` 按需预取 IMDb 编号（`getImdbId()`，缓存为 `imdb:v1`）；
  未启用 OMDb 时不自动预取，其他依赖 IMDb 的 fetcher 可在需要时调用 `ImdbDictionary`。
  IMDb 编号解析顺序为：标题/备注/站点 ID 内嵌 `tt` 编号 → OMDb 搜索（配置 Key 时）→ TMDB → TVmaze → Wikidata → 豆瓣
  （建议接口定位 subject 后读取条目页 `IMDb: ttXXXX`，带合理 UA/Referer，遵守 0.5 req/s 限流，反爬或失败安静回落）；
  任一来源详情已解析到 IMDb 编号（TMDB/TVmaze/Wikidata/OMDb/豆瓣接口字段）都会经 `ImdbDictionary.remember`
  回写 `imdb:v1` 缓存并同步写入 `MediaMetadata.imdbId`，供后续页面及 fetcher 复用。
  年份取自 `Vod.getYear()`（取不到再回退标题），与 `VodQuery` 口径一致；集号兼容 `S01E02`、`第N集`（含中文数字）、
  `EP03` 与裸数字；`prepare()` 以 `PREFETCH` 最低优先级触发预取，调用线程不做任何缓存或网络 I/O；
  字幕搜索与弹幕搜索的预填内容（片名、季、集）均取自该对象，剧集不再把「第X季」带进搜索词。
- 双语别名与回退：`TitleDictionary` 正向解析豆瓣 `sub_title`（标题相似度 ≥ 0.9）→ Wikidata → TMDB，
  别名需包含拉丁、韩文、假名、西里尔等可检索文字（纯中文译名不采用）；反向非汉字主关键词按
  Wikidata 中文标签 → TMDB `zh-CN` 结果 → 豆瓣 suggest 中文标题解析，别名需含汉字且纯中文并与主关键词归一化不等。
  解析带查询年份与媒体类型上下文（新增带 year/mediaType 重载，旧调用按 0 与空串）：豆瓣 suggest 正反向仅按条目
  `year` 过滤（年份差 > 1 跳过；suggest 的 `type` 恒为 `movie` 不能区分剧集，不参与过滤），TMDB 结果按
  `media_type` 与 `release_date`/`first_air_date` 年份过滤；反向 TMDB 保留原名与主关键词归一化相似度 ≥ 0.9 校验，
  首条类型一致且年份差 ≤ 1（或任一方缺年份）的兼容结果可直接采用。
  编排器统一双语搜索：主语言先搜，返回空或按准入规则筛不出可用候选时才用 `VodQuery.withAlias` 带别名回退一次，
  正反向共用同一逻辑，最多两轮不递归；主语言命中时不解析别名也不发第二轮请求。
  同一次加载或候选面板请求内的别名解析由编排器共享 single-flight，每个操作只解析一次，成功、空结果与失败结果都在本次操作内共享给所有来源，
  避免未命中条目在主链逐个来源回退时重复走解析链或重复等待超时；跨操作仍只缓存成功与确认无别名的空结果，本次失败不持久化。
  TVmaze 不再在 Provider 内解析别名，首位候选兜底提分改用查询上的显式别名搜索标记并记索引命中，
  避免把仅带别名的普通查询当成别名命中；如「梦响年代」→ 韩文 `천천히 강렬하게` → TVmaze `Tantara`。
- 类型兜底：站点分类/备注没有剧集信号但 `Vod.getFlags()` 存在多条分集时按剧集处理，避免《梦响年代》这类条目被判成电影而跳过 TVmaze；
  TvMaze 对韩文/日文假名等非拉丁原名（无论来自别名还是关键词本身）首位候选兜底提分。
- 单季兜底：剧集未明确季号但资料源响应里只有一个正季号时（多数韩剧/迷你剧），自动按该季拉取分集资料。
  详情缓存、搜索/映射/未命中缓存键均带版本号，解析规则调整后旧缓存自动失效重拉。
- 剧照加载降级：`ImgUtil.load` 支持失败回调并在 `onResourceReady` 校验图片尺寸（<32px 视为代理占位图失败），
  Glide 使用 6 秒超时的独立 OkHttp 客户端；选集卡片另有 8 秒看门狗，请求被取消/排队/无回调时也隐藏剧照回退为固定宽度文字卡片
  （不再改宽度以免 ConstraintLayout 0dp 文本塌陷）；失败 URL 缓存 5 分钟；预取限制为前 6 张。
- 双向译名解析：`TitleDictionary` 正反向共用 2.5 秒整链超时与后台执行（主线程零 I/O，回调仍用 `AtomicBoolean`
  保证只回调一次），结果缓存为 `kind=alias`（30 天）；别名键按方向与年份区分，正向 `alias:v4:out:<normalized>:<year>`、
  反向 `alias:v4:in:<normalized>:<year>`（年份未知按 0），归一化后为空的片名不写键；仅在 HTTP 成功且确认无别名时写 6 小时空结果负缓存，
  网络失败、调度器失败或未配置 TMDB Key 时不写；供 `MediaIdentity.prepare` 按主关键词语言与自身年份预取（媒体类型传空）、
  编排器按查询年份与媒体类型回退，以及字幕搜索复用，字幕/弹幕等既有外部调用的正向语义保持不变。
- TMDB：`https://api.themoviedb.org/3`，v3 `api_key` 来自设置 `tmdb_api_key`；按 `Vod.typeName`
  与标题判断 movie/tv，`/search/movie` 或 `/search/tv`（`language=zh-CN`），详情使用
  `append_to_response=credits,external_ids,release_dates,content_ratings,reviews`（电影）或
  `aggregate_credits,external_ids,content_ratings,reviews`（剧集）；`reviews.results` 前 5 条解析为短评
  （`author`/`content`/`created_at`，评分 `author_details.rating` 由 10 分制折算为 1~5 星，正文截断至 500 字）；
  详情图 `https://image.tmdb.org/t/p/w500`。详情 `external_ids.imdb_id` 写入 `MediaMetadata.imdbId`
  并回写 `ImdbDictionary` 缓存。必须遵守：署名、缓存不超过 6 个月、商用需另行授权。
- OMDb：`https://www.omdbapi.com/`，需用户在设置中填写 `metadata_omdb_key` 并保持 `metadata_omdb_enabled` 开启，
  仅填 Key 后参与自动补全与手动候选；OMDb fetcher 与 `VodQuery.imdbId` 共享 `ImdbDictionary` 预处理结果：
  内嵌 `ttxxxxxxx` → 豆瓣 → TMDB → TVmaze → Wikidata P345 均未命中时才使用 OMDb 搜索兜底
  （中文标题先经 `TitleDictionary` 解析英文名，别名回退已由 ImdbDictionary 内部完成，编排器不再叠加第二轮回退）；
  找到编号后 OMDb 直接用 `i={imdbID}&plot=full` 拉取详情，
  不再依赖搜索接口返回候选，详情返回的 `imdbID` 写入 `MediaMetadata.imdbId` 并回写 `ImdbDictionary` 缓存；映射
  `Title/Plot/Poster/Year/Country/Genre/Director/Writer/Production/Actors/Runtime/Rated/imdbRating/imdbVotes`，
  IMDb 评分与票数写入 `rating/ratingCount/ratingSource="IMDb"`，无短评、无分集剧照；无 Key 不发请求。
  该源在 `RequestScheduler` 使用独立令牌桶 0.5 req/s 与单并发。
  本地每日额度保护：按自然日与 Key 维度在 `Prefers` 记录 `metadata_omdb_quota_date/count/key`
  （线程安全写入），免费额度 1000 次/天预留 50 次余量，达到 950 次即停止发新请求并记警告日志、回调失败；
  包含 `test`/`demo`/`mock`/`sample` 字样或长度不足 8 位的明显测试 Key 不计入额度，不影响测试调用。
  接口返回 `Invalid API key!` 时标记该 Key 无效并本地短路，返回 `Request limit` 时直接记为当日额度耗尽；
  HTTP 401/403 交由 `RequestScheduler` 该 Provider 独立熔断，避免反复请求且不影响其它 Provider。
- Bangumi：`https://api.bgm.tv`，User-Agent 必须为
  `clevebitr/TV/5.9.8 (Android) (https://github.com/clevebitr/TV)`；搜索用 `/v0/search/subjects`
  （`type` 取动画/三次元，按类型决定），详情 `/v0/subjects/{id}`；优先用于动画/番剧。
  详情成功后再取 `https://next.bgm.tv/p1/subjects/{id}/comments?limit=5&offset=0` 的吐槽箱作短评，
  `user.nickname`、`comment`、`rate`（10 分制折半）、`updatedAt` 解析为 `MediaComment`，失败时回落为空列表。
- AniList：`https://graphql.anilist.co` GraphQL，免 Key，仅动画；搜索 `Page.media(search, type: ANIME)`，
  详情 `Media(id)` 取标题组、简介、制作公司、`staff`（导演/编剧）与 `characters`（声优与角色）；
  评分 `averageScore / 10`，`format=MOVIE` 视为电影；同一详情查询附带
  `reviews(perPage: 5, sort: RATING_DESC)`，正文为空用 `summary` 兜底，`score / 20` 折算为 1~5 星，
  `createdAt` 转 `yyyy-MM-dd`，`rating` 作为有用数。
- TVmaze：`https://api.tvmaze.com`，免 Key；`/search/shows?q=` 搜索，`/shows/{id}?embed[]=cast` 取详情与演员；
  仅处理剧集，简介去除 HTML；详情 `externals.imdb` 写入 `MediaMetadata.imdbId` 并回写 `ImdbDictionary` 缓存；需按 CC BY-SA 署名。
- Wikidata：`https://www.wikidata.org/w/api.php`，免 Key，CC0；`wbsearchentities` 搜索后以 `wbgetentities`
  取标签与 `P31`（按常见影视类 QID 过滤电影/剧集）、`P577` 年份；详情取 `P57/P58/P161/P136/P495/P272/P2047/P18/P345`
  并经 `wbgetentities` 解析实体标签，`P345` 写入 `MediaMetadata.imdbId` 并回写 `ImdbDictionary` 缓存，
  `sitelinks.zhwiki` 存在时取 `zh.wikipedia.org` 摘要作简介。
  Wikimedia 域名在部分网络环境不可达，故置于各类型末尾兜底。
- 豆瓣（非官方）：`movie.douban.com/j/subject_suggest?q=` 搜索（候选的 `originalTitle` 取 `sub_title` 并参与标题评分），`m.douban.com/rexxar/api/v2/{movie|tv}/{id}`
  取详情，需移动端 UA 与 `Referer`；接口无官方保障，失败时交由后续源处理。详情 JSON 当前不含 `imdb_id`，
  `ImdbDictionary` 的豆瓣来源改用建议接口定位 subject 后读取 `movie.douban.com/subject/{id}/` 条目页中的
  `IMDb: ttXXXX`（桌面 UA + 站内 Referer，失败安静回落）；若详情 JSON 自带 `imdb_id/imdb/info` 也一并解析。
  详情采用「基础先行 + 增强异步」：基础详情解析完成立即回调 `onResult` 展示首屏，短评、演职员与剧照作为增强请求
  在后台队列继续执行，每项有数据后经 `MetadataProvider.DetailCallback.onEnhanced` 回传（默认方法，旧 Provider 无需实现）；
  `MetadataProvider.hasAsyncEnhancement()` 标识异步增强来源，全部增强结束后回调 `onEnhancementFinished()` 供聚合等待；
  Service 将增强结果并回当前详情、写回详情缓存并再次回调 UI，晚到增强不会覆盖已翻译字段与其它源补位字段，
  增强请求失败或为空只忽略对应项，不影响基础详情。
  增强内容：`/{movie|tv}/{id}/interests?count=5&order_by=hot` 作为热门短评；演员列表非空时取
  `/{movie|tv}/{id}/celebrities` 读取 `latin_name`、`character` 与头像，中文名与拉丁原名以
  `CastMember.name / CastMember.originalName` 分开保存并在演员卡片分两行展示，原生英文名不重复对照；
  演职员表请求失败时保留基础详情演员列表。豆瓣海报、演员头像与剧照统一追加
  `@Referer=https://m.douban.com/`，避免 `*.doubanio.com` 因缺少站内 Referer 返回 418。仅当类型为剧集且
  `episodes_count > 0` 时才请求 `/{tv}/{id}/photos?start=0&count=min(episodes_count,50)`（避免非剧集、
  无集数或不需要剧照的无谓请求），取 `image.normal/large/small.url` 按 `position` 升序映射为第 1..N 集
  `EpisodeInfo` 剧照，图片地址追加 `@Referer=https://m.douban.com/` 规避豆瓣图床 418；
  照片请求失败或为空只忽略剧照增强，不阻塞基础详情与其他增强请求。增强结果随详情缓存复用，二次打开不再重复请求。
- 匹配：标题繁简与符号归一化（复用 `Trans.t2s` 或项目已有工具，并在归一化时先 NFD 分解剔除组合音标再 NFC 合成，
  使 Pokémon 与 Pokemon 等价且不分解韩文音节、不做音译），去除“第X季/第X集/HD/国语”等尾缀；
  中文字幕类字样排在「中字」之前剔除，避免残留单字；hd/bd/1080p/720p/480p/2160p/4k/8k/tc/ts 等拉丁缩写
  按词边界剔除，不会把 The Witcher、Watchmen 这类单词从中间切开；
  评分加权标题相似度（同时看标题与英文原名）、年份差、类型与地区；命中后缓存 `provider + externalId` 映射，后续直接拉详情。
- 条目身份与查询键：`VodQuery` 记录由 `Vod.getSite().getKey()`、`Vod.getId()` 与 `VodConfig.getCid()` 组成的
  `itemKey`（`siteKey|vodId|cid`，任一缺失为空）与表示类型名非空的 `typeKnown`，`withAlias`/`withSeason`/`withImdbId`
  保留两字段；`query.key` 口径不变，完整 `Vod` 下影视库详情页与播放页得到相同 `queryKey`。
- 匹配可信度与准入：各 Provider 在算分处写入 `MetadataCandidate.titleSimilarity`（主标题与别名分别对照候选标题、原名的最高归一化相似度，
  AniList 取全部标题最大值，OMDb 按查询词写入），TVmaze 在别名/非拉丁兜底提分时另记 `indexHit`；
  准入规则为主链 `pickCandidate` 与候选面板 `hasCandidateAtThreshold` 共用：IMDb 编号一致直接采用，否则需综合分 ≥ `MATCH_THRESHOLD`（52）
  且（`titleSimilarity` ≥ 0.55 或带 `indexHit`）。元数据加分只参与排序，不能把低标题相似度候选抬过门槛；无可用候选时照常触发别名回退。
  用户手动选择的候选写入锁与映射时赋予可信置信度（`score=100`、`titleSimilarity=1.0`、`indexHit=true`），确保后续准入校验通过。
  别名轮选中候选额外要求年份不冲突（双方年份 > 0 时差值 ≤ 1）且媒体类型一致（缺失视为不冲突），不满足视为该轮无结果继续下一来源。
- 图片缺失时返回 null，由 UI 回退 `Vod.getPic()`；简介为空时回退 `Vod.getContent()`。

### 自动汉化

- `MetadataTranslator` 在详情写入缓存前处理：简介与未命中词典的类型走 MyMemory 免 Key 接口
  （`api.mymemory.translated.net/get`，`langpair=en|zh-CN`），类型优先查内置英文→中文词典；
  标题不参与自动翻译，导演、编剧、演员、公司等人名与专有名词同样保留原文。
- 仅在文本"含拉丁字母且不含汉字"时翻译；长简介按段落与 450 字符分块串行请求后拼接；
  请求失败或返回额度警告时保留原文，不影响详情返回。
- 翻译结果随 `MediaMetadata` 一并写入 Room 详情缓存，同一 `provider + externalId` 只翻一次；
  内存另有 256 条文本级 LRU 去重。翻译前先回调一次原文，翻译完成后再回调译文，
  避免翻译耗时阻塞详情展示。关闭设置项 `metadata_translate_enabled` 时清空缓存并跳过翻译。

### 跨源聚合补位

- `MediaMetadataAggregator`（`metadata` 包内部类）由编排器在主源详情成功后接入：
  写入映射后立即回调主源结果用于展示，再在后台聚合其它源补齐缺失字段；聚合结果与主源不同时
  （需要汉化时先翻译）再次回调并写入详情缓存；主源字段始终优先且不被覆盖；
  手动锁定源仍是主源，允许其它源补缺。聚合返回 `Result`（合并结果、失败来源、已尝试来源、是否仍有关键缺口），
  供编排器记录失败来源、标记剧照未命中与决定是否回调 `onFailed`。
- 缺口判定 `needsSupplement`：关键字段缺口包括 `rating == null`、`cast` 少于 3 人、
  `directors` / `writers` / `productionCompanies` / `genres` 为空、`overview` / `posterUrl` 为空、
  `area` 或 `year` 为空、`runtimeMinutes <= 0`、剧集 `episodes` 为空；另把 `comments` 为空也视为缺口。
- 评价与剧照能力：短评与剧照能力由 `MetadataCapability.REVIEWS`/`EPISODE_STILLS` 声明（对应既有
  `providesReviews()`）；只缺短评时跳过没有评价能力的来源，只缺剧照时跳过没有剧照能力的来源，
  避免把聚合时间耗在无对应接口的源上。
- 候补源顺序由 `MetadataEnrichmentPolicy.secondaryOrder` 给出：先按缺口能力（缺短评→评价源、缺剧照→剧照源）
  在 `orderedProviders` 与 `allProviders` 中排除主源挑可用源并稳定前移，再补其余可用源，最多尝试 3 个（`MAX_SECONDARY=3`）；
  如主源缺短评时候补源优先轮到豆瓣等评价源。
  每个候补源先 `searchCandidates`，候选用 `pickSecondaryCandidate` 严格筛选：查询与候选都有 IMDb 编号时一致则视为可信命中、
  不一致则排除；其余情况分数不低于 `TitleMatcher.MATCH_THRESHOLD`；
  查询与候选年份均非 0 时要求年份差不超过 1；季号均大于 0 时要求相等；
  且查询 `normalizedTitle` 与候选标题或原名归一化的相似度 `>= 0.9`，或候选分数 `>= 88`（提供方按别名搜索兜底提分的候选），
  防止《嗜血法医》把衍生剧演员合进来；选中后按候选季号（缺失时沿用查询季号）拉取详情。
  详情带入的 `imdbId` 同样回写 `ImdbDictionary` 缓存；主源缺 `imdbId` 时由次源补齐。
  候补源声明异步增强（如豆瓣）时，聚合等待其 `onEnhancementFinished()` 后再合并增强内容，仍受 10 秒看门狗约束。
  候选去重键除标题与英文原名外还纳入 IMDb 编号，同一条目跨 TMDB/OMDb/豆瓣不重复展示。
- 合并规则（只补缺，主源非空不覆盖）：主源无评分而次源有则取次源的 `rating` / `ratingCount` / `ratingSource`，
  评分已有但 `ratingCount <= 0` 时补次源计数；`cast` 按姓名去重合并，总数上限 20；
  `directors` / `writers` / `productionCompanies` / `genres` 取并集去重；
  `overview` / `posterUrl` / `backdropUrl` / `year` / `area` / `contentRating` / `originalTitle` 为空才补；
  `runtimeMinutes <= 0` 时才补，`episodes` 按集号合并只补缺失的标题/剧照/日期（`mergeEpisodes`），
  主源已有剧照不被次源覆盖；短评按「主源在前 + 次源补足」合并，
  每个来源最多 5 条，按作者与正文去重，总条数上限 15 条。任意字段变化时署名追加次源署名
  （`主源署名 / 次源署名`，已包含则不重复）。每合并一步重新检查缺口，填补完即停。
- 超时兜底：聚合启动时按策略时长调度看门狗（10 秒，守护线程 `ScheduledExecutorService`；豆瓣单条评价链
  搜索、详情、短评串行受 0.5 请求/秒限流至少需要数秒，6 秒会截断短评），到点或所有候补源尝试完毕
  通过 `AtomicBoolean` + `AtomicReference` 只回调一次当前最佳合并结果；候补源搜索/详情失败或异常均不影响主源结果，
  失败来源记入 `Result.failedProviderIds`。

### 能力模型与任务编排

- `MetadataProvider.capabilities()` 显式声明来源真实支持的能力，`providesReviews()`/`hasAsyncEnhancement()` 保留为
  由能力派生的默认方法，供既有调用兼容；`requiresKey()`/`hasKey()` 供来源面板区分「未配置 Key」与「已关闭」。
  各来源声明：TMDB `REVIEWS/EPISODES/EPISODE_STILLS/IMDB_ID`（需 Key）；OMDb `IMDB_ID`（需 Key，无短评与剧照）；
  豆瓣 `REVIEWS/EPISODE_STILLS/IMDB_ID/ASYNC_ENHANCEMENT`；TVmaze `EPISODES/EPISODE_STILLS/IMDB_ID`；
  Bangumi、AniList 只有 `REVIEWS`；Wikidata 只有 `IMDB_ID`。不虚报没有的接口能力。
- `MetadataEnrichmentPolicy`（包内策略类）收敛全部调度规则：主源顺序、候补源优先级（按缺口能力优先）、
  剧照回退来源顺序、能力缺口判定（`needsSupplement`/`needsKeySupplement`/`needsEpisodeStills`）、候补候选严格匹配
  （`pickStrictCandidate`）、尝试上限（`MAX_SECONDARY=3`、`MAX_STILLS_SOURCES=3`）与看门狗时长
  （聚合 10 秒、剧照回退 12 秒、主源异步增强 30 秒）。
- `MetadataEnrichmentOrchestrator`（包内编排器）统一管理请求模式与任务生命周期，`MediaMetadataService` 只做转发：
  - 请求模式 `AUTO`（自动补全/预取）、`REFRESH`（手动刷新：丢弃在跑旧任务，优先重拉当前主源详情并重新聚合，不换源；
    找不到当前主源才清该条目的搜索/映射/未命中缓存重新匹配）、`RETRY_FROM_PROVIDER`（指定源重试）；
    分集剧照回退（STILLS 阶段）不单独暴露为公开请求模式，而是主链结束或主源异步增强结束时由编排器按策略触发的收尾阶段。
  - single-flight：同一 `query.key` 的运行中任务共享监听器；`AUTO` 加入在跑任务并可立即拿到已回调节点，
    刷新与指定源重试先丢弃旧任务再新建；监听器按 `tag` 或回调对象取消，取消后不再回调。
  - 生命周期收尾：主链结束后若主源异步增强或剧照回退仍在进行，任务继续留在运行表里等待（新请求可复用），
    全部结束才收尾；资料字段与异步增强结束即先触发 `Callback.onComplete()` 收起骨架，剧照回退继续后台收尾；
    被丢弃（刷新/换源/新重试）的任务标记取消，之后聚合、翻译、增强与剧照回退都不再写缓存或回调；
    主源异步增强 30 秒看门狗兜底，来源漏回调也能收尾（豆瓣增强在 0.5 请求/秒限流下串行需要数秒）。
  - 失败来源记录：按条目键有界保存每个来源最近一次失败（来源面板据此标注「上次失败」），任务内另记本次失败来源；
    某来源成功会清除其失败标记。主链无资料、关键字段仍有缺口且存在失败来源、指定源重试失败（即使回落成功）时
    通过 `Callback.onFailed` 通知 UI。
  - 指定源优先与回落：`retryOrder` 把目标来源放首位，失败后按常规主源顺序并补齐其余可用来源回落；先清掉目标来源的
    search/mapping/miss 与剧照未命中缓存并跳过其缓存直接重搜、强制重拉详情；成功后写入 `preferred:<queryKey>`
    主源偏好（随详情 TTL 过期，不锁死来源）；若此前手动锁定的是别的来源则解除锁定，避免锁死错误来源。
  - 所有搜索、详情、季级、评语、剧照请求仍全部经 `RequestScheduler`（令牌桶、单并发、优先级、重试、熔断），
    编排器不新增旁路；重试与剧照回退沿用请求优先级与 single-flight 去重。

### 分集剧照回退

- 缺口判定 `needsEpisodeStills`：剧集查询才有意义；已有分集列表但存在 `stillUrl` 为空，或剧集完全没有分集列表都算缺口。
- 时机：主链（聚合/翻译）结束后、或主源异步增强（豆瓣）结束后的收尾阶段触发，异步执行不阻塞首屏；
  豆瓣增强期间不抢跑，增强到达后再判断缺口，晚到增强经 `applyEnhancement` 按集号合并，不覆盖已翻译字段与其它源补位字段。
- 来源选择 `stillsOrder`：只取声明 `EPISODE_STILLS` 且可用的来源，排除当前主源，最多尝试 3 个（如主源 TVmaze 时为
  TMDB、豆瓣）；先复用该来源新鲜的 mapping/search 缓存，避免重复搜索；聚合阶段已请求并合并过分集的来源会写
  短期剧照未命中标记，不会被剧照回退重复请求；主流程 fresh 未命中的来源同样跳过。
- 合并规则：分集按集号 `mergeEpisodes` 合并，绝不整表覆盖——保留主源已有集标题、剧照与播出日期，只补缺失字段，
  主源已有剧照不被次源覆盖，次源多出的集号按顺序追加；聚合补位的分集合并与增强合并同样走按集号合并。
- 结果更新：有变化时写入主源详情缓存并回调 UI（`VideoActivity` 更新 `Episode.still/title`、重新预取首批剧照并触发状态提示）；
  无变化或失败的来源写 `stills-miss:v1:<provider>:<queryKey>` 1 小时短期未命中（与主流程 `miss:v5` 分离，不影响常规匹配），
  失败保持无剧照降级不反复请求；失败来源记入来源失败记录但不触发「补全失败」提示，12 秒看门狗兜底，
  被取消/超时后不再写回缓存。

### 分集资料与选集卡片

- TVmaze 详情请求一次嵌入 `cast + seasons + episodes`，直接从响应里取该季分集，不再串行请求季与分集接口
  （响应缺少嵌入数据时才回退 `/shows/{id}/seasons` + `/seasons/{id}/episodes`）；剧照地址统一经
  `wsrv.nl` 图片代理切到 320 宽（国内直连 `static.tvmaze.com` 极慢），元数据到达后对前 24 张剧照调
  `ImgUtil.prefetch` 预热 Glide 磁盘缓存。
- 只有查询明确带季号时，TMDB 季接口响应里的 `episodes[]`（`episode_number`/`name`/`still_path`/`air_date`）
  与 TVmaze `/seasons/{id}/episodes` 会解析为 `EpisodeInfo` 并写入 `MediaMetadata.getEpisodes()`，
  随详情缓存序列化（`MetadataTranslator.rebuild` 需同步复制该字段）；豆瓣剧集则按条目相册
  `/tv/{id}/photos` 的 `position` 顺序映射前 N 张剧照作为分集剧照，充当无 TMDB/季级接口时的兜底。
- `VideoActivity` 按爬虫集对象的 `Episode.getNumber()` 与分集集号匹配，把剧照 URL 与剧集标题写入
  `Episode.still / Episode.title`（参与 Parcel 传递），匹配不到或资料未命中时保持空值。
  首批剧照预取改为带完成回调的 `ImgUtil.prefetch(url, onComplete)`，VIDEO 页据此在影视资料区显示「正在加载剧照…」状态并挂 8 秒看门狗，完成或超时后收起。
- 手机端横向选集条、选集弹窗网格与侧边列表统一改为卡片：16:9 剧照（`ImgUtil` 加载，缺失时隐藏）
  + 爬虫集名为主标题 + 资料集名为副标题；无剧照且无副标题时横向卡片回退为紧凑文字按钮。
  剧照框内叠加载入指示器，成功后由 `ImgUtil.load` 的 `onLoaded` 回调收起并请求重新布局；
  含剧照卡片的选集列表不使用 `setHasFixedSize(true)`，资料到达后立即按新卡片高度重排。

### 加载状态提示

- 详情页影视资料区顶部提供 `statusRow`：加载时显示进度圈与「正在加载影视资料…」，指定源重试时显示
  「正在从 <来源> 重新获取影视资料…」，手动刷新显示「正在刷新影视资料…」，
  主源返回后若进入后台多源聚合补位则切换为「正在多源补齐影视资料…」直至聚合结束；
  首批剧照预取期间显示「正在加载剧照…」；未命中时显示「未找到匹配的影视资料，点击重试」，
  点击后以 `MANUAL` 优先级重新请求；补全失败时显示「部分来源补全失败：…，点击重试」或「影视资料补全失败，点击重试」；
  自动补全关闭时不显示提示。状态按
  初始加载/刷新/指定源重试 → 多源补位 → 剧照预取 → 未命中 → 补全失败的优先级在 `updateMetadataStatus` 中统一收敛。
- 指定源重试入口：`statusRow` 内新增「指定源重试」按钮（三份 `view_detail_metadata.xml` 同步添加，状态文案占满剩余宽度），
  只在未命中或补全失败（`Callback.onFailed`）时显示，正常加载、正常结果与多源补位/剧照预取阶段都隐藏；
  状态行点击自动重试的既有行为保持不变。点击打开 `MetadataRetryDialog`（复用自定义来源行布局与 `MetadataSourceAdapter`），
  列出全部来源与「可用/未配置 Key/已关闭」状态及「上次失败」标记，仅可用来源可点选；
  选中后以 `retryFrom` 发起 `MANUAL` 优先级重试，加载中显示明确的来源名状态，失败保留当前展示并继续允许换来源重试。
- 手机端资料区底部将「选择资料」「刷新」从署名行右侧移到署名上方独立右对齐按钮行，
  扩大点击区域与间距；平板 `layout-w600dp*` 保持原有署名行并排布局。
- 资料区底部的 `footerRow` 展示署名与「刷新」「选择资料」按钮，长按资料区（含署名文本）或点击刷新按钮
  都会以 `MANUAL` 优先级重拉当前主源详情并重新聚合补位（不换源），并显示「正在刷新影视资料…」状态；刷新失败回到重试提示。
- 未匹配时自动弹出 `MetadataSelectDialog`（每个条目自动弹一次，刷新后允许再弹），点击「选择资料」随时可再次打开；
  面板顶部有片名输入框与搜索按钮（默认填当前条目名，可改关键词重搜），并行拉取各源候选，选中后锁定并拉详情；
  有来源请求失败时在面板内追加「部分来源请求失败：…」提示，不再与「该来源确实没有此条目」混淆。

### 缓存与限流

- Room 新表 `MediaMetadataCache` 或等价实现，字段至少包含：`cacheKey` 主键、`provider`、
  `externalId`、`payloadJson`、`fetchedAt`、`expiresAt`。数据库版本递增并提供 Migration，
  不得清空既有 History/Keep/Site/Config 表；缓存表不参与备份恢复。
- 详情缓存键带版本号 `DETAIL_VERSION`（当前 v10；map 保持 v3；search 为 v5、miss 为 v5、alias 为 v4），解析或字段变化时统一递增让旧缓存失效重拉；
  另有两类辅助键：`preferred:<queryKey>`（指定源重试成功后的主源偏好，随详情 TTL 过期，绝不永久锁定）与
  `stills-miss:v1:<provider>:<queryKey>`（剧照回退短期未命中，1 小时，与主流程 `miss` 分离，不影响常规匹配）；
  `DetailDto` 与候选缓存 `CandidateDto` 均包含 `imdbId` 字段，旧缓存缺失该字段时解析为空串保持兼容；
  候选与映射 `CandidateDto` 新增 `titleSimilarity` 与 `indexHit` 字段，旧缓存缺失时按不可信（0/false）处理。
- 搜索与未命中键按 `queryKey`、方向与实际关键词区分：搜索键 `search:v5:<provider>:<queryKey>:<direction>:<keywordHash>`，
  未命中键 `miss:v5:<provider>:<queryKey>:<direction>:<keywordHash>`；`direction` 为 `main`（主语言）或 `alias`（别名回退），
  `keywordHash` 取实际发送关键词归一化结果的 SHA-256 前 8 字节十六进制，主语言未命中不误伤别名结果；
  `clearProviderQuery` 与刷新准备按来源与 `queryKey` 前缀同时清理两种方向的 search/miss 键，由 Room `deleteByPrefix` 直接按前缀删除，
  不把整表读入内存。
- 条目级绑定键按 `itemKey` 复用 `CandidateDto` 解码：`itemlock:<itemKey>`（`kind=item_lock`，手动选择锁定，
  永不过期，只在重新选择或清空缓存时变化）与 `itemmap:<itemKey>`（`kind=item_map`，最近一次成功拉取详情的当前映射，
  已补齐季号、IMDb 编号与 `searchDirection/searchKeyword`，TTL 取 `MediaMetadataSetting.getCacheTtlMillis()` 且不超过
  `MAX_DETAIL_TTL_MS`）。`select` 同时写 `lock:<queryKey>`、`itemlock`、`itemmap` 并删 `preferred`；
  `fetchDetail` 详情成功写 `itemmap`、失败不写不删；`retryFrom` 开始前删 `itemmap`（保留 `itemlock`），成功后由详情重写；
  `clearLock` 仍只清单个 `queryKey` 的 `lock`，`clearQuery`/`clearProviderQuery` 不主动删 `itemmap`，清空缓存随 Room 全量删除。
- 绑定读取顺序：`runLoad`/`findLockHit` 先查 `itemlock`（来源可用即按锁定处理），再查 `lock:<queryKey>`；
  `peekCached` 依次检查 `itemlock`、`lock`、`itemmap` 与原映射详情；`findCachedDetail` 在逐 Provider 查 `map:v3` 前
  先尝试可用 `itemmap` 并读取 `detail` 缓存；`resolveProvider` 非 `fresh` 来源若正是有效 `itemmap` 来源，直接以绑定
  候选调用 `fetchDetail` 跳过搜索，详情失败再走原回退顺序，指定源重试目标（`fresh`）不使用绑定、强制重搜。
  `itemmap` 可用性：弱查询（`typeKnown=false`）允许跨推导类型复用；完整查询（`typeKnown=true`）若绑定与查询的
  `mediaType` 双方非空且不一致则忽略绑定；两种情况下候选仍需通过 `isCandidateAdmissible`，手动锁定不适用该限制。
  候选面板按当前 `Vod` 搜索，不读写条目绑定。
- 缓存策略：内存 L1（按 key 的短时 Map）+ Room L2；详情 TTL 默认 14 天（可在设置中调整，最大 180 天），
  搜索结果 TTL 24 小时，搜索与详情的空结果缓存 1 小时（`miss:` 键）；译名别名缓存 30 天，
  仅在各源 HTTP 成功且确认无译名时写 6 小时空结果；IMDb 编号缓存 `imdb:v1` 30 天，
  仅在所有已尝试来源成功且确认无编号时写 6 小时空结果，详情解析到的编号实时回填；支持过期后先返回旧值再后台刷新（stale-while-revalidate）。
- 归一化后片名为空的别名键不写缓存（`aliasKey` 返回 null），同名不同年使用不同的 `alias:v4:<direction>:<normalized>:<year>` 键；
  单次操作内的别名解析共享结果不改变跨操作的别名缓存规则，取消/丢弃任务后回退结果不再回调也不写任务缓存。
- 手动锁定：`kind=lock`、键 `lock:<queryKey>` 与 `kind=item_lock`、键 `itemlock:<itemKey>`，均不过期；条目锁优先于
  按键锁，`itemlock` 存在且来源可用即按锁定处理，因此任一页面手动改选后另一页面即使 `queryKey` 不同也沿用同一条目；
  自动匹配、刷新均优先使用锁定条目且不回退其它源，直到用户重新选择或清空缓存。
- 请求调度：指定源重试、聚合补位与剧照回退的全部请求都经同一 `RequestScheduler`，不得绕过；每个 Provider 独立令牌桶与单并发（TMDB 4 req/s、TVmaze 2 req/s、Douban/AniList/OMDb 0.5 req/s），
  全局队列优先级为当前观看 > 手动刷新 > 预取（`MediaIdentity.prepare()` 预取对应方向译名走最低的 `PREFETCH`）；
  请求连接/读取超时 8 秒；429 遵循 `Retry-After`，
  5xx/超时指数退避加抖动，最多重试 2 次；连续失败触发 30 秒熔断，401/403 无效 Key 或拒绝访问与 418/451 反爬拦截直接计入本 Provider 熔断；
  相同 key single-flight；各 Provider 搜索调度键带实际归一化关键词（`search:<queryKey>:<normalizedKeyword>`），
  别名解析沿用 `alias:<keyword>`，同一条目两轮关键词不会互相顶掉 single-flight。
  Glide 图片加载独立限制为全局 8 并发、单 Host 4 并发，避免头像与剧照突发请求。
- 未配置 TMDB Key 时跳过 TMDB，不得用空 Key 发起请求；Bangumi 请求失败不得影响详情页其它数据。

### 设置项

- 新增 `setting/MediaMetadataSetting`，偏好键：
  `metadata_enrich_enabled`（默认 true）、`metadata_tmdb_key`（默认空）、`metadata_tmdb_enabled`（默认 true）、
  `metadata_omdb_key`（默认空）、`metadata_omdb_enabled`（默认 true）、
  `metadata_bangumi_enabled`、`metadata_anilist_enabled`、`metadata_tvmaze_enabled`、`metadata_wikidata_enabled`、
  `metadata_douban_enabled`、`metadata_translate_enabled`（均默认 true）、
  `metadata_override`（默认 false，false 为仅补空）、
  `metadata_cache_days`（默认 14，范围 1~180）。提供对应 get/put 方法与缓存清理入口。
- 移动端播放设置新增「影视资料」入口页 `SettingMetadataFragment`（`HomeActivity` 位置 7，返回父页 2），
  沿用 `SettingSectionView`/`SettingGroupView`/`SettingItemView` 风格，包含：自动补全开关、
  TMDB 与 OMDb 开关及各自 Key 编辑（复用 `DialogSingleInputBinding` 安全输入）、各数据源开关、优先覆盖开关、缓存天数编辑、
  清除缓存、汇总署名声明文本 `metadata_attribution`。
- 设置页不得改动详情页布局与渲染代码。
- 汉化开关位于「常规」分组，署名声明补充机器翻译来源 MyMemory。

### 详情页 UI 约束

- 空占位与站点演员清洗（占位仅在 `MediaMetadataSetting.isEnrichEnabled()` 开启时启用，关闭补全保持旧的隐藏行为）：
  统一占位样式为 `DetailPlaceholder`（`white_50`、13sp、行距 2dp），所有分区保留区域并在无数据时显示灰字占位：
  评分缺失时评分卡不隐藏，`ratingValue` 显示「—」、`ratingSource` 显示「暂无评分」；
  类型缺失时显示 `genresEmpty`「暂无类型」；导演/编剧/制片公司为空时用 `detail_*` 格式串显示灰色「暂无」；
  演员区加载中显示骨架卡片；有资料源演员时优先展示（沿用 `useCast` 条件），卡片第一行中文名，第二行在存在外文原名时显示原名（原生英文名不重复显示），再下一行角色；其次回退站点 `Vod.getActor()`：
  回退值按 `/` 切分并丢弃匹配 `^\d{4}$` 的纯年份 token（如 TVmaze 站点的「2026」），清洗后为空视为无演员；
  两者都没有且补全开启时显示演员区标题与 `castEmpty` 空占位「暂无演员信息」（演员列表 RecyclerView 隐藏）；
  短评为空或加载失败时隐藏整个短评分区；简介两路来源都为空时显示「暂无简介」且简介区保持可见。
  三份 `view_detail_metadata.xml`（`layout/`、`layout-w600dp/`、`layout-w600dp-land/`）均包含
  `genresEmpty`、`castEmpty` 与统一占位样式（`commentsEmpty` 仅保留兼容，不再显示）。
- 目标：移动端视频详情页（竖屏单栏与 `layout-w600dp-land` 双栏 infoPanel）升级，风格克制高级：
  沿用白字深底、Material 3 控件、现有圆角/描边资源与 16dp 边距；不做夸张动效、不使用外部新库。
- 展示内容：标题与年份/地区/类型元信息（标题始终优先显示爬虫源名称，不因资料补全而被覆盖；
  原名对照缺失时回落资料标题，手机与平板均在爬虫标题下方独立一行以灰字展示，与爬虫名重复时隐藏；
  资料已提供类型徽章时不再在「类型：」文本重复展示爬虫类型；另有资源提供时补充时长与分级）、
  评分（分数 + 来源 + 评价人数）、导演、编剧、制片公司、演员
  （姓名与角色，水平滚动或网格，不抢选集区）、短评、简介（超长可展开/收起）、来源署名。
- 短评区位于演员区与署名行之间，默认只显示前 2 条，超过时由尾部按钮在「展开全部短评/收起」间切换；
  单条展示星级、作者、正文（最多 4 行）、日期与有用数，切换条目时回到折叠态。
- 资料加载期间评分卡、演员区与短评区显示呼吸式闪动骨架占位；主资料字段与异步增强结束即通过
  `Callback.onComplete()` 收起占位，后台剧照回退不阻塞首屏；评分与演员沿用原有无数据占位，
  短评为空或加载失败时隐藏整个短评分区。
- 竖屏详情页把线路、画质、选集三个选择区放在影视资料区（含评分）之前，标题与元信息之后；宽屏双栏保持不变。
  仅显示有数据的分区；加载中不阻塞播放与选集；切换视频/换源时忽略过期回调。
- 数据加载：在 `VideoActivity.renderDetail` 与 `renderVodUpdate` 调用
  `MediaMetadataService.get().load(item, callback)`，刷新走 `refresh`，指定源重试走 `retryFrom`，UI 线程更新；
  使用代次/令牌丢弃旧结果，`onDestroy` 递增令牌并取消剧照加载；合并规则：百科优先，缺失回退 `Vod` 现有字段；
  设置 `metadata_override=false` 时仅用百科补空，`true` 时百科覆盖展示字段。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适布局；
  TV leanback 布局与代码不加入这些区块。

### 验收

- 无 API Key 时仍可通过免 Key 源补全资料，且不会发起 TMDB 请求；TMDB 开关或 Key 为空时不进入其队列。
- 配好 TMDB Key 后打开任意影片/剧集详情，先显示原有数据，随后补全导演、演员、评分、类型、简介；
  断网或接口失败时回退原有展示且无崩溃、无重复请求风暴。
- 豆瓣命中时基础详情先返回并展示，热门短评、演员头像/原名与剧集剧照随后异步补齐并可缓存复用；
  短评/演职员/剧照接口失败时评分与其余资料照常展示；非剧集或无 `episodes_count` 不请求剧照。
- 点刷新会优先重拉当前主源的详情并重新聚合补位（不换源），只有找不到当前主源时才重新匹配；换源通过「选择资料」；
  匹配不到时自动弹候选面板，手动选定后再刷新不会被自动匹配覆盖。
- 资料区状态行在未命中或补全失败时显示「指定源重试」按钮，正常加载与正常结果隐藏；点击可选择来源重试，
  只刷新所选来源的搜索/映射/未命中与详情，失败保留旧资料并可用其它来源继续重试，成功后写缓存并回调，其它来源缓存不受影响；
  剧集存在分集剧照缺口时按 `EPISODE_STILLS` 能力回退补齐（最多 3 个来源），按集号合并保留主源剧照，失败保持无剧照降级且短期内不再重复请求。
- 主源缺评分/演员等字段时，聚合服务按顺序向其它源补齐并再次回调刷新展示后写入详情缓存；
  主源缺短评时优先尝试具备评价能力的候补源（豆瓣/Bangumi/AniList/TMDB），每源最多 5 条合并展示且主源在前；
  超时或候补源失败不影响主源展示；《梦响年代》这类 TVmaze 缺分缺演员的条目可由豆瓣补齐评分与演员，
  站点 actor 为「2026」时不显示为演员并在补全开启时展示空占位。
- 剧集标题带季号（如「嗜血法医 第八季」）时，TMDB/TVmaze 命中后详情换成该季的简介、海报与首播年；
  美剧中文名能经 Wikidata 转英文原名在 TVmaze 命中（网络不可达时回落原关键词）；
  候选面板各源结果先回先显，不用等最慢的源。
- 双语互查：中文片名可在 TVmaze、AniList 等外文索引来源经别名命中；英文或外文片名可在豆瓣、Bangumi、Wikidata 经中文别名命中；
  主语言已命中时不发第二轮搜索与别名解析请求；同一次加载/面板请求的别名解析只执行一次并在各来源间共享结果；
  两轮全失败才记失败来源，主语言失败但别名成功按成功处理，取消或丢弃任务不写搜索/未命中缓存也不回调。
- 置信度准入：综合分过 52 但标题相似度低于 0.55（且无 IMDb 一致或索引命中标记）的候选不被采用，并触发别名回退；
  主链与面板判定一致；别名轮候选年份差超过 1 或类型冲突时不被采用；
  同名不同年条目解析到不同别名并按年份分缓存；英文别名查询（如非原名的常见英文译名）可经 TMDB 首条年份/类型校验或 Wikidata/豆瓣拿到中文别名。
- 同一 `queryKey` 的主语言与别名搜索/未命中缓存互不覆盖，清除或刷新该来源时两种方向一并清理；
  候选面板中英文同一条目只展示一次，同分时主语言命中排在前面且不被别名命中压过。
- Bangumi/AniList 对动画条目有效，TVmaze 对剧集有效，豆瓣与 Wikidata 作为中文条目兜底；相同条目二次打开命中缓存不再发网络请求；设置中可清缓存、关自动补全、
  调缓存天数；IMDb 编号按内嵌编号 → OMDb 搜索 → TMDB → TVmaze → Wikidata → 豆瓣顺序解析，
  任一来源详情拿到的编号回写缓存供 OMDb 等后续 fetcher 复用；OMDb 达到本地每日额度上限或 Key 无效后短路停止请求；
  移动端竖屏、大屏双栏和 leanback 编译均通过。
