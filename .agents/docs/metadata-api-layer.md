# 影视资料来源 API 层收敛

## 综述

影视资料模块中 Provider 与辅助解析器（`ImdbDictionary`、`TitleDictionary`、`WikidataTitle`）各自重复实现了
豆瓣、TMDB、TVmaze、Wikidata 的端点拼接、请求头与基础 JSON 解析，`ImdbDictionary` 还复制了候选评分公式，
多个 Provider 复制了 `addUnique`/`parseMinutes`/`containsLatin`/`hasHangulKana` 等小工具。本次抽出包内
来源 API 层（`*Api`）承载端点与基础解析，Provider 与字典只保留业务映射与筛选；同时收敛评分与小工具、
为详情调用提供统一入口，并明确模块分层职责。不改变行为、缓存键、公开 API 与 UI。

## 目录

- 分层约定
- 豆瓣 API
- TMDB API
- TVmaze API
- Wikidata API
- 评分与小工具收敛
- 详情调用入口与职责文档
- 验收约束

## 细节

### 分层约定

- `*Api`（包内新类）：端点 URL 拼接、请求头/UA、调度器入队、基础 JSON 解析为轻量 DTO 或字段集合；
  不负责候选评分、缓存、详情模型构建与 UI 语义，不引用任何 `*Provider` 类。
- `*Provider`：实现 `MetadataProvider` 契约，调用 `*Api` 获取数据并映射为候选/详情模型、计算评分、声明能力。
- `TitleDictionary`/`WikidataTitle`/`ImdbDictionary`：译名与 IMDb 解析链，网络访问复用 `*Api`。
- 编排与规则职责保持不变：`MetadataSearchEngine`（双语搜索）、`MetadataCandidateEvaluator`（准入/选优）、
  `MetadataSourceDiagnostics`（来源状态）、`MetadataEnrichmentOrchestrator`（任务生命周期）、
  `MediaMetadataAggregator`（合并）、`MetadataTranslator`（汉化）、`MetadataCache`（缓存与绑定）。
- `*Api` 中 Provider ID 字符串集中在各自 API 类常量，Provider 的 `ID` 引用同一值；`RequestScheduler` 的
  provider 参数、调度键、优先级与请求头必须与现状逐字一致。

### 豆瓣 API

- `DoubanApi`：常量 `ID="douban"`、`SUGGEST_URL`、`SUBJECT_URL`；请求头保持移动端 UA、`Referer`、
  `Accept`（与现有豆瓣请求一致）。
- `SuggestItem`：不可变字段 `id`、`title`、`subTitle`、`year`、`type`；`suggest(keyword, schedulerKey, priority, callback)`
  回调 `(List<SuggestItem> items, boolean ok)`：仅 HTTP 失败或解析异常时 `ok=false`；合法 JSON 但无数组/空数组
  返回空列表且 `ok=true`（保持现有负缓存判定口径）。调用方自带的调度键原样传入。
- 调用方映射保持不变：
  - `DoubanProvider.searchCandidates` 用建议项构建候选（跳过非 movie/tv、字段映射、评分与 `mediaType=query.mediaType` 不变）；
  - `ImdbDictionary.lookupDouban` 用建议项与共享评分公式选择 subject，再经
    `DoubanApi.subjectImdb(subjectId, schedulerKey, priority, callback)` 请求条目页并解析 `IMDb: ttXXXX`
    （原有调度键 `"imdb-page:"+subjectId`、UA/Referer/Accept 与解析逻辑保持不变）；
  - `TitleDictionary` 正反向豆瓣别名选择逻辑（按年份与 `sub_title` 相似度）改用 `SuggestItem`，调度键保持
    `"alias:"+keyword`，`ok` 语义不变。
- 豆瓣详情、短评、演职员、剧照等仅 `DoubanProvider` 使用的端点可留在 Provider，或由 API 提供请求构造，
  但不得改变 URL/参数/Referer/调度键。

### TMDB API

- `TmdbApi`：常量 `ID="tmdb"`、`BASE`；请求保持 Accept JSON、`api_key`、`language=zh-CN` 参数与现有顺序/值。
- `SearchItem`：不可变字段 `id`、`mediaType`（movie/tv）、`title`、`originalTitle`、`year`、`area`
  （`origin_country` 首项经 `TitleMatcher.countryName`，缺失为空）；`search(searchType, keyword, apiKey, schedulerKey, priority, callback)`
  支持 `searchType` 取 `movie`/`tv`/`multi`，回调 `(List<SearchItem> items, boolean ok)`；缺 Key 或 URL 失败时
  `ok=false`（调用方在调用前仍保持自身的 Key/开关前置判断与原有回调错误语义）。
- `externalImdbId(type, externalId, apiKey, schedulerKey, priority, callback)` 请求
  `/{type}/{id}?api_key&language=zh-CN&append_to_response=external_ids` 并解析 `external_ids.imdb_id`/`imdb_id`；
  另提供静态 `imdbId(JsonObject detail)` 供 `TmdbProvider` 详情解析复用（字段口径不变）。
- 调用方映射保持不变：`TmdbProvider.searchCandidates`（按查询 mediaType 组装候选与区域/评分）、
  `TitleDictionary.resolveTmdb` 正反向筛选（`multi`、类型/年份过滤、原文对照与首条兼容规则）、
  `ImdbDictionary.lookupTmdb`（`tv`/`movie`/`multi` 选择 + shared 评分 + external imdb 获取）。

### TVmaze API

- `TvMazeApi`：常量 `ID="tvmaze"`、`BASE`；请求保持无额外 UA、Accept JSON、`embed[]` 参数不变。
- `ShowItem`：不可变字段 `id`、`name`、`year`、`area`（network/webChannel 国家名或代码映射口径不变）；
  `searchShows(keyword, schedulerKey, priority, callback)` 回调 `(List<ShowItem> items, boolean ok)`；
  `showExternalImdb(showId, schedulerKey, priority, callback)` 请求 `/shows/{id}` 并解析 `externals.imdb`；
  静态 `imdbId(JsonObject show)` 供 `TvMazeProvider` 详情解析复用。
- `TvMazeProvider.searchCandidates` 仅处理 tv、由 ShowItem 组装候选（含首位候选别名/非拉丁兜底提分逻辑不变）；
  `ImdbDictionary.lookupTvmaze` 用 ShowItem 与共享评分选 id 后调用 `showExternalImdb`；调度键保持
  `MetadataCache.searchScheduleKey(query.key, keyword)` 与 `"imdb-search:"+normalize(keyword)` 等现值。

### Wikidata API

- `WikidataApi`：常量 `ID="wikidata"`、`API_BASE`、UA 使用 `MetadataHttp.USER_AGENT`。
- `parseSearchIds(JsonObject root)` 返回 QID 列表（去重、保持顺序、只接受 `Q` 开头），供
  `WikidataProvider`/`WikidataTitle`/`ImdbDictionary` 共用；
  `pickLabel(JsonObject labels, String[] languageOrder)` 按语言顺序取首个非空标签，供
  `WikidataTitle` 英文/中文标签及 `WikidataProvider` label 解析复用（各自语言优先级保持现值）。
- `searchEntities(keyword, language, limit, schedulerKey, priority, callback)` 请求 `wbsearchentities`
  （`format=json`、`uselang=zh`、`type=item`）返回 `(List<String> ids, boolean ok)`；
  `fetchEntities(ids, props, languages, sitefilter, schedulerKey, priority, callback)` 请求 `wbgetentities`
  返回 `(JsonObject root, boolean ok)`；参数为空时保持现有省略行为（`sitefilter` 等）。
- 调用方保留各自调度键、语言与 limit：WikidataProvider 搜索/实体查询/详情，WikidataTitle 正向/反向标题与标签，
  ImdbDictionary 的 IMDb search/claims；`parseWikidataId` 可保留在 ImdbDictionary 或移入 API，行为一致。
- WikidataProvider 详情字段映射、P31 影视类型过滤、P577 年份、sitelinks 摘要与属性 claim 解析仍留在 Provider。

### 评分与小工具收敛

- `TitleMatcher` 新增 `lookupScore(String normalizedKeyword, String candidateTitle, String candidateOriginalTitle, int candidateYear, String candidateType, @Nullable String queryMediaType, int queryYear)`：
  口径与 `ImdbDictionary` 现有候选评分逐项一致（标题/原名归一化相似度取最大 × 100；查询与候选类型均非空时
  同类型 +6、异类型 -6；双方年份均 > 0 时同年 +8、差 1 年 +2、否则扣除 `min(42,(diff-1)*7)`）；
  `ImdbDictionary` 的豆瓣/TMDB/TVmaze/OMDb 候选筛选统一改用该入口（TVmaze 不参与类型加减分时传空类型或不传参数，
  需保持数值完全一致；阈值与排序规则保持各自现值）。
- 新增包内 `MetadataUtil`（或并入合适现有工具类）提供：
  - `addUnique(Collection<String>, String)`：先逐处核对现有 addUnique 实现（是否 trim/忽略空串/是否去重）一致后替换
    AniList/Bangumi/Douban/Tmdb/TvMaze 的私有副本；语义不一致处保留调用方差异或参数化，禁止改变输出集合。
  - `parseMinutes(String)`：核对 Douban 与 OMDb 现有实现（前导数字、无数字返回 0），一致则共用，不一致则共用核心并
    保留调用方差异；`containsLatin`/`hasHangulKana` 等价文本判断合并到共享工具，替换 DoubanProvider/TvMazeProvider/
    TitleDictionary 等私有副本。
- 不做与本次无关的 Provider 业务改写。

### 详情调用入口与职责文档

- 新增包内 `MetadataDetailSession`（或等价名）统一主链与剧照回退的 `provider.detail` 调用样板：封装
  `provider.detail(detailQuery, externalId, priority, DetailCallback)` 的 try/catch 与基础回调转发
  （`onResult`、`onEnhanced`、`onEnhancementFinished`），调用方通过小接口实现各自的缓存/合并/收尾逻辑；
  `MetadataEnrichmentOrchestrator.fetchDetail` 与 `fetchStillsDetail` 改用该入口，保持既有回调顺序、
  异步增强等待、取消检查与看门狗语义完全一致。
- 更新 `.agents/docs/media-metadata.md` 的「契约与公开接口」或新增「职责分层」小节，写清 Api/Provider/Dictionary/
  Orchestrator/Aggregator/SearchEngine/Evaluator/Cache/Diagnostics 的职责边界与刮削主流程顺序
  （查询构造 → 主来源解析 → 详情与增强 → 聚合补位 → 汉化 → 剧照回退），保持文档 ≤200 行、现状说明、不写流水账。
- 不改 `.agents/docs/metadata-scrape-panel.md`、`.agents/docs/metadata-architecture-refactor.md`、
  `.agents/docs/metadata-api-layer.md`。

### 验收约束

- 严格行为兼容：请求 URL/参数/Header/UA、RequestScheduler 的 provider ID/调度键/优先级、回调 failed/ok 与
  负缓存口径、候选过滤与评分排序、详情解析默认值、缓存键版本（`map:v4`/`miss:v6`/`itemmap:v2` 等）
  和所有公开 API 签名均不得变化。
- 不修改 UI 布局/弹窗/Activity、Room 表与迁移、Provider 接口签名；保持工作区已有未提交修复与重构成果。
- metadata 包内不得出现 `catch (Throwable`，异常路径按项目规范记录日志且不打印 Key/敏感信息。
- 清除 javac 中间产物后执行
  `sh gradlew --no-build-cache :app:compileMobileDebugJavaWithJavac :app:compileLeanbackDebugJavaWithJavac`
  两 flavor 通过；`git diff --check` 通过。
