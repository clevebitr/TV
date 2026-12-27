# 影视资料补全与详情页展示

## 综述

移动端详情页在爬虫数据之外，从公开影视资料源补全导演、编剧、制片公司、演员、评分、热门短评、类型与简介，
结果缓存到本地 Room，并对所有外部请求统一限流、去重、重试与熔断。免 Key 源默认启用：
Bangumi、AniList（动画）、TVmaze（剧集）、Wikidata（通用兜底）、豆瓣（中文资料）；
TMDB 与 OMDb 为可选高优先源，仅在配置 API Key 且开关开启时参与。英文源结果在写入缓存前自动汉化简介与类型，
标题与人名保留原文。移动端详情页与影视库共用同一套元数据服务，TV 端不接入详情页 UI 与渲染。

## 目录

- 契约与公开接口
- 数据源与匹配
- 双语别名与置信度
- 编排与聚合
- 汉化与剧照
- 缓存与限流
- 设置与详情页约束

## 细节

### 契约与公开接口

- UI 只通过 `com.fongmi.android.tv.metadata` 公开类与数据层交互，不得直接调用 HTTP、Room 或 Provider；
  数据层负责 Provider、归一化匹配、缓存、限流调度与设置偏好。
- `MediaMetadata` 为不可变展示模型，列表字段不为 null，无评分时 `getRating()` 为 null，`getImdbId()` 未解析为空串；
  `getFieldSources()` 为字段 key → 来源 providerId 的不可变映射，字段为空或无来源时不保留条目；
  `CastMember` 提供姓名、外文原名、角色与头像，`MediaComment` 提供作者、正文、1~5 星评分、日期与有用数。
- `MediaCandidate` 为候选面板条目；`MetadataCapability` 枚举声明 `REVIEWS`、`EPISODES`、`EPISODE_STILLS`、
  `IMDB_ID`、`ASYNC_ENHANCEMENT`；`MetadataProviderInfo` 提供来源状态（可用/已关闭/未配置 Key）与上次失败标记。
- 刮削面板模型：`ScrapeStep`（`ALL`/`SEARCH`/`DETAIL`/`ENHANCEMENT`）、`ScrapeConfig`（候补顺序与覆盖开关）、
  `ScrapeSourceInfo`（来源状态/角色/候补序号/启用/能力/失败标记/最近状态/贡献字段）、
  `ScrapeState`（主来源、覆盖开关、来源列表、当前资料、字段缺口与字段来源）。
- `MediaMetadataService`：
  - `load(vod, callback[, tag])` 按标题、年份、类型匹配并优先回调节点，网络刷新后再回调；相同查询 single-flight。
  - `refresh` 重拉当前主源详情并重新聚合，不换源；锁定条目只重拉锁定来源，不清 `itemmap`。
  - `prefetch` 以最低优先级预取；`peekCached` 只读本地缓存供海报墙首屏展示。
  - `candidates(vod[, keyword], callback)` 并行搜索全部启用来源，按来源增量回调累计结果并去重，最后回调 `onComplete`；
    关键词重搜按 `VodQuery.fromKeyword` 构造查询。
  - `select` 写入手动锁定与映射（同时写条目级 `itemlock`/`itemmap`）后拉详情；`retryFrom` 委托 `retryProvider(ALL)`，
    保留清 `itemmap`、失败回落与成功写主源偏好的旧兼容行为。
  - `scrapeState` 异步读取条目快照并在主线程回调；`setPrimarySource` 自动匹配来源最佳候选并锁定为主来源后拉详情聚合，
    失败保留旧资料；`retryProvider` 按步骤重试指定来源；`reaggregate` 按最新配置重新聚合候补；
    `saveScrapeConfig` 只保存配置并回传缓存资料不发网络；`resetEntry` 清条目锁定/配置/映射/搜索未命中与关联详情缓存后以 AUTO 重刮。
  - `Callback` 支持 `onResult`、`onSupplementing`、`onSupplementFinished`、`onFailed`、`onComplete`；
    `ScrapeStateCallback` 接收 `ScrapeState`，所有回调切换主线程，缓存与网络在后台执行。
- 数据层不向 `Vod` 写回网络结果；UI 按 `metadata_override` 合并百科字段与站点字段。
- 所有改动需通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。

### 职责分层

- `*Api`（`DoubanApi`、`TmdbApi`、`TvMazeApi`、`WikidataApi`）：来源端点拼接、请求头/UA、调度入队与基础 JSON 解析为轻量 DTO，
  不负责评分、缓存与详情模型；来源 Provider ID 常量集中在对应 API 类。
- `*Provider`：实现 `MetadataProvider`，把 API 数据映射为候选与详情模型、计算评分、声明能力并实现分季、剧照与异步增强等业务兜底。
- `TitleDictionary`/`WikidataTitle`/`ImdbDictionary`：译名与 IMDb 解析链，网络与基础解析复用各 `*Api`，自身只保留筛选、回退与缓存策略。
- `MetadataSearchEngine` 负责双语搜索与轮次口径；`MetadataCandidateEvaluator` 负责准入与选优；`MetadataSourceDiagnostics` 记录来源状态；
  `MetadataEnrichmentOrchestrator` 管理任务生命周期、优先级、看门狗、取消与刮削操作；`MetadataDetailSession` 统一 `provider.detail` 调用与异常转发；
  `MediaMetadataAggregator` 负责只补空或按覆盖开关合并并维护字段来源；`MetadataTranslator` 负责汉化并复用 `MediaMetadata.toBuilder` 复制字段；
  `MetadataCache` 统一缓存键、条目配置与条目绑定；`MetadataUtil`/`JsonSupport` 提供共享小工具与 JSON 薄封装。
- 刮削主流程顺序：查询构造（`VodQuery`/`MediaIdentity`）→ 主来源搜索与候选解析（`MetadataSearchEngine`）→ 详情与异步增强
  （`MetadataDetailSession`）→ 聚合补位（`MediaMetadataAggregator`）→ 汉化（`MetadataTranslator`）→ 剧照回退。

### 数据源与匹配

- 主源顺序由 `MetadataEnrichmentPolicy.primaryOrder` 定义：动画 `Bangumi → AniList → TMDB → OMDb → 豆瓣 → Wikidata`；
  剧集 `TMDB → OMDb → TVmaze → 豆瓣 → Bangumi → Wikidata`；电影 `TMDB → OMDb → 豆瓣 → Wikidata`。
- 能力声明：TMDB 需 Key，含短评、分集、剧照与 IMDb；OMDb 需 Key，仅 IMDb 与详情；豆瓣含短评、剧照、IMDb 与异步增强；
  TVmaze 含分集、剧照与 IMDb；Bangumi、AniList 仅短评；Wikidata 仅 IMDb。来源不虚报能力。
- 标题归一化：繁转简、NFKC、去除季/集/画质/语言尾缀，NFD 分解剔除组合音标后 NFC 合成（不分解韩文音节、不做音译）。
- 类型判定：分类名含“电影/剧场版/短片”或以“片”结尾（如剧情片、喜剧片、纪录片）优先判为电影；
  副集仅认“电视剧/连续剧/短剧/剧集”或尾字为“剧”的分类，以及综艺、动漫、番、show/series/tv；
  分类无信号时再按备注（更新至、全 N 集、第 N 集）与多条分集判为剧集，其余按电影处理。
- 评分由标题相似度（主标题与别名对照候选标题、原名取最高）× 100 加上季号、年份、类型、地区加权；
  候选准入、严格筛选、别名轮兼容与选优统一由 `MetadataCandidateEvaluator` 定义：主链与面板要求 IMDb 一致直接采用，
  否则综合分 ≥ 52 且（`titleSimilarity` ≥ 0.55 或索引命中标记）；候补/剧照严格准入要求 IMDb 一致或综合分 ≥ 52、
  年份差 ≤ 1、季号一致且标题相似度 ≥ 0.9 或分数 ≥ 88；别名轮额外要求年份差 ≤ 1 且媒体类型一致（缺失视为不冲突）；
  手动选择候选带显式 `manual` 标记，绕过标题/年份/类型校验但仍要求有 `externalId`，旧缓存三值组合解析时兼容为手动候选。
- `VodQuery` 查询键为 `mediaType:归一化标题:年份:地区:季号`，并记录条目身份 `itemKey = siteKey|vodId|cid`
  与 `typeKnown`（`typeName` 非空）。完整 `Vod` 下影视库详情页与播放页得到相同 `queryKey`，共享映射与详情缓存。
- `MediaIdentity` 在打开详情或播放时准备清洗后的片名、季号、集号、年份，并按主关键词语言预取译名；
  启用 OMDb 时按需预取 IMDb 编号（`imdb:v1`，解析顺序：内嵌编号 → OMDb → TMDB → TVmaze → Wikidata → 豆瓣），
  供字幕与弹幕搜索复用片名、季、集。
- 分季与分集：季号从标题与备注解析，季号 > 0 时 TMDB 追加季接口、TVmaze 取嵌入季/集数据并覆盖季简介、海报、首播年；
  TVmaze 多次嵌入 `cast/seasons/episodes` 并统一经图片代理；豆瓣剧集用条目相册作为分集剧照兜底；
  分集按集号合并，只补缺失标题、剧照与日期，主源已有剧照不被覆盖；详情缓存与请求共用有效季号。
- 各来源要点：TMDB `language=zh-CN` 并遵守署名、缓存不超 6 个月；OMDb 有本地每日额度保护（950 次）与无效 Key 短路；
  Bangumi 短评取吐槽箱；AniList 仅动画 GraphQL；TVmaze 仅剧集需按 CC BY-SA 署名；
  Wikidata 取中文维基摘要，放各类型末尾兜底；豆瓣为非官方接口，短评、演职员与剧照走异步增强，图片追加站内 Referer；
  豆瓣 suggest 不区分电影/剧集，详情按推导类型请求失败（HTTP 失败或无有效详情字段）时自动换另一类型重试一次，
  调度键带 `detail:<type>:<externalId>` 避免与首次请求冲突；
  各来源网络 User-Agent 与移动端/桌面 UA 常量统一由 `MetadataHttp` 提供（版本号取 `BuildConfig.VERSION_NAME`）；
  汉字判断统一使用 `TitleMatcher.containsCjk`。
- Provider 的 JSON 取值统一经 `JsonSupport` 薄封装，内部复用 catvod `Json` 解析与字符串读取，
  只补充数值/布尔容错、数组取值、HTML 清理与日期格式化；失败路径统一 `Log.w(TAG, 场景, e)`，可选字段容错不写日志。

### 双语别名与置信度

- `TitleDictionary` 正向解析（中文→外文）：豆瓣 `sub_title`（标题相似度 ≥ 0.9）→ Wikidata → TMDB；
  反向解析（非汉字→中文）：Wikidata 中文标签 → TMDB `zh-CN` → 豆瓣 suggest 中文标题。
- 正反向别名缓存为 `alias:v4:<out|in>:<normalized>:<year>`，共 30 天；确认无别名写 6 小时空结果，失败不写；
  整链限时 2.5 秒且全程后台执行，主线程零 I/O；既有公开调用保持正向语义。
- 别名解析带查询年份与媒体类型：豆瓣 suggest 仅按年份过滤（其 `type` 恒为 movie，不能区分剧集），
  TMDB 按 `media_type` 与首播/上映年份过滤；反向 TMDB 允许首条类型一致且年份差 ≤ 1 的结果，其余需原名相似度 ≥ 0.9。
- 双语搜索由 `MetadataSearchEngine` 承接，调用方通过 `SearchRequest` 传入任务、别名解析、来源、查询、优先级、模式与缓存开关；
  支持 `CHAIN`（主链准入）、`STRICT`（候补聚合与剧照回退的严格筛选）与 `PANEL`（候选面板）三种模式；
  主语言先搜，返回空或按当前模式筛不出可用候选时才用别名回退一次，最多两轮不递归；
  `STRICT` 使用 `MetadataCandidateEvaluator.pickStrict`（IMDb 一致优先，其余按分数、年份差 ≤ 1、季号一致与标题相似度门槛），
  已缓存候选也须通过严格校验才采用；同一次加载或面板请求共享一份别名解析（成功、空结果、失败仅在操作内复用）；
  主语言命中时不解析别名；两轮全失败才记失败来源，一轮失败另一轮成功按成功处理；取消或丢弃任务不写缓存不回调。
  保留 `MetadataEnrichmentPolicy.pickStrictCandidate` 作为评估器的薄委托。
- 候选合并按标题、原名、IMDb 编号与来源条目编号去重，同分保留主语言命中；TVmaze 不再内部解析别名，
  改为按别名搜索标记与索引命中标记兜底提分；OMDb 由 `ImdbDictionary` 使用别名，不再叠加第二轮回退。

### 编排与聚合

- 请求模式：`AUTO`（自动补全/预取，命中缓存先回调节点）、`REFRESH`（重拉当前来源）、
  `RETRY_PROVIDER`/`SET_PRIMARY`/`REAGGREGATE`（刮削面板操作）；同一 `queryKey` 共享 AUTO 任务，
  刷新与刮削操作先丢弃旧任务并取消其搜索；旧 `retryFrom` 走 `RETRY_PROVIDER(ALL)` 兼容分支。
- 缓存与绑定读取顺序由 `MetadataCache` 助手统一：`itemlock:<itemKey>` → `lock:<queryKey>` → `itemmap:v2:<itemKey>` 详情 →
  各来源 `map:v4` 映射详情；`resolveProvider` 命中有效 `itemmap` 来源时直接拉详情，指定源重试目标忽略绑定强制重搜。
  `itemmap` 在弱查询（`typeKnown=false`）下允许跨推导类型复用，完整查询类型冲突时忽略，且候选需通过评估器准入校验。
  `putManualBinding` 统一 `select` 的锁定/映射写入并删除 `preferred`，`putResolvedMapping` 统一详情成功后的映射与条目映射写入。
- 主源详情成功后先为已有非空字段写入主来源 `fieldSources` 并回调展示，再由 `MediaMetadataAggregator` 补齐缺口：
  默认只补空不覆盖，主源字段优先；关键缺口含评分、演员少于 3 人、导演/编剧/公司/类型/简介/海报/年份/地区/时长/分集为空，短评缺失也视为缺口。
- 覆盖关闭时保持只补空缺，短评累计合并，分集按集号合并且主源剧照不被覆盖；条目配置开启覆盖后，候补按生效顺序
  用非空字段覆盖文本、评分、类型、编导演、公司、演员、海报、背景图、年份、地区、时长、分级、原名与评分来源/人数，
  短评仍累计、分集仍按集号补缺保护剧照，空字段不覆盖，署名继续追加。
- 候补顺序：无条目配置时按缺口能力优先且最多 3 个；有 `itemcfg` 配置时按启用顺序与全部启用来源形成候补集合，
  跳过当前主来源、停用与不可用来源，不按能力重排且不受 `MAX_SECONDARY` 限制；聚合、候补重试与剧照回退共用该顺序，
  停用来源不参与。配置只改变候补集合/顺序/上限，覆盖关闭时仍缺口驱动：无关键字段/短评/剧照缺口立即结束，只差短评或
  剧照时跳过无对应能力的候补；仅覆盖开启时才遍历全部启用候补。聚合搜索经 `SearchInvoker` 以 `STRICT` 双语包装执行并复用
  任务别名解析、搜索/未命中缓存与取消状态；候选直接取委托返回结果，能复用新鲜详情缓存时不再发网络；
  异步增强来源等待 `onEnhancementFinished`；聚合 10 秒看门狗兜底。
- 步骤重试：`ALL` 清该源映射/搜索/未命中与该映射指向的详情缓存后重跑搜索、准入与详情；`SEARCH` 只清搜索/未命中，
  候选变化或尚无详情时再拉详情；`DETAIL` 保留映射清详情缓存强制重拉并等待增强；`ENHANCEMENT` 仅对声明
  `ASYNC_ENHANCEMENT` 的来源可用，只接收短评、演员与剧照增强并按集号/去重合并。主来源重试写回并更新锁定/映射后
  复用共享收尾（聚合补位、翻译、剧照回退、回调完成）；候补来源重试不改主来源锁定，按覆盖规则并入当前结果并写回
  主来源详情缓存；失败只记录状态保留旧资料。`setPrimarySource` 与 `reaggregate` 的主来源结果同样走该共享收尾。
- `MetadataSourceDiagnostics` 按 `queryKey` 有界保存每个来源最近状态（`UNKNOWN`、`OK`、`NO_RESULT`、`SEARCH_FAILED`、
  `DETAIL_FAILED`、`DISABLED`、`MISSING_KEY`）、原因与时间，并向面板提供快照、失败集合、原因与时间读取；
  搜索、详情、聚合、候选与重试路径统一记录，来源成功清除失败标记与任务临时失败集合；
  `ScrapeState` 合并来源可用性、配置角色/顺序、最近诊断、能力与字段贡献并经 `fieldSources` 反推各来源字段。
  主链无资料、存在关键缺口且来源失败或指定源重试失败时通过 `Callback.onFailed` 通知 UI，旧资料保持不变。
- 编排器只保留任务生命周期、模式/顺序、聚合/翻译/增强/剧照回退与回调；详情请求通过 `DetailRequest` 传入上下文，
  加载与搜索纯状态类型（`LoadOperation`、`Listener`、`AliasResolver`、`CacheHit`、`LockHit`、`SearchRequest`、
  `DetailRequest`、`SearchMode`、`SearchRound`、`SearchOutcome`、`SearchCallback`、`SearchInvoker`）位于同包包内文件，不改线程语义。

### 汉化与剧照

- `MetadataTranslator` 对简介与未收录类型在写入缓存前用 MyMemory 翻译（`en|zh-CN`），仅处理含拉丁字母且不含汉字的文本；
  长简介按段落与 450 字符分块串行请求，失败保留原文；翻译前先回调原文，完成后回调译文；同一详情只翻一次，
  关闭 `metadata_translate_enabled` 时清空缓存并跳过。
- 分集剧照回退：主链、主源增强或主来源成功收尾（主来源重试/设为主来源/重新聚合）后，对存在剧照缺口的分集按 `EPISODE_STILLS` 能力尝试最多 3 个来源（有配置时按配置顺序且不设上限），
  候补来源搜索走 `STRICT` 双语包装并复用所属任务的别名解析与搜索/未命中缓存，已缓存的 `map`/`search` 复用路径不变；
  按集号合并保留主源剧照，12 秒看门狗兜底；失败或空结果写 1 小时 `stills-miss:v1`，不清主流程未命中，
  失败来源只记录不触发补全失败提示。

### 缓存与限流

- 详情缓存键 `detail:v10:<provider>:<externalId>[:s季号]`，DTO 携带字段来源映射，旧缓存缺失时解析为空映射保持兼容；
  详情默认 TTL 14 天（设置 1~180 天），搜索 24 小时，搜索与详情空结果 1 小时，别名与 IMDb 30 天（确认无结果 6 小时），剧照未命中 1 小时。
- 搜索与未命中键按方向与实际关键词区分：`search:v5:<provider>:<queryKey>:<main|alias>:<hash>`、
  `miss:v6:...`；`hash` 为归一化关键词 SHA-256 前 8 字节，主语言未命中不影响别名结果；
  清理按来源与 `queryKey` 前缀走 Room `deleteByPrefix`，不整表载入。
- 条目绑定：`itemlock:<itemKey>` 手动锁定永不过期；`itemmap:v2:<itemKey>` 为最近成功映射，TTL 同资料缓存；
  条目配置 `itemcfg:<itemKey 或 queryKey>`（kind `item_config`）不过期，保存启用候补顺序与覆盖开关；
  `select` 写 `lock`、`itemlock`、`itemmap` 并删 `preferred`；`fetchDetail` 成功写 `itemmap`；
  `retryFrom` 开始前删 `itemmap`；`resetEntry` 清锁定/`itemcfg`/`preferred`/全部来源映射/搜索/未命中/剧照未命中
  与这些映射/锁定指向的详情缓存；清空缓存一并清除，`clearLock` 只清 `lock:<queryKey>`。
- 内存 L1（128 条）+ Room L2；候选与映射缓存包含 `imdbId`、`titleSimilarity`、`indexHit`、`manual`、
  `searchDirection`、`searchKeyword`，旧缓存缺失字段按空串/不可信处理，旧三值可信组合解析为 `manual=true`。
- `RequestScheduler` 每来源独立令牌桶与单并发（TMDB 4 req/s、TVmaze 2 req/s、豆瓣/AniList/OMDb 0.5 req/s，
  其余 1 req/s），全局优先级 当前观看 > 手动刷新 > 预取；连接与读取超时 8 秒，429 遵循 `Retry-After`，
  5xx/超时指数退避最多重试 2 次，连续失败熔断 30 秒，401/403/418/451 直接计入熔断；
  调度键携带实际关键词（`MetadataCache.searchScheduleKey` 生成 `search:<queryKey>:<normalizedKeyword>`，Wikidata 实体查询用
  `searchEntitiesScheduleKey`），别名解析用 `alias:<keyword>`；
  HTTP 非 2xx 失败会记录来源、host、状态码与调度键（不输出 URL 参数或 Key），429、来源熔断另记日志；
  执行请求为 OkHttp `Request` 打 tag `metadata:<provider>:<key>`，`Job` 持有在执行 `Call`，提供 `cancel(provider, key)`
  与 `cancelPrefix(provider, keyPrefix)`：在来源 lane 锁内移除排队/在途任务并标记取消，再取消在航 `Call`，
  被取消任务不回调、不重试、不计熔断失败；编排器丢弃旧任务时在释放自身 `lock` 后按 `query.key` 与季级 `detailQuery.key`
  分别以 `MetadataCache.searchPrefix`、`searchEntitiesPrefix` 的前缀取消全部来源搜索与 Wikidata 实体查询（季号不同时两者都取消），
  不取消别名缓存（`alias:`/`title-search:`/`title-labels:`）与详情请求。
- Glide 图片加载全局 8 并发、单 Host 4 并发；未配置 TMDB Key 不发请求；Bangumi 失败不影响其它来源。

### 设置与详情页约束

- 偏好键：`metadata_enrich_enabled`、`metadata_tmdb_key`、`metadata_tmdb_enabled`、`metadata_omdb_key`、
  `metadata_omdb_enabled`、各来源开关 `metadata_*_enabled`、`metadata_translate_enabled`、
  `metadata_override`（默认 false 仅补空）、`metadata_cache_days`（默认 14）。
- 移动端「播放设置」中的 `SettingMetadataFragment` 提供补全开关、TMDB/OMDb Key 编辑、来源开关、优先覆盖、
  缓存天数、清除缓存与署名声明；设置页不改动详情页布局。
- 详情页布局分竖屏单栏与 `layout-w600dp-land` 双栏；展示标题、原名对照、评分、导演、编剧、制片公司、演员、
  短评（默认 2 条可展开）与简介（可折叠），加载中显示骨架，空字段显示统一占位，短评为空时隐藏分区；
  竖屏把线路、画质、选集放在资料区之前；切换视频或换源时按代次丢弃过期回调。
- 状态行统一收敛加载、刷新、多源补位、剧照预取、未命中与补全失败提示，失败或未命中时点击状态行自动刷新重试；
  未匹配时自动打开「刮削」面板一次并落在匹配页（全部来源返回前保留加载指示器，已有增量候选不提前隐藏）；
  资料区提供「刮削...」与「刷新」入口，旧的选择资料与指定源重试弹窗已移除；面板分匹配/来源/补全三页，结构见 `metadata-scrape-panel.md`；
  宿主只按面板回调渲染最新资料与失败来源，不重复发网络请求；影视库复用同一面板且已有缓存不自动重拉，细节见 `library-view.md`。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适应布局；TV leanback 不加入这些区块。
