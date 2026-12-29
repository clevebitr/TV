# 影视资料补全与详情页展示

## 综述

移动端详情页在爬虫数据之外，从公开影视资料源补全导演、编剧、制片公司、演员、评分、热门短评、类型与简介，
结果缓存到本地 Room，所有外部请求统一限流、去重、重试与熔断。免 Key 源默认启用 Bangumi、AniList（动画）、
TVmaze（剧集）、Wikidata（通用兜底）、豆瓣（中文资料）；TMDB 与 OMDb 为高优先源，需配置 API Key 且开关开启。
英文源结果写入缓存前自动汉化简介与类型，标题与人名保留原文；移动端详情页与影视库共用同一套元数据服务，
TV 端不接入详情页 UI 与渲染。

## 目录

- 公开接口与模型
- 分层职责与阶段管线
- 数据源与匹配
- 双语别名与搜索
- 补全、覆盖与剧照
- 汉化
- 缓存与绑定
- 调度与取消
- 诊断与失败回调
- 设置与详情页约束

## 细节

### 公开接口与模型

- UI 只通过 `com.fongmi.android.tv.metadata` 公开类与数据层交互，不直接调用 HTTP、Room 或 Provider。
- `MediaMetadata` 不可变，列表字段不为 null，无评分时 `getRating()` 为 null，`getImdbId()` 未解析为空串；
  `getFieldSources()` 为字段 key → 来源 providerId 的不可变映射；`CastMember` 含姓名、原名、角色与头像，`MediaComment` 含作者、正文、1~5 星评分、日期与有用数。
- `MediaCandidate` 为候选面板条目，保留评分、相似度、索引命中、搜索轮上下文与 `MatchConfidence` 置信度，`toMapping()` 透传给 `MetadataCandidate`；`MediaMetadata` 携带 `getMatchConfidence()`（旧缓存默认 HIGH）。
- `MetadataProviderState`（`AVAILABLE`/`DISABLED`/`MISSING_KEY`）描述来源可用性；`MetadataCapability` 声明 `REVIEWS`、`EPISODE_STILLS`、`IMDB_ID`、`ASYNC_ENHANCEMENT`。
- 刮削模型：`ScrapeStep`（`ALL`/`SEARCH`/`DETAIL`/`ENHANCEMENT`）、`ScrapeConfig`（候补顺序与覆盖开关）、
  `ScrapeSourceInfo`（来源状态/角色/候补序号/启用/能力/最近失败/状态枚举/贡献字段）、`ScrapeState`（主来源、
  覆盖开关、来源列表、当前资料、字段缺口与来源、静态全量关键字段 `criticalFields()`、按媒体类型适用的
  `getCriticalFields()` 与已保存完整候补顺序 `getSecondaryOrder()`）；面板展示文案由 UI 按枚举本地化。
- `MediaMetadataService`：
  - `load(vod, callback[, tag])` 与 `prefetch`（最低优先级）：按标题、年份、类型匹配，同 `queryKey` 复用运行中任务；
  - `refresh(vod, callback[, tag])`：以当前来源为起点强制重拉详情并重新聚合；
  - `peekCached(vod)`：只读缓存查询，不发起网络请求；
  - `candidates(vod[, keyword], callback[, tag])` 并行搜索全部启用来源，按来源增量回调累计结果并去重，搜索进行中防重入，新会话会取消同 `queryKey` 的旧会话；
  - `select(vod, candidate, callback[, tag])` 写入手动锁定与映射后走 AUTO；
  - `scrapeState`、`setPrimarySource`、`retryProvider`、`reaggregate`、`saveScrapeConfig`、`resetEntry`
    供刮削面板使用；除 `scrapeState` 外均可绑定会话 `tag`，`cancel(tag)` 取消对应监听器、操作、候选会话与配置保存；
    `saveScrapeConfig` 只持久化配置并回传缓存资料；`sourceName` 返回来源显示名；`clearCache` 后台清空缓存与诊断。
  - `Callback` 支持 `onResult`、`onSupplementing`、`onSupplementFinished`、`onFailed`、`onComplete`；所有回调经 `App.post` 切主线程，缓存与网络在后台执行；已取消或已完成操作不再回调。
- 数据层不向 `Vod` 写回网络结果；UI 按 `metadata_override` 合并百科字段与站点字段。
- 所有改动需通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。

### 分层职责与阶段管线

- `*Api`（`DoubanApi`、`TmdbApi`、`TvMazeApi`、`WikidataApi`、`OmdbApi`）：端点 URL/请求构造、请求头/UA、
  调度入队、OMDb 免费额度与无效 Key 短路、基础 JSON 解析为轻量 DTO；Provider ID 常量集中在对应 API 类。
  豆瓣/TMDB/TVmaze 的详情与分季端点仍在对应 Provider 内构造请求，OMDb 搜索与详情已全部经 `OmdbApi`。
- `*Provider`：实现 `MetadataProvider`，把 API 数据映射为候选与详情、计算评分、声明能力并实现分季、剧照与异步增强兜底。
- `TitleDictionary`/`WikidataTitle`/`ImdbDictionary`：译名与 IMDb 解析链，网络与基础解析复用各 `*Api`，自身保留筛选、回退与缓存策略。
- `MetadataSearchEngine` 负责双语搜索与轮次口径；`MetadataCandidateEvaluator` 负责准入与选优；
  `MetadataCache` 统一缓存键、条目配置与条目绑定；`MetadataUtil`/`JsonSupport` 提供共享小工具与 JSON 薄封装；
  `TitleMatcher` 统一标题归一化、评分、国家名与汉字判断；`MetadataHttp` 集中 UA 与版本号。
- `MetadataEnrichmentOrchestrator` 只负责来源注册、操作注册表与会话取消、回调投递、候选面板入口与状态快照入口；
  `MetadataCacheLookup` 负责锁定/映射/详情绑定解析与条目缓存清理；`MetadataScrapeStateProjector` 负责装配 `ScrapeState`；
  `MetadataOperation` 持有单次操作状态、监听器与当前阶段枚举，`AliasResolver` 负责单次任务内别名 single-flight，`MetadataCandidatePanel` 负责候选面板会话。
- `MetadataScrapeChain` 是唯一执行链，固定阶段顺序：`BINDING`（锁定/条目映射/映射详情命中）→
  `SEARCH`（按主源顺序串行搜索）→ `DETAIL`（详情）→ `ENHANCE`（异步增强）→ `AGGREGATE`（候补源顺序补位）→
  `TRANSLATE`（译文）→ `STILLS`（分集剧照回退）→ `COMMIT`（单点写缓存与回调）；阶段变化写入 `MetadataOperation.Phase`
  并输出调试日志，面板模式从 `SEARCH`/`DETAIL`/`AGGREGATE` 进入。
- 面板来源搜索统一由 `searchScrape` 处理候选/失败/无结果诊断；详情与异步增强统一由 `collectDetail`（基于
  `MetadataDetailSession`）收集最终结果；主来源结果统一由 `applyPrimaryResult` 落盘投递，最终发布统一走 `finalizeScrapeResult`（翻译后 `publishResult`）。
- 所有阶段回调先校验操作令牌（`cancelled`/`completed`）；草稿变更在操作锁内串行，详情缓存落盘与结果投递统一经
  `commitDraft`/`mergeEnhanced`/`applyPrimaryResult`/`publishResult`，Room 写入在独立写锁内按草稿版本顺序执行，不阻塞状态读取且避免并发写回乱序。
- `MetadataDetailSession` 统一 `provider.detail` 调用：结果单次投递、增强回调转发、增强看门狗兜底；主链、候补聚合、剧照回退、面板重试与重新聚合共用同一会话实现。
  `MediaMetadataAggregator` 只保留合并与字段来源纯函数，不发请求；`MetadataEnrichmentPolicy` 集中主源顺序、候补/剧照来源选择、缺口判定、尝试上限与各阶段超时常量。

### 数据源与匹配

- 主源顺序（`MetadataEnrichmentPolicy.primaryOrder`）：动画 `Bangumi → AniList → TMDB → OMDb → 豆瓣 → Wikidata`；
  剧集 `TMDB → OMDb → TVmaze → 豆瓣 → Bangumi → Wikidata`；电影 `TMDB → OMDb → 豆瓣 → Wikidata`。
- 能力声明：TMDB（需 Key）含短评、剧照与 IMDb；OMDb（需 Key）仅 IMDb 与详情；豆瓣含短评、剧照、IMDb 与异步增强；
  TVmaze 含剧照与 IMDb；Bangumi、AniList 仅短评；Wikidata 仅 IMDb。
- 标题归一化：繁转简、NFKC、去除季/集/画质/语言尾缀，NFD 分解剔除组合音标后 NFC 合成（不分解韩文音节、不做音译）。
- 类型判定：分类名含“电影/剧场版/短片”或以“片”结尾优先判电影；含“电视剧/连续剧/短剧/剧集”或尾字为“剧”
  以及综艺、动漫、番、show/series/tv 判剧集；无信号时按备注（更新至、全 N 集、第 N 集）与多条分集判剧集，否则电影。
- 评分由标题相似度（主标题与别名对照候选标题、原名取最高）× 100 加上季号、年份、类型、地区加权；
  准入、严格筛选、别名轮兼容与选优统一由 `MetadataCandidateEvaluator` 定义：
  主链/严格/别名先执行硬约束——年份差超过容差（普通 1 年，动画与综艺 2 年）拒绝；候选标题解析季号
  （`MetadataCandidate.titleSeason`，0 为未知）与查询季号冲突拒绝；查询类型已知且媒体类型冲突拒绝；手动候选绕过全部硬约束。
  硬约束通过后：IMDb 一致直接采用；否则综合分 ≥ 52 且（`titleSimilarity` ≥ 0.55 或索引命中）；严格筛选另要求标题相似度 ≥ 0.9
  或分数 ≥ 88。选优额外计算 top1 与 top2 分数差并据此评估 `MatchConfidence`：手动或 IMDb 一致、或高相似度+高分+领先足够
  且有年份/季号/类型佐证为 HIGH；分数 ≥ 60 且领先或年份一致为 MEDIUM；其余为 LOW，LOW 候选不自动采用（交由面板人工核对）。
  详情页对 MEDIUM 结果显示「匹配结果可能有误，点击核对」，点击打开刮削面板；面板候选副标题展示匹配分与待核对标记。
- `VodQuery` 查询键为 `mediaType:归一化标题:年份:地区:季号`，条目身份 `itemKey = siteKey|vodId|cid`；
  `searchKey` 默认同查询键，面板会话带独立 `panel<id>:` 前缀用于调度键隔离；
  查询缺 IMDb 编号时复用已缓存的 `imdb:v1`；站点类型缺失（`typeKnown=false`）时 TMDB 走 `multi` 搜索，
  详情请求按命中候选的媒体类型切换端点。
- `MediaIdentity` 按片名、集名、备注、年份与条目编号缓存，预取译名与 IMDb 编号；
  `getEnglishTitle()`/`getImdbId()` 供字幕与弹幕搜索复用。
- 分季与分集：季号从标题与备注解析，季号 > 0 时 TMDB 追加季接口、TVmaze 取嵌入季/集数据并覆盖季简介、海报、首播年；
  豆瓣剧集用条目相册按顺序作为分集剧照兜底；分集按集号合并只补缺失标题、剧照与日期；详情缓存与请求共用有效季号。
- 各来源要点：TMDB `language=zh-CN` 并遵守署名与 6 个月缓存限制，查询带 IMDb 编号时先走 `/find/{id}?external_source=imdb_id`
  直查，命中候选携带 IMDb 编号并按 IMDb 一致高置信通过，直查失败或无结果再回退关键词搜索；OMDb 每日免费额度预留余量、无效 Key 本地短路；
  Bangumi 短评取吐槽箱；AniList 仅动画 GraphQL；TVmaze 需按 CC BY-SA 署名；Wikidata 取中文维基摘要放各类型末尾兜底；
  豆瓣为非官方接口，短评、演职员与剧照走异步增强，图片追加站内 Referer，详情类型失败时切换另一类型重试一次；
  Provider 的 JSON 取值经 `JsonSupport`（复用 catvod `Json`），解析失败记录日志后按无结果处理。

### 双语别名与搜索

- `TitleDictionary` 正向解析（中文→外文）：豆瓣 `sub_title`（相似度 ≥ 0.9）→ Wikidata → TMDB；
  反向解析（非汉字→中文）：Wikidata 中文标签 → TMDB `zh-CN` → 豆瓣 suggest。
- 别名缓存键 `alias:v5:<out|in>:<normalized>:<year>:<mediaType>`，TTL 30 天；确认无别名写 6 小时空结果，失败/超时不写；
  单来源步骤超时 2.5 秒、整链限时 6 秒、全程后台执行，整体超时停止后续来源且迟到非空别名只回写正缓存；
  `AliasResolver` 在单次任务或面板会话内共享一次解析且回调恰好一次；TMDB 正反向别名均要求标题/原名与原关键词相似度达标。
- 双语搜索由 `MetadataSearchEngine` 承接，模式 `CHAIN`/`STRICT`/`PANEL`；主语言先搜，无可用候选时按别名回退一次；
  主语言命中不解析别名；两轮全失败才记失败来源；同一次请求共享别名解析；缓存读写在 `STRICT` 下重新准入。
- 候选去重键包含标题、原名、IMDb 编号与来源条目编号；同分保留主语言命中；TVmaze 按别名搜索与索引命中兜底提分；
  OMDb 经 `ImdbDictionary` 用别名查编号，不再叠加别名回退轮。

### 补全、覆盖与剧照

- 主来源详情成功后先为已有非空字段写入主来源 `fieldSources` 并投递结果；异步增强（豆瓣短评、演员、剧照、IMDb）到达时通过 `applyEnhancement` 只补缺失字段并经同一提交点写缓存与投递。
- 异步增强完成后进入候补聚合：默认只补空不覆盖，关键缺口含评分、演员少于 3 人、导演/编剧/公司/类型/简介/海报/年份/地区/时长/分集，短评缺失也视为缺口；
  候补来源按策略串行搜索（`STRICT`）与拉取详情，详情经 `MetadataDetailSession` 等待异步增强，能复用新鲜详情缓存时不发网络；
  整体 20 秒看门狗兜底；只有成功返回详情的候补来源写短期 `stills-miss` 避免剧照回退重复请求，失败或超时来源保留回退机会。
- 候补顺序：无条目配置时按缺口能力优先最多 3 个；有条目 `itemcfg` 时按启用顺序尝试全部启用来源（跳过当前主源、停用与不可用来源，不按能力重排也不受上限限制）；
  覆盖开关关闭时仍缺口驱动：无关键字段/短评/剧照缺口立即结束，只差短评或剧照时跳过无对应能力的来源；开启覆盖时遍历全部启用候补。
- 覆盖开启时，候补非空字段覆盖文本、评分、类型、导演/编剧、公司、演员、海报、背景图、年份、地区、时长、分级、
  原名与评分来源/人数；短评累计、分集按集号补缺保护剧照；空字段不覆盖，署名追加。
- 聚合与翻译完成后提交结果，随后启动分集剧照回退（仅剧集且存在无剧照分集时）：按 `EPISODE_STILLS` 候选顺序
  （配置模式按配置顺序）跳过 `stills-miss` 来源，搜索走 `STRICT` 并复用缓存，详情等待增强后按集号合并，
  12 秒看门狗兜底；失败或空结果写 1 小时 `stills-miss` 且不触发补全失败提示；剧照回退结果通过同一提交点写缓存并追加投递。
- 详情返回后反向校验：非手动且非锁定命中时，详情年份超出查询容差视为错配，记录详情失败并回退下一来源，避免把同名异年作品写成主资料。
- 步骤重试：`ALL` 清该源映射/搜索/未命中与对应详情缓存后重跑搜索、准入与详情；`SEARCH` 只清搜索/未命中，
  映射未变且已有详情时复用；`DETAIL` 保留映射清详情缓存强制重拉；`ENHANCEMENT` 仅对声明 `ASYNC_ENHANCEMENT` 的来源可用，
  只接收增强字段按去重/集号合并。主来源重试写回并更新锁定/映射后进入聚合、翻译、剧照与完成收尾；
  候补来源重试按覆盖规则并入当前资料并写回合并结果；失败只记录状态并保留旧资料。
- `setPrimarySource` 自动匹配指定来源最佳候选（标记 `manual`）、写入手动绑定并进入同一收尾；
  `reaggregate` 先按当前主来源（provider/externalId/season）重新拉取详情作为干净基线，再重跑聚合、翻译与提交；
  主来源不可用或详情失败时保留旧资料并回报失败来源；`resetEntry` 清理锁定/配置/映射/搜索未命中与相关详情后以 AUTO 重刮。

### 汉化

- `MetadataTranslator` 对简介与未收录类型用 MyMemory 翻译（`en|zh-CN`），只处理含拉丁字母且不含汉字的文本；
  长简介按段落与 450 字符分块串行请求，失败保留原文；翻译完成后按 `applyEnhancement` 并入最新草稿再提交；
  关闭 `metadata_translate_enabled` 时清空缓存并跳过翻译。

### 缓存与绑定

- 详情缓存键 `detail:v10:<provider>:<externalId>[:s季号]`，Gson 直接按模型字段名序列化（读取经 Builder 重建清洗），
  不再维护独立 DTO；`MediaMetadata` 与 Builder、`MetadataCandidate`、`ScrapeConfig` 字段名受 ProGuard 保护；默认 TTL 14 天（设置 1~180 天），
  搜索 24 小时，搜索与详情空结果 1 小时，别名与 IMDb 30 天（确认无结果 6 小时），剧照未命中 1 小时。
- 搜索与未命中键按方向与实际关键词区分：`search:v6:<provider>:<queryKey>:<main|alias>:<hash>`、`miss:v6:...`；
  `hash` 为归一化关键词 `Crypto.sha256` 前 16 位十六进制；清理按来源与 `queryKey` 前缀走 Room `deleteByPrefix`。
- 条目绑定：`itemlock:<itemKey>` 手动锁定永不过期；`itemmap:v3:<itemKey>` 最近成功映射 TTL 同资料缓存；
  `itemprefetch:<itemKey>` 为海报墙自动预取尝试标记，24 小时内不重复自动预取未命中或失败条目；
  `peekCached` 经 query 级映射命中详情时补写 `itemmap`，修正旧缓存的弱查询绑定。
  `itemcfg:<itemKey 或 queryKey>` 保存候补顺序与覆盖开关不过期；`select`/`setPrimarySource` 写锁定与映射；
  详情成功写 `itemmap`；`resetEntry` 清锁定、`itemcfg`、全部来源映射/搜索/未命中/剧照未命中及相关详情缓存；
  `clearCache` 后台取消全部活动操作、候选面板与配置保存，清内存 L1、Room 全表与诊断记忆；
  设置页清空后同步清理影视库内存缓存并触发 `RefreshEvent.history()`。
- 内存 L1（128 条）+ Room L2；候选与映射缓存包含评分、`titleSimilarity`、`indexHit`、`manual`、`searchDirection`、
  `searchKeyword`、`titleSeason` 与 `confidence`；详情携带字段来源与 `matchConfidence`；候选只认显式 `manual` 标记，
  不再把旧缓存满分组合推定为手动候选。
- `MediaMetadataService.peekCached` 只读缓存但可能访问 Room，UI 需在后台线程调用。

### 调度与取消

- `RequestScheduler` 每来源独立令牌桶与单并发（TMDB 4 req/s、TVmaze 2 req/s、豆瓣/AniList/OMDb 0.5 req/s，其余 1 req/s），
  队列内按优先级排序（面板候选 > 当前观看 > 手动刷新 > 预取），同键合并且更高优先级调用会提升排队权重；
  请求回调交回 `Task` 线程池执行，不占用来源请求 worker；连接与读取超时 8 秒，429 遵循 `Retry-After`，
  5xx/IO 指数退避最多重试 2 次，连续失败熔断 30 秒，401/403/418/451 直接计入熔断；
  调度键由 `MetadataCache.searchScheduleKey`/`searchEntitiesScheduleKey` 基于 `query.searchKey` 生成，别名解析用 `alias:<keyword>`；
  `cancel`/`cancelPrefix` 在来源 lane 锁内移除排队/在途任务并取消在途 `Call`；令牌桶等待与重试退避按 100ms 分片检查取消，
  被取消任务立即释放来源 lane，不回调、不重试、不计熔断失败。
- 操作取消：`cancel(tag)` 将匹配监听器标记取消，若操作已无活跃监听器则从注册表移除、标记操作取消并取消其搜索前缀请求；
  阶段回调与提交点均校验取消令牌，取消后不再写缓存或回调；`saveScrapeConfig` 通过取消令牌抑制过期写入与回调。
  候选面板使用独立命名空间，取消只影响该面板会话。
- 看门狗与后台任务经 `Task.scheduler()`/`Task.execute` 执行，不另建线程池；异步增强超时 30 秒、聚合 20 秒、剧照 12 秒。

### 诊断与失败回调

- `MetadataSourceDiagnostics` 按 `queryKey` 有界（LRU 64）保存每个来源最近状态（`UNKNOWN`/`OK`/`NO_RESULT`/
  `SEARCH_FAILED`/`DETAIL_FAILED`/`DISABLED`/`MISSING_KEY`）、原因与时间；成功清除失败标记与操作失败集合；
  `ScrapeState` 合并来源可用性、配置角色/顺序、最近诊断、能力与字段贡献；字段缺口按媒体类型判断（电影不含分集），
  演员少于 3 人与 `needsKeySupplement` 同口径；静态 `criticalFields()` 保留全量兼容，实例清单供 UI 按类型展示。
- 自动流程无资料、存在关键缺口且来源失败，或刮削操作失败且无结果时通过 `Callback.onFailed` 回报失败来源名；
  已展示旧资料保持不变；刮削操作不回调 null 结果。

### 设置与详情页约束

- 偏好键：`metadata_enrich_enabled`、`metadata_tmdb_key`、`metadata_tmdb_enabled`、`metadata_omdb_key`、
  `metadata_omdb_enabled`、各来源开关 `metadata_*_enabled`、`metadata_translate_enabled`、
  `metadata_override`（默认 false 仅补空）、`metadata_cache_days`（默认 14）；`MediaMetadataSetting` 只读写偏好，
  不依赖 `metadata` 包；设置页调用异步 `MediaMetadataService.clearCache()`，完成后清理 `LibraryRepository` 内存缓存并刷新。
- 移动端「播放设置」中的 `SettingMetadataFragment` 提供补全开关、TMDB/OMDb Key 编辑、来源开关、优先覆盖、
  缓存天数、清除缓存与署名声明；缓存天数输入校验 1~180 并在对话框报错，清除缓存需二次确认且清理中禁用重复点击，
  未配置 Key 的来源显示提示，设置页不改动详情页布局。
- 详情页布局分竖屏单栏与 `layout-w600dp-land` 双栏；展示标题、原名对照、评分、导演、编剧、制片公司、演员、短评（默认 2 条可展开）与简介（可折叠），加载中显示骨架，空字段显示统一占位；影视库详情页与播放页保持同样的骨架、空态与短评展开收起，列数按 `BaseActivity`/`AdaptiveWindow` 窗口分档与资源版式计算。
  切换视频或换源时按代次丢弃过期回调，首屏缓存资料在后台线程读取。
- 状态行统一收敛加载、刷新、多源补位、剧照预取、未命中与补全失败提示，失败或未命中时点击状态行自动刷新重试；
  未匹配时自动打开「刮削」面板一次并落在匹配页（全部来源返回前保留加载指示器）；资料区提供「刮削...」与「刷新」入口，
  补全关闭时隐藏两个操作、仅保留仍需要的署名显示；
  面板结构见 `metadata-scrape-panel.md`；宿主按面板回调渲染最新资料与失败来源，不重复发网络请求。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适应布局；TV leanback 不加入这些区块。
