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
  `CastMember` 提供姓名、外文原名、角色与头像，`MediaComment` 提供作者、正文、1~5 星评分、日期与有用数。
- `MediaCandidate` 为候选面板条目；`MetadataCapability` 枚举声明 `REVIEWS`、`EPISODES`、`EPISODE_STILLS`、
  `IMDB_ID`、`ASYNC_ENHANCEMENT`；`MetadataProviderInfo` 提供来源状态（可用/已关闭/未配置 Key）与上次失败标记。
- `MediaMetadataService`：
  - `load(vod, callback[, tag])` 按标题、年份、类型匹配并优先回调节点，网络刷新后再回调；相同查询 single-flight。
  - `refresh` 重拉当前主源详情并重新聚合，不换源；锁定条目只重拉锁定来源，不清 `itemmap`。
  - `prefetch` 以最低优先级预取；`peekCached` 只读本地缓存供海报墙首屏展示。
  - `candidates(vod[, keyword], callback)` 并行搜索全部启用来源，按来源增量回调累计结果并去重，最后回调 `onComplete`；
    关键词重搜按 `VodQuery.fromKeyword` 构造查询。
  - `select` 写入手动锁定与映射（同时写条目级 `itemlock`/`itemmap`）后拉详情；`retryFrom` 只刷新指定来源并清该条目 `itemmap`，
    失败可回落、成功写主源偏好不做永久锁定。
  - `Callback` 支持 `onResult`、`onSupplementing`、`onSupplementFinished`、`onFailed`、`onComplete`。
- 数据层不向 `Vod` 写回网络结果；UI 按 `metadata_override` 合并百科字段与站点字段。
- 所有改动需通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。

### 数据源与匹配

- 主源顺序由 `MetadataEnrichmentPolicy.primaryOrder` 定义：动画 `Bangumi → AniList → TMDB → OMDb → 豆瓣 → Wikidata`；
  剧集 `TMDB → OMDb → TVmaze → 豆瓣 → Bangumi → Wikidata`；电影 `TMDB → OMDb → 豆瓣 → Wikidata`。
- 能力声明：TMDB 需 Key，含短评、分集、剧照与 IMDb；OMDb 需 Key，仅 IMDb 与详情；豆瓣含短评、剧照、IMDb 与异步增强；
  TVmaze 含分集、剧照与 IMDb；Bangumi、AniList 仅短评；Wikidata 仅 IMDb。来源不虚报能力。
- 标题归一化：繁转简、NFKC、去除季/集/画质/语言尾缀，NFD 分解剔除组合音标后 NFC 合成（不分解韩文音节、不做音译）。
- 评分由标题相似度（主标题与别名对照候选标题、原名取最高）× 100 加上季号、年份、类型、地区加权；
  准入规则为主链与面板共用：IMDb 一致直接采用，否则需综合分 ≥ 52 且（`titleSimilarity` ≥ 0.55 或索引命中标记）；
  别名轮额外要求年份差 ≤ 1 且媒体类型一致（缺失视为不冲突）；手动选择的候选视为可信。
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
  Bangumi、Wikidata 与 IMDb 解析的 User-Agent 统一为 `clevebitr/TV/<BuildConfig.VERSION_NAME> (Android) (https://github.com/clevebitr/TV)`。
- Provider 的 JSON 取值统一经 `JsonSupport` 薄封装，内部复用 catvod `Json` 解析与字符串读取，
  只补充数值/布尔容错、数组取值、HTML 清理与日期格式化；失败路径统一 `Log.w(TAG, 场景, e)`，可选字段容错不写日志。

### 双语别名与置信度

- `TitleDictionary` 正向解析（中文→外文）：豆瓣 `sub_title`（标题相似度 ≥ 0.9）→ Wikidata → TMDB；
  反向解析（非汉字→中文）：Wikidata 中文标签 → TMDB `zh-CN` → 豆瓣 suggest 中文标题。
- 正反向别名缓存为 `alias:v4:<out|in>:<normalized>:<year>`，共 30 天；确认无别名写 6 小时空结果，失败不写；
  整链限时 2.5 秒且全程后台执行，主线程零 I/O；既有公开调用保持正向语义。
- 别名解析带查询年份与媒体类型：豆瓣 suggest 仅按年份过滤（其 `type` 恒为 movie，不能区分剧集），
  TMDB 按 `media_type` 与首播/上映年份过滤；反向 TMDB 允许首条类型一致且年份差 ≤ 1 的结果，其余需原名相似度 ≥ 0.9。
- 编排器统一双语搜索：支持 `CHAIN`（主链准入）、`STRICT`（候补聚合与剧照回退的严格筛选）与 `PANEL`（候选面板）三种模式；
  主语言先搜，返回空或按当前模式筛不出可用候选时才用别名回退一次，最多两轮不递归；
  `STRICT` 使用 `MetadataEnrichmentPolicy.pickStrictCandidate`（IMDb 一致优先，其余按分数、年份差 ≤ 1、季号一致与标题相似度门槛），
  已缓存候选也须通过严格校验才采用；同一次加载或面板请求共享一份别名解析（成功、空结果、失败仅在操作内复用）；
  主语言命中时不解析别名；两轮全失败才记失败来源，一轮失败另一轮成功按成功处理；取消或丢弃任务不写缓存不回调。
- 候选合并按标题、原名、IMDb 编号与来源条目编号去重，同分保留主语言命中；TVmaze 不再内部解析别名，
  改为按别名搜索标记与索引命中标记兜底提分；OMDb 由 `ImdbDictionary` 使用别名，不再叠加第二轮回退。

### 编排与聚合

- 请求模式：`AUTO`（自动补全/预取，命中缓存先回调节点）、`REFRESH`（重拉当前来源）、
  `RETRY_FROM_PROVIDER`（指定源优先并按主源顺序回落）；同一 `queryKey` 共享任务，刷新与重试先丢弃旧任务。
- 缓存与绑定读取顺序：`itemlock:<itemKey>` → `lock:<queryKey>` → `itemmap:<itemKey>` 详情 →
  各来源 `map:v3` 映射详情；`resolveProvider` 命中有效 `itemmap` 来源时直接拉详情，指定源重试目标忽略绑定强制重搜。
  `itemmap` 在弱查询（`typeKnown=false`）下允许跨推导类型复用，完整查询类型冲突时忽略，且候选需通过准入校验。
- 主源详情成功后先回调展示，再由 `MediaMetadataAggregator` 补齐缺口：只补空不覆盖，主源字段优先；
  关键缺口含评分、演员少于 3 人、导演/编剧/公司/类型/简介/海报/年份/地区/时长/分集为空，短评缺失也视为缺口。
- 候补来源按缺口能力优先（缺短评优先评价源、缺剧照优先剧照源），最多尝试 3 个；聚合搜索经编排器传入的
  `SearchInvoker` 以 `STRICT` 双语包装执行，复用所属加载任务的别名解析、搜索/未命中缓存与取消状态；
  候选直接取委托返回的选中候选（不再二次筛选），失败来源按委托失败标记记录；异步增强来源等待 `onEnhancementFinished`；
  操作已取消或丢弃时委托立即回调空结果且不写缓存；聚合 10 秒看门狗兜底。
- 失败来源按条目有界保存，供来源面板标注「上次失败」；主链无资料、存在关键缺口且来源失败或指定源重试失败时
  通过 `Callback.onFailed` 通知 UI，旧资料保持不变。
- 编排器只保留流程控制，加载与搜索纯状态类型（`LoadOperation`、`Listener`、`AliasResolver`、`CacheHit`、`LockHit`、
  `SearchMode`、`SearchRound`、`SearchOutcome`、`SearchCallback`、`SearchInvoker`）位于同包包内文件，不改线程语义。

### 汉化与剧照

- `MetadataTranslator` 对简介与未收录类型在写入缓存前用 MyMemory 翻译（`en|zh-CN`），仅处理含拉丁字母且不含汉字的文本；
  长简介按段落与 450 字符分块串行请求，失败保留原文；翻译前先回调原文，完成后回调译文；同一详情只翻一次，
  关闭 `metadata_translate_enabled` 时清空缓存并跳过。
- 分集剧照回退：主链或主源增强结束后，对存在剧照缺口的分集按 `EPISODE_STILLS` 能力尝试最多 3 个来源，
  候补来源搜索走 `STRICT` 双语包装并复用所属任务的别名解析与搜索/未命中缓存，已缓存的 `map`/`search` 复用路径不变；
  按集号合并保留主源剧照，12 秒看门狗兜底；失败或空结果写 1 小时 `stills-miss:v1`，不清主流程未命中，
  失败来源只记录不触发补全失败提示。

### 缓存与限流

- 详情缓存键 `detail:v10:<provider>:<externalId>[:s季号]`；详情默认 TTL 14 天（设置 1~180 天），
  搜索 24 小时，搜索与详情空结果 1 小时，别名与 IMDb 30 天（确认无结果 6 小时），剧照未命中 1 小时。
- 搜索与未命中键按方向与实际关键词区分：`search:v5:<provider>:<queryKey>:<main|alias>:<hash>`、
  `miss:v5:...`；`hash` 为归一化关键词 SHA-256 前 8 字节，主语言未命中不影响别名结果；
  清理按来源与 `queryKey` 前缀走 Room `deleteByPrefix`，不整表载入。
- 条目绑定：`itemlock:<itemKey>` 手动锁定永不过期；`itemmap:<itemKey>` 为最近成功映射，TTL 同资料缓存；
  `select` 写 `lock`、`itemlock`、`itemmap` 并删 `preferred`；`fetchDetail` 成功写 `itemmap`；
  `retryFrom` 开始前删 `itemmap`；清空缓存一并清除，`clearLock` 只清 `lock:<queryKey>`。
- 内存 L1（128 条）+ Room L2；候选与映射缓存包含 `imdbId`、`titleSimilarity`、`indexHit`、
  `searchDirection`、`searchKeyword`，旧缓存缺失字段按空串/不可信处理。
- `RequestScheduler` 每来源独立令牌桶与单并发（TMDB 4 req/s、TVmaze 2 req/s、豆瓣/AniList/OMDb 0.5 req/s，
  其余 1 req/s），全局优先级 当前观看 > 手动刷新 > 预取；连接与读取超时 8 秒，429 遵循 `Retry-After`，
  5xx/超时指数退避最多重试 2 次，连续失败熔断 30 秒，401/403/418/451 直接计入熔断；
  调度键携带实际关键词（`search:<queryKey>:<normalizedKeyword>`），别名解析用 `alias:<keyword>`；
  执行请求为 OkHttp `Request` 打 tag `metadata:<provider>:<key>`，`Job` 持有在执行 `Call`，提供 `cancel(provider, key)`
  与 `cancelPrefix(provider, keyPrefix)`：在来源 lane 锁内移除排队/在途任务并标记取消，再取消在航 `Call`，
  被取消任务不回调、不重试、不计熔断失败；编排器丢弃旧任务时在释放自身 `lock` 后按 `query.key` 与季级 `detailQuery.key`
  分别以 `search:<key>:`、`search-entities:<key>:` 前缀取消全部来源搜索与 Wikidata 实体查询（季号不同时两者都取消），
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
- 状态行统一收敛加载、刷新、指定源重试、多源补位、剧照预取、未命中与补全失败提示；未匹配时自动弹候选面板一次，
  资料区提供「选择资料」「刷新」与指定源重试入口；影视库页面复用同一数据层，入口与同步细节见 `library-view.md`。
- 严禁破坏现有播放器触摸、选集、线路、清晰度、收藏、简介展开、Web 播放与自适应布局；TV leanback 不加入这些区块。
