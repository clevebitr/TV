# 影视资料刮削面板

## 综述

「刮削...」入口打开 MD3 底部面板 `MetadataScrapeDialog`，为单个影视条目提供匹配、来源管理与补全重试能力。
面板分「匹配 / 来源 / 补全」三个选项卡；主来源、候补来源顺序与启停、候补覆盖开关按条目持久化；
支持逐来源分步重试、重新聚合、字段缺口展示与重置条目。面板内操作直接走统一数据层，宿主按回调渲染结果。

## 目录

- 入口与宿主协作
- 面板结构
- 会话与取消
- 公开数据接口
- 条目配置与持久化
- 来源状态与诊断
- 字段缺口与来源追踪
- 合并与覆盖规则
- 步骤重试与重置

## 细节

### 入口与宿主协作

- `VideoActivity` 与 `LibraryDetailActivity` 的资料区入口文案为「刮削...」（默认英文 `Scrape...`），
  点击打开 `MetadataScrapeDialog`；`vod` 通过 Fragment arguments 保存，界面重建后可恢复。
- 宿主页面实现 `MetadataScrapeDialog.Listener`，面板仅在存活且需要宿主反馈时转发 `onScrapeStarted/Result/Supplementing/Failed/Completed`；配置保存等不回馈宿主的操作不触发宿主回调。
  宿主负责刷新详情渲染，不重复发网络请求。未匹配时 `VideoActivity` 自动打开面板一次并落在匹配页。
- `FragmentManager.isStateSaved()` 时跳过展示并记录日志；关闭面板时取消绑定到该面板会话的所有在途操作、候选搜索与配置保存，
  已取消操作不再写缓存或回调宿主。

### 面板结构

- 顶部标题与三个 48dp `TabLayout` 选项卡（匹配 / 来源 / 补全），内容区随选中页切换，操作按钮触控高度 48dp。
  - **匹配**：关键词输入框与搜索按钮（搜索中禁用防重入）、加载指示器、失败来源提示、候选列表
    （条目可聚焦可点击，支持遥控器与键盘；按 `MediaCandidate.getScore()` 降序取前 30 条；每行展示序号、片源、类型、年份、
    地区、匹配分，非 HIGH 置信度显示「待核对」标记）、来源筛选横幅与清除按钮。当前生效候选按 `state.metadata` 的
    provider 定位来源：双方都有 externalId 时按 externalId 匹配；双方都没有 externalId 时才回退标题与季号；
    仅一侧有 ID 时不匹配，避免把同源候选全部标为当前；季号任一侧未知（≤0）或相等即视为一致。
    命中项显示「当前」标记与选中样式，state 刷新、筛选、重搜与清除筛选后保持高亮；点击候选调用 `select`，
    操作完成且收到结果时提示一次成功。用户主动搜索时清除旧来源筛选。
    候选模型公开分数、相似度、索引命中、搜索轮上下文与置信度。
  - **来源**：顶部提示「更改后点击重新聚合或来源重试生效」；来源卡片展示名称、角色、可用状态、最近状态（按枚举本地化）、能力与贡献字段，
    相同文案的可用状态与最近状态只显示一次；操作区为「设为主来源」「查看候选」「重试...」按钮，重试弹出 Material3 单选列表，
    列出「全部重试 / 重新搜索 / 重试详情 / 重试增强」（增强仅异步增强来源显示）；候补卡片保留开关与上移/下移。
    仅刷新忙碌来源行的局部状态，避免整表重绑导致焦点丢失。
  - **补全**：关键字段与来源列表（缺失显示占位）、覆盖开关（条目级持久化，带无障碍描述与标签关联）、
    「重新聚合」、「重置条目」（二次确认）；状态不可用时显示明确空态。
- 操作进行时显示行内进度并禁用交互，完成后先重新拉取 `scrapeState` 再恢复操作，失败保留旧资料并提示失败来源。
- 面板在横屏全屏场景启用 Material3 侧边面板，其余场景沿用 Material3 底部面板默认宽度约束，
  不额外改动根布局宽度，避免宽窗下内容与面板容器尺寸不一致而被裁切。
- 文案与分隔符位于 `values/`、`values-zh-rCN/`、`values-zh-rTW/`，三套键保持一致。

### 会话与取消

- 面板持有操作会话标签 `sessionTag` 与候选会话标签 `candidateTag`；
  `onDestroyView` 取消两个标签对应任务（含 `saveScrapeConfig` 的后台写入与回调），并递增代次丢弃迟到回调。
- 候选搜索同一时间只允许一轮；新搜索先取消上一轮并清除来源筛选，来源返回与完成回调按轮次令牌校验。
- 数据层候选面板使用独立调度命名空间（`query.forSearchScope("panel<id>:")`）与最高优先级 `PANEL`，不会被条目自动任务的搜索取消误伤；
  同一 `queryKey` 启动新候选会话时旧会话自动取消并回调完成；取消与来源失败竞态下完成回调只投递一次，取消后不再推进别名回退。

### 公开数据接口

- `ScrapeStep`：`ALL`、`SEARCH`、`DETAIL`、`ENHANCEMENT`。
- `ScrapeConfig`：`getSecondaryOrder()` 按顺序保存启用的候补来源 ID，`isOverrideExisting()` 控制候补能否覆盖主来源字段。
- `ScrapeSourceInfo`：`getProviderId()`、`getSourceName()`、`getState()`（`MetadataProviderState`）、
  `getRole()`（`PRIMARY`/`SECONDARY`/`DISABLED`/`INACTIVE`）、`getSecondaryOrder()`、`isEnabled()`、
  `getCapabilities()`、`isLastFailed()`、`getStatus()`（枚举，由 UI 映射文案）、`getFields()`。
- `ScrapeState`：主来源 ID 与名称、覆盖开关、来源列表、当前资料、缺失字段、字段来源映射、
  `criticalFields()` 静态全量关键字段清单、按类型适用的 `getCriticalFields()`、已保存完整候补顺序 `getSecondaryOrder()`（未保存为 null）。
- `MediaMetadataService` 面板接口（除无需取消的 `scrapeState` 外均支持可选会话 `tag` 重载并通过 `cancel(tag)` 取消）：
  - `scrapeState(vod, callback)` 异步读取条目配置、来源状态与当前资料；
  - `setPrimarySource(vod, providerId, callback[, tag])` 自动匹配最佳候选、写入手动绑定并拉详情聚合；
  - `retryProvider(vod, providerId, step, callback[, tag])` 按步骤重试指定来源；
  - `reaggregate(vod, callback[, tag])` 重新拉取当前主来源详情作为干净基线，按最新配置重新聚合、翻译与提交；失败保留旧资料并回报失败来源；
  - `saveScrapeConfig(vod, config, callback[, tag])` 只保存配置并回传缓存资料，不发网络，会话取消时抑制过期写入与回调；
  - `resetEntry(vod, callback[, tag])` 清除锁定/配置/映射/搜索未命中与相关详情缓存后以 AUTO 重刮；
  - `candidates(vod, keyword, callback[, tag])` 与 `select(vod, candidate, callback[, tag])`。
- 数据层复用 `MetadataScrapeChain` 阶段管线、`MetadataDetailSession`、`MetadataSearchEngine`、
  `MetadataCandidateEvaluator`、`MetadataCache` 与 `MetadataSourceDiagnostics`，不在面板侧另写请求流程。

### 条目配置与持久化

- 条目键优先 `VodQuery.itemKey`（`siteKey|vodId|cid`），缺失退回 `queryKey`；键 `itemcfg:<identity>`，
  kind `item_config`，复用 `MediaMetadataCache` 表与 Gson 序列化，不过期，仅重置条目或清空缓存时删除。
- 保存完整候补顺序（含停用/缺 Key 等当前不可用来源），读取时跳过主来源、停用与不可用来源；面板以该完整顺序为基准增删/移动并保存，
  未保存配置时回退现有 SECONDARY 顺序；默认策略按能力优先且最多 3 个。
- 覆盖开关与全局 `metadata_override` 互不影响：后者决定展示时百科与站点字段的优先关系，
  前者只决定候补来源能否覆盖主来源已有字段。

### 来源状态与诊断

- `MetadataSourceDiagnostics` 按 `queryKey` 有界（LRU 64）保存每个来源最近状态、原因与时间；
  搜索、详情、聚合、候选与重试路径统一记录，来源成功清除失败标记与操作失败集合。
- `scrapeState` 合并 Provider 可用性、条目配置角色/顺序、最近状态与失败标记、能力以及由 `fieldSources` 反推的贡献字段；
  读取在后台执行，结果在主线程回调。
- 面板通过状态枚举映射本地化文案（已命中/无结果/搜索失败/详情失败/已关闭/未配置 Key/待尝试），数据层不传中文展示串；
  候选搜索使用面板会话独立命名空间，不写入条目级 `MetadataSourceDiagnostics`，不覆盖自动刮削的最近状态。

### 字段缺口与来源追踪

- `MediaMetadata.getFieldSources()` 为字段 key → 来源 providerId 的不可变映射，覆盖展示与聚合字段：
  `title/originalTitle/overview/posterUrl/backdropUrl/year/area/genres/directors/writers/productionCompanies/cast/
  comments/rating/ratingCount/ratingSource/contentRating/runtimeMinutes/episodes/imdbId`。
- 主来源详情成功时写入主来源 ID；聚合合并、异步增强、剧照回退与翻译结果均按字段更新来源并保留已有来源；
  详情缓存 DTO 序列化字段来源，旧缓存缺失解析为空映射。
- `ScrapeState.getMissingFields()` 按类型适用的 `getCriticalFields()` 逐字段判断：电影不把分集视为适用/缺失，
  补全页不显示该行；演员少于 3 人与 `needsKeySupplement` 同口径，其余字段与聚合缺口判定共用同一谓词；
  静态 `criticalFields()` 保留全量兼容，界面字段名映射集中在 `MetadataFieldLabels`。

### 合并与覆盖规则

- 覆盖关闭：只补空，主来源已有字段不覆盖，短评累计合并，分集按集号合并且主源剧照不被覆盖。
- 覆盖开启：候补来源非空字段可覆盖当前值（文本、评分、类型、导演/编剧、公司、演员、海报、背景图、年份、地区、
  时长、分级、原名与评分来源/人数）；短评仍累计，分集仍按集号补缺保护剧照；空字段不覆盖，署名追加。
- 配置修改不自动发请求，用户点击「重新聚合」或来源重试时按新配置生效；重新聚合先按当前主来源重新拉取详情作为干净基线，
  关闭候补来源或覆盖开关后旧字段可正确回退；`setPrimarySource`/`resetEntry` 内部使用最新配置。

### 步骤重试与重置

- `ALL`：清该来源映射/搜索/未命中与对应详情缓存后重跑搜索、准入、详情与异步增强，按角色写回。
- `SEARCH`：只清该来源搜索与未命中，重新搜索；映射未变且已有详情时复用，否则继续拉详情。
- `DETAIL`：保留映射，清对应季号详情缓存后强制重拉详情与异步增强；无映射时失败并提示先重试搜索。
- `ENHANCEMENT`：仅 `ASYNC_ENHANCEMENT` 来源可用；拉取详情但只接收异步增强字段（短评、演员、剧照与空 IMDb 编号）并合入当前资料，
  不覆盖主来源基础字段与已翻译字段。
- 操作启动时丢弃同条目在跑旧任务，进行中校验操作令牌，失败保留旧资料并回报失败来源；
  `resetEntry` 清理锁定/配置/映射/搜索未命中/剧照未命中与相关详情缓存后以 AUTO 重刮。
