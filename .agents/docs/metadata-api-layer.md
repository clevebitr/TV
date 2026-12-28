# 影视资料来源 API 与分层

## 综述

影视资料模块按「API 边界 → Provider → 搜索/评估 → 阶段管线 → 缓存与调度」分层。
`*Api` 类集中端点拼接、请求头、额度控制与基础 JSON 解析；Provider 只做业务字段映射、评分与能力声明；
跨来源共用的归一化、数值解析、国家名与 JSON 兜底收敛在 `MetadataUtil`/`TitleMatcher`/`JsonSupport`，避免各来源复制实现。

## 目录

- 分层约定
- 现有 `*Api` 覆盖范围
- 仍在 Provider 内的端点
- 共享工具与评分
- 详情会话与阶段管线
- 约束

## 细节

### 分层约定

- `*Api`（包内类）：端点 URL/请求构造、请求头与 UA、调度器入队、基础 JSON 解析为轻量 DTO；
  不计算候选评分、不读写缓存、不引用具体 Provider。
- `*Provider`：实现 `MetadataProvider`，映射候选与详情、计算评分、声明能力并实现分季、剧照与异步增强兜底。
- `TitleDictionary`/`WikidataTitle`/`ImdbDictionary`：译名与 IMDb 解析链，网络访问复用对应 `*Api`；
  译名单来源步骤超时 2.5 秒、整链限时 6 秒，超时/失败不写空负缓存且不再推进后续来源。
- `RequestScheduler` 的 provider ID、调度键与优先级由调用方统一传入；优先级 `PANEL > CURRENT > MANUAL > PREFETCH`，
  面板候选与面板触发的别名解析走 `PANEL`；搜索调度键基于 `VodQuery.searchKey`（默认为查询键，面板会话使用独立前缀），
  令牌桶与重试退避等待可取消。

### 现有 `*Api` 覆盖范围

- `DoubanApi`：`suggest`、`subjectImdb` 与 `SuggestItem`；豆瓣请求头（移动端 UA、Referer、Accept）与 suggest 解析在此。
- `TmdbApi`：`search`、`findByImdb`、`externalImdbId`、`imdbId` 与 `SearchItem`（带 `imdbId` 字段标记直查命中）；
  `api_key`、`language=zh-CN` 与图片路径拼接口径集中在此。
- `TvMazeApi`：`searchShows`、`showExternalImdb`、`imdbId` 与 `ShowItem`（含 network/webChannel 国家名归一化）。
- `WikidataApi`：`searchEntities`、`fetchEntities`、`parseSearchIds`、`pickLabel`；语言、props 与 limit 由调用方传入。
- `OmdbApi`：`BASE`、`detailRequest`、`searchRequest`、`isResponseOk`、`isApiError`、`field`（过滤 `N/A`）、
  `acquireRequest`/`noteApiError` 与每日免费额度、无效 Key 短路（配额键存 `Prefers`，与展示偏好分离）；
  `OmdbProvider` 与 `ImdbDictionary` 共用该边界，不再各自复制 base/请求/配额逻辑。

### 仍在 Provider 内的端点

- `DoubanProvider`：详情、短评、演职员、剧照请求与解析；图片 URL 追加 Referer；详情类型失败切换重试。
- `TmdbProvider`：详情、分季、剧集解析。
- `TvMazeProvider`：详情、分季与嵌入分集解析。
- `WikidataProvider`：实体详情、claim 解析与中文维基摘要 REST 请求。
- `AniListProvider`、`BangumiProvider`：GraphQL/REST 端点与解析在 Provider 内（无独立 API 类）。
- `MetadataTranslator`：MyMemory 请求构造与分段翻译在翻译器内。

### 共享工具与评分

- `TitleMatcher`：标题归一化、清理与搜索词、年份与季号解析、`containsCjk`、`countryName`（同时接受两位码与英文全称）、
  `regionKey`、`score`、`titleSimilarity`、`lookupScore`。
- `MetadataUtil`：`addUnique`、`join`、`parseLeadingInt`、`extractImdbId`、`normalizeImdbId`、`containsLatin`、
  `hasHangulKana`、`hasAliasScript`。
- `JsonSupport`：复用 catvod `Json` 取值；`parseObject`/`parseArray` 解析失败记录日志；其余单字段容错为可证明无害的静默兜底。
- `MetadataHttp`：统一 `BuildConfig.VERSION_NAME` User-Agent 与移动端/桌面 UA 常量。
- 候选装配统一使用 `MetadataCandidate.of(query, providerId, externalId, mediaType, title, originalTitle, year, area)`；
  特殊来源（TVmaze 别名兜底提分、AniList 多标题、OMDb 直接 match、豆瓣以查询类型为详情路径）在工厂结果上追加调整。
- `MetadataCandidate` 保存评分、相似度、索引命中、搜索轮上下文、`titleSeason` 与 `confidence`，
  `MediaCandidate.toMapping()` 完整透传；置信度由 `MetadataCandidateEvaluator` 按硬约束与 top1/top2 裕度计算。

### 详情会话与阶段管线

- `MetadataDetailSession.start(provider, query, externalId, priority, awaitEnhancement, timeout, listener)`：
  结果单次投递；声明等待异步增强且基础结果成功时，`onEnhancementFinished` 保证只回调一次（来源漏回调由看门狗兜底）。
- 主链、候补聚合、剧照回退、面板重试与重新聚合全部经该会话调用详情，不再各自编写回调转发与看门狗；
  重新聚合先按当前主来源拉取详情作为干净基线，再进入原有聚合、翻译与提交管线。
- `MetadataScrapeChain` 固定阶段 `BINDING → SEARCH → DETAIL → ENHANCE → AGGREGATE → TRANSLATE → STILLS → COMMIT`，
  阶段推进写入 `MetadataOperation.Phase`；详情与异步增强由 `collectDetail` 统一收集，面板搜索由 `searchScrape` 统一兜底，
  主来源写入与最终发布分别走 `applyPrimaryResult`、`finalizeScrapeResult`/`publishResult`。
- `MetadataEnrichmentOrchestrator` 只管理来源注册、操作注册表与会话标签取消、回调投递、候选面板与状态快照入口；
  `MetadataCacheLookup` 集中缓存绑定解析与清理，`MetadataScrapeStateProjector` 装配 `ScrapeState`。
- `MediaMetadataAggregator` 仅保留字段合并、增强合并（含仅增强模式补空 IMDb 编号）、字段来源标注与分集/演员/短评去重等纯函数，不发请求不持状态；
  缺口判定口径由 `MetadataEnrichmentPolicy` 统一。

### 约束

- 不改变缓存键版本（`detail:v10`/`search:v6`/`miss:v6`/`map:v5`/`itemmap:v3`/`alias:v5`）与 `MetadataProvider` 接口签名。
- 新增来源优先补齐其 `*Api` 与 `MetadataCapability` 声明，共享工具先查 `MetadataUtil`/`TitleMatcher` 是否已有等价实现。
- metadata 包内不得出现 `catch (Throwable`，统一捕获 `Exception`，异常路径记录日志且不打印 Key/敏感信息。
