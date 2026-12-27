# 影视资料刮削面板

## 综述

将现有「选择资料」与「指定源重试」整合为 MD3 底部滑出面板「刮削...」，为单个影视条目提供完整的
匹配、来源管理与补全重试能力。面板分「匹配 / 来源 / 补全」三个选项卡；第一来源、候补来源顺序与启停、
是否允许候补覆盖主来源已有字段均按条目持久化；支持逐来源整条/分步重试、重新聚合、字段缺口与来源展示、
重置条目。保留各页面「刷新」按钮，移除旧的选择资料/指定源重试入口与弹窗。

## 目录

- 入口与交互
- 面板结构
- 公开数据接口
- 条目配置与持久化
- 来源状态与诊断
- 字段缺口与来源追踪
- 合并与覆盖规则
- 步骤重试与重置
- 改动约束

## 细节

### 入口与交互

- `VideoActivity` 与 `LibraryDetailActivity` 的资料区「选择资料」按钮文案改为「刮削...」（默认英文 `Scrape...`），
  点击打开 `MetadataScrapeDialog`（继承现有 `BaseBottomSheetDialog`，MD3 底部滑出）。
- 移除状态行「指定源重试」按钮与 `MetadataRetryDialog`，移除 `MetadataSelectDialog` 独立入口；
  「刷新」按钮保留原语义；未匹配时自动弹面板的行为保留，自动打开落在「匹配」页且每个条目每轮只弹一次。
- 面板内的操作直接更新数据层与缓存，并通过监听回调把最新资料与失败来源告知宿主页面；
  宿主页面负责刷新详情渲染，不再自行发网络请求；关闭面板不改变已有资料。

### 面板结构

- 顶部标题「刮削」+ 三个 `TabLayout` 选项卡，内容区随选中页切换（不引入 ViewPager2 生命周期复杂度）：
  - **匹配**：关键词输入框与搜索按钮、加载指示器（全部来源返回前一直可见，已有增量候选也不提前隐藏）、
    失败来源提示、候选列表（复用 `MetadataCandidateAdapter` 样式与增量追加去重）；点击候选即选为该条目
    主来源并锁定（沿用 `select`）；从来源页「查看候选」跳转时按来源过滤候选并提供清除过滤。
  - **来源**：列出所有来源卡片：名称、角色（主来源 / 候补第 N / 已停用 / 不可用）、可用状态
    （可用 / 已关闭 / 未配置 Key）、上次失败标记、最近状态与失败原因、能力与贡献字段；操作包括
    「设为主来源」（自动匹配该源最佳候选并锁为主来源）、「查看候选」（跳匹配页并过滤该来源）、
    候补启用开关、上移/下移调整候补顺序、逐步骤重试按钮（整条 / 搜索 / 详情 / 增强，增强仅对有
    `ASYNC_ENHANCEMENT` 能力的来源显示）。
  - **补全**：字段缺口与来源列表（每个关键字段显示已有值来源或缺失）、「允许候补覆盖主来源已有字段」开关
    （条目级持久化）、「重新聚合」按钮、「重置条目」按钮（二次确认；清除该条目锁定/映射/条目配置/未命中缓存
    后重新自动刮削）。
- 面板操作期间显示行内加载态；操作完成或失败后重新拉取 `scrapeState` 刷新当前页；失败保留旧资料并提示失败来源。
- 布局复用 Material 3 控件与现有样式，窄屏横向按钮区可横向滚动；`values/`、`values-zh-rCN/`、`values-zh-rTW/`
  同步新增文案。

### 公开数据接口

`com.fongmi.android.tv.metadata` 新增公开模型（UI 只通过这些类与 `MediaMetadataService` 交互）：

- `ScrapeStep`（枚举）：`ALL`、`SEARCH`、`DETAIL`、`ENHANCEMENT`。
- `ScrapeConfig`：条目级配置，`getSecondaryOrder()` 返回按顺序排列的来源 ID 列表（仅含启用的候补来源）、
  `isOverrideExisting()` 返回是否允许候补覆盖主来源已有字段；带 builder 或 setter 便于 UI 构造。
- `ScrapeSourceInfo`：`getProviderId()`、`getSourceName()`、`getState()`（可用/已关闭/未配置 Key）、
  `getRole()`（主来源/候补/停用/未参与）、`getSecondaryOrder()`（候补序号，非候补为 -1）、`isEnabled()`、
  `getCapabilities()`、`isLastFailed()`、`getStatus()`（待尝试/已命中/无结果/搜索失败/详情失败/已关闭等）、
  `getStatusText()`、`getFields()`（该来源贡献的字段 key 列表）。
- `ScrapeState`：`getPrimaryProviderId()`、`getPrimarySourceName()`、`getOverrideExisting()`、
  `getSources()`、`getMetadata()`（当前合并结果，可为 null）、`getMissingFields()`（缺失字段 key 列表）、
  `getFieldSources()`（字段 key → 来源 ID）。
- `MediaMetadataService` 新增：
  - `scrapeState(Vod vod, ScrapeStateCallback callback)`：异步读取条目配置、来源状态、当前资料与字段来源，
    主线程回调。
  - `setPrimarySource(Vod vod, String providerId, Callback callback)`：将该来源自动匹配最佳候选并写入手动锁定
    （`lock`/`itemlock`/`itemmap`），拉取详情并按条目配置重新聚合；失败保留旧资料并回调失败。
  - `retryProvider(Vod vod, String providerId, ScrapeStep step, Callback callback)`：按步骤重试指定来源。
  - `reaggregate(Vod vod, Callback callback)`：保留当前主来源与详情，按最新条目配置重新聚合候补来源字段。
  - `saveScrapeConfig(Vod vod, ScrapeConfig config, Callback callback)`：保存条目级候补顺序/启停/覆盖开关，
    返回最新合并结果（不主动发网络，重新聚合由用户触发；`setPrimarySource`/重试操作按新配置生效）。
  - `resetEntry(Vod vod, Callback callback)`：清除该条目锁定、条目配置、映射、搜索/未命中缓存与相关详情缓存，
    再按默认来源顺序重新自动刮削。
  - 既有 `load`/`refresh`/`prefetch`/`candidates`/`select`/`retryFrom`/`providers`/`sourceName` 保留兼容；
    `retryFrom` 复用 `retryProvider(ALL)` 的底层实现，不再维护平行流程；新 UI 不再直接使用。
- `setPrimarySource` 复用 `select` 的锁定/映射写入（`MetadataCache.putManualBinding`）与详情加载路径；
  `reaggregate` 复用 `MediaMetadataAggregator`；`resetEntry` 复用缓存清理工具；字段来源复制收敛为单一共享方法
  （`MetadataTranslator.rebuild`、缓存与聚合共同使用）。
- 搜索/详情/准入/诊断全部复用既有单一实现：`MetadataSearchEngine`（含 STRICT 模式与别名解析）、
  `MetadataCandidateEvaluator`、`MetadataDetailSession`、`MetadataCache` 绑定/清理助手、
  `MetadataSourceDiagnostics` 与 `*Api` 来源客户端；不得在刮削操作里另写一套搜索或详情请求流程。

### 条目配置与持久化

- 条目键优先使用 `VodQuery.itemKey`（`siteKey|vodId|cid`），缺失时退回 `queryKey`；缓存键
  `itemcfg:<itemKey 或 queryKey>`，复用 `MediaMetadataCache` 表与候选 JSON 编解码能力，新增 kind `item_config`；
  不过期，仅重置条目或清空缓存时删除；不涉及 Room 表结构或迁移。
- `ScrapeConfig` 保存候补来源的启用标志与顺序（包含所有已配置来源，含停用项；主来源行在合并时自动跳过）；
  未保存过配置的条目回落到默认 `MetadataEnrichmentPolicy.secondaryOrder` 规则。
- 生效的候补顺序：条目已保存配置时，聚合、候补重试与剧照回退严格按配置中启用的候补顺序尝试全部启用来源
  （跳过当前主来源、停用与不可用来源，不再按缺口能力重排，也不受默认 `MAX_SECONDARY=3` 限制）；
  未保存配置时沿用默认 `MetadataEnrichmentPolicy`（能力优先 + 最多 3 个）。停用来源不参与聚合、剧照回退与重试回落。
- 覆盖开关与现有全局 `metadata_override`（展示优先级）互不影响；新开关只决定候补来源能否覆盖主来源已有字段，
  界面与文档分别称为「优先展示刮削资料」（全局设置）与「允许候补覆盖主来源」（条目刮削配置）。

### 来源状态与诊断

- 扩展现有 `MetadataSourceDiagnostics`（有界 LRU 64，按 queryKey 保存每个来源最近状态：`UNKNOWN`、`OK`、
  `NO_RESULT`、`SEARCH_FAILED`、`DETAIL_FAILED`、`DISABLED`、`MISSING_KEY`，带简要原因与时间）：本轮只需补充
  供刮削面板读取的每来源快照接口（含失败集合与最近原因），不新建第二套状态 map；成功/失败/无结果在各搜索/
  详情/聚合/重试路径按现值记录；来源成功清除失败标记与临时失败集合。
- `scrapeState` 合并 Provider 可用性、条目配置角色/顺序、最近状态与失败标记、能力、以及 `fieldSources`
  反推该来源贡献字段；状态读取异步执行（Room/内存），结果在主线程回调。
- `MetadataProviderInfo` 保持兼容（现有字段不变），新面板使用 `ScrapeSourceInfo`/`ScrapeState`。

### 字段缺口与来源追踪

- `MediaMetadata` 新增不可变字段来源映射（`getFieldSources()`，字段 key → 来源 providerId；无来源返回空串/缺省），
  覆盖展示与聚合字段：`title/originalTitle/overview/posterUrl/backdropUrl/year/area/genres/directors/writers/
  productionCompanies/cast/comments/rating/ratingCount/ratingSource/contentRating/runtimeMinutes/episodes/imdbId`。
- 主来源详情成功时由编排器为已有非空字段写入主来源 ID；聚合补位/覆盖时更新对应字段来源；异步增强合并
  （短评、演员、剧照）更新对应字段来源；`imdbId` 解析与回写同步维护；`MetadataTranslator.rebuild`
  必须复制字段来源映射（参见代码踩坑文档 `metadata-MetadataTranslator.md` 的字段清单）。
- 详情缓存 DTO 新增字段来源序列化，旧缓存缺失时解析为空映射保持兼容；不改变现有详情缓存键版本之外的 DTO 兼容策略；
  如格式变化影响解析则递增 `DETAIL_VERSION` 并在文档同步。
- `ScrapeState.getMissingFields()` 按字段当前是否为空计算（海报、背景图、简介、年份、地区、类型、导演、编剧、
  制片公司、演员、评分、短评、时长、分级、分集）；`getFieldSources()` 用于面板显示来源名。

### 合并与覆盖规则

- 覆盖关闭（默认）：沿用现有 `MediaMetadataAggregator` 只补空缺规则，主来源已有字段不覆盖，短评累计合并，
  分集按集号合并且主源剧照不被覆盖。
- 覆盖开启：按生效候补顺序逐个来源合并，候补来源的非空字段可覆盖当前值（文本、评分、类型、导演、编剧、
  制片公司、演员、海报、背景图、年份、地区、时长、分级、原名、评分来源及人数）；短评仍按主源在前累计合并，
  分集仍按集号合并只补缺失标题/剧照/日期以保护剧照；空字段永不覆盖已有值；署名持续按现有规则追加。
- 覆盖开关仅作用于候补聚合与候补重试合并；`refresh` 重拉主来源仍以主来源详情为基线。
- 切换候选顺序/覆盖开关后不自动发请求，用户点击「重新聚合」或执行来源重试时按新配置生效；
  `setPrimarySource`/`retryProvider`/`resetEntry` 内部自动使用最新配置。

### 步骤重试与重置

- `ALL`：清除该来源的搜索/映射/未命中与对应详情缓存，按该来源当前角色重跑搜索、准入选候选、拉详情
  （主来源写回并更新锁定条目；候补来源不替换主来源锁定，将详情按覆盖规则并入当前合并结果），更新状态并回调。
- `SEARCH`：只清该来源 queryKey 的搜索与未命中缓存并重新搜索；得到候选后更新映射，候选与当前映射不同或
  尚无详情时继续拉详情并按角色合并；不删除其他来源缓存。
- `DETAIL`：保留当前映射，清除该来源对应详情缓存（含季号）并强制重新拉取详情与异步增强，再按角色合并；
  无映射时回调失败并提示先重试搜索。
- `ENHANCEMENT`：仅对声明 `ASYNC_ENHANCEMENT` 的来源可用；清除该来源详情缓存并重新请求详情，只接收异步增强
  （短评、演职员、剧照）并按集号/去重合并进当前资料，不覆盖主来源基础字段与已翻译字段；其他来源返回失败。
- 所有步骤沿用 `RequestScheduler` 限流、single-flight、看门狗与取消语义；操作进行时丢弃该条目在跑旧任务，
  成功后更新详情缓存与条目来源状态，回调主线程；失败只记录状态并回调失败来源，保留旧资料。
- `resetEntry`：清 `lock:<queryKey>`、`itemlock:<itemKey>`、`itemmap`、`itemcfg`、`preferred`、该条目全部来源的
  `map`/`search`/`miss`/`stills-miss`，并清掉由这些映射/锁定指向的详情缓存；随后以 `AUTO` 重新匹配并回调结果。
- 遗留兼容：`select` 读取/保留条目配置（不清候补配置）；`refresh` 使用当前主来源与条目配置聚合；
  旧缓存版本仍按现有规则失效。

### 改动约束

- 修改范围：`metadata` 包（公开模型、服务、编排器、聚合器、缓存、翻译器字段复制）、mobile UI
  （`VideoActivity`、`LibraryDetailActivity`、新底部面板、适配器与布局/字符串）、`.agents/docs/` 现状文档；
  不改 Provider 接口签名、Room 表结构与迁移、TV leanback 布局与逻辑。
- 新增/修改代码遵循项目根 `AGENTS.md` 与 `.agents/docs/android-tool-map.md`；
  metadata 包内不得出现 `catch (Throwable`，异常路径记录日志且不输出 Key/敏感信息。
- 所有改动通过 `:app:compileMobileDebugJavaWithJavac` 与 `:app:compileLeanbackDebugJavaWithJavac`。
