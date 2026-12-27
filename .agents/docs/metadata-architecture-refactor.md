# 影视资料模块架构收敛

## 综述

影视资料模块在多次功能迭代后出现候选评估多套规则、缓存与绑定键分散、来源失败状态重复保存、
编排器职责过多与参数膨胀、重复常量小工具等历史包袱。本次在不改变用户可见行为、缓存键格式与公开接口的前提下，
收敛这些东西：统一候选评估、统一定位与绑定存储助手、统一来源诊断状态、拆出双语搜索引擎、
合并重复常量与工具、清理死代码，为后续刮削面板提供薄而稳定的数据层。

## 目录

- 改造原则与边界
- 统一候选评估
- 统一缓存键与绑定助手
- 统一来源诊断
- 编排器拆分与参数收敛
- 重复常量与工具合并
- 死代码清理与文档
- 验收约束

## 细节

### 改造原则与边界

- 不改变用户可见行为与既有 bug 修复成果（媒体类型判定、豆瓣详情双类型回退、HTTP 失败日志、
  影视库不重请求/封面不闪烁/预取不重复、当前缓存版本 `map:v4`/`miss:v6`/`itemmap:v2` 等）。
- 不改变缓存键格式与版本号（避免再次引发全量重刮）、不改公开类公开方法签名、不改 Room 表与迁移、
  不改 UI 布局与弹窗、不改 Provider 接口签名。
- 保持 metadata 包内无 `catch (Throwable`，异常按项目规范记录日志且不输出 Key/敏感信息。
- 不新增第三方依赖；新拆出的类使用包内可见性，中文书面注释说明职责与约束。

### 统一候选评估

- 新增包内 `MetadataCandidateEvaluator`，集中所有候选准入规则与常量，命名不再重名冲突：
  - 主链/面板准入：综合分 ≥ `TitleMatcher.MATCH_THRESHOLD`（52）且（`titleSimilarity` ≥ 0.55 或 `indexHit`），
    IMDb 双方非空且不一致直接拒绝，IMDb 一致直接通过。
  - 候补/剧照严格准入：IMDb 一致直接通过；否则分数 ≥ 52，年份差 ≤ 1，季号一致，
    标题相似度 ≥ 0.9 或候选分数 ≥ 88（别名/索引兜底提分），使用 `TitleMatcher.titleSimilarity`。
  - 别名轮兼容：双方年份 > 0 时差 ≤ 1；媒体类型双方非空时一致。
  - 手动选择显式化：`MetadataCandidate` 与 `CandidateDto` 新增 `manual` 布尔字段；`select()` 写入 `manual=true`，
    不再用 `score=100 && titleSimilarity=1 && indexHit=true` 魔法组合表示可信；旧缓存解析时兼容识别旧三值组合
    视为 `manual=true`。手动候选绕过标题/年份/类型校验但仍要求有 `externalId`。
- 删除重复实现：编排器 `isCandidateAdmissible`/`isAliasRoundCompatible`/`hasCandidateAtThreshold`、
  策略 `isStrictCandidateValid`、编排器与策略各自的选优循环收敛到 `MetadataCandidateEvaluator`
  （`pickChain`/`pickStrict`/`hasAdmissible`/`isAliasCompatible`/`isManual` 等），调用处只引用评估器；
  保留 `MetadataEnrichmentPolicy.pickStrictCandidate` 作为薄委托保持既有调用兼容。
- 行为必须与改造前逐条一致（含 IMDb 一致跳过、别名轮年份/类型限制、旧缓存可读）。

### 统一缓存键与绑定助手

- 所有缓存键构造与版本常量继续收敛在 `MetadataCache`：补充调度键/清理前缀助手，
  如 `searchPrefix(queryKey)`、`searchEntitiesPrefix(queryKey)`（统一带尾部冒号，避免编排器与 Provider
  各写一遍前缀字符串），Provider 的搜索/实体调度键由统一助手生成并替换散落字面量。
- `MetadataCache` 新增绑定读写助手，消除重复写入块：
  - `putManualBinding(VodQuery query, MetadataCandidate candidate, long ttl)`：写 `lock`、`itemlock`（有 itemKey）、
    `itemmap`（有 itemKey），删除 `preferred`；`select()` 与后续刮削面板共用。
  - `putResolvedMapping(String provider, VodQuery query, MetadataCandidate mapping, long ttl)`：写 `map` 与
    `itemmap`（有 itemKey），`fetchDetail` 成功路径与后续重试共用。
  - 读取顺序助手保持现有优先级：`itemlock` → `lock:<queryKey>` → `itemmap` 详情 → 逐 Provider `map` 详情；
    条目映射 guard 由评估器与 `MetadataCache` 读取助手组合，避免在多个调用点各写一遍准入/类型判断。
- 不改键名、版本或 TTL；不引入新的缓存类别；清理方法（`clearQuery`/`clearProviderQuery`）继续统一走前缀删除。

### 统一来源诊断

- 新增包内 `MetadataSourceDiagnostics`（有界 LinkedHashMap，按 queryKey 保存每个来源的最近状态）：
  状态枚举至少包含 `UNKNOWN`、`OK`、`NO_RESULT`、`SEARCH_FAILED`、`DETAIL_FAILED`、`DISABLED`、`MISSING_KEY`，
  记录简明原因文本与时间；提供记录成功/失败/无结果、读取某条目失败集合、清空单条目、清空全部的有界接口。
- 用它替换编排器里的 `failedByQuery` 映射及重复的清理/查询方法；来源成功清除对应失败状态；
  任务内/持久失败来源与 `MetadataProviderInfo.isLastFailed` 使用同一份状态，不再维护两套独立 map。
  `LoadOperation.failedProviders` 如保留仅作为当前任务临时聚合，不得形成第二份持久状态源；能安全去掉则去掉，
  但必须保持 `onFailed`/失败来源面板的既有语义与时机完全一致。
- 为后续刮削面板预留读取接口（按 queryKey 返回每来源状态/原因/失败集合），本次不新增公开类或 UI 调用。

### 编排器拆分与参数收敛

- 抽离双语搜索链路：新建包内 `MetadataSearchEngine`，承接 `searchBilingual` 及单轮/主语言/别名/合并/缓存校验
  等辅助方法（约 300 余行）；调用入口使用包内 `SearchRequest` 上下文对象（含 operation、aliasResolver、
  provider、query、priority、mode、readCache、writeCache、callback）替代长参数列表，取消检查通过
  `operation == null || !isAborted(operation)` 等回调用法保持语义。
- `fetchDetail` 的超长参数改为包内 `DetailRequest` 上下文对象（operation、provider、mapping、providers、index、
  priority、forceNetwork、hadCached、locked、freshProvider、round），方法内逻辑与回调顺序不变。
- 保持 `MediaMetadataEnrichmentOrchestrator` 只负责任务生命周期、模式/顺序、聚合/翻译/增强/剧照回退与回调；
  `retryFrom`/`refresh`/`select` 能复用同一助手的地方合并（例如锁定/映射写入、详情强制刷新入口），
  不改变既有语义；本次不新增任何刮削面板操作。
- 拆分后 `MetadataEnrichmentOrchestrator` 行数应明显下降（目标减少约 350~450 行），
  新类保持职责单一、无循环依赖；`MetadataLoadState`/`MetadataSearchTypes` 按需承载新上下文对象。

### 重复常量与工具合并

- 新增包内 `MetadataHttp`（或等价名称）集中网络常量：共享 `USER_AGENT`
  （`clevebitr/TV/<BuildConfig.VERSION_NAME> (Android) (https://github.com/clevebitr/TV)`）、
  `MOBILE_UA`、`DESKTOP_UA`；替换 Bangumi/Wikidata/WikidataTitle/ImdbDictionary/DoubanProvider/TitleDictionary
  中的重复常量（DoubanProvider.MOBILE_UA 如被外部引用可保留常量并指向共享值）。
- `TitleDictionary`、`WikidataTitle`、`WikidataProvider`、`ImdbDictionary` 各自复制的 `containsCjk` 合并到
  `TitleMatcher.containsCjk`；`TitleDictionary.containsCjk` 保留为委托或同步更新调用方（MediaIdentity）。
- Provider 搜索调度键与 Wikidata 实体查询键统一使用缓存/调度键助手；不再各写 `"search:" + query.key + ":" + ...`。

### 死代码清理与文档

- 清理重构后确认无调用的私有方法、字段、常量和 import；删除重复的 `return;` 等无效语句；
  不删除仍被 UI/未来面板兼容需要的公开方法与公开类。
- 同步更新 `.agents/docs/media-metadata.md` 现状说明（评估器、诊断、搜索引擎、缓存助手与常量类职责），
  保持不超过 200 行、不写流水账；不改 `.agents/docs/metadata-scrape-panel.md` 与本设计文档。

### 验收约束

- 行为回归重点：自动补全/刷新/指定源重试/候选面板/手动选择/聚合覆盖关闭与开启未启用时的旧行为、
  双语回退与缓存校验、影视库与播放页共享缓存、取消与看门狗。
- 编译通过：清除 javac 中间产物后执行
  `sh gradlew --no-build-cache :app:compileMobileDebugJavaWithJavac :app:compileLeanbackDebugJavaWithJavac`。
- `rg "catch \(Throwable" app/src/main/java/com/fongmi/android/tv/metadata` 无结果；`git diff --check` 通过。
