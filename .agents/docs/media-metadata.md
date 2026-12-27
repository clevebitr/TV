# 影视资料补全与详情页展示

## 综述

详情页在现有爬虫数据之外，自动从公开影视资料源补全导演、编剧、制片公司、演员、评分、热门短评、类型与简介，
结果缓存到本地 Room，并对所有外部请求统一限流、去重、重试与熔断。免 Key 源默认启用：
Bangumi、AniList（动画）、TVmaze（剧集）、Wikidata/维基（通用兜底）、豆瓣非官方接口（中文资料）；
TMDB 保留为可选高优先源，仅在用户填写 API Key 后参与。英文源结果在写入缓存前自动汉化
（简介、类型），标题与人名保留原文。移动端详情页使用补全结果升级展示，TV 端不接入详情页 UI 与相关渲染。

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
  - `public void refresh(Vod vod, Callback callback)`：优先重拉当前主源的详情并重新聚合补位，不换源（换源用「选择资料」）：
    已手动锁定时只重拉锁定条目的详情；否则先用 `findCachedDetail` 找当前已有的映射与详情，找到就直接强制拉网络并聚合；
    只有找不到当前主源时才清掉该条目的搜索、映射与未命中缓存后重新匹配（`prepareRefresh` 只清 map/search/miss，不再排除旧候选）。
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
  - `public void select(Vod vod, MediaCandidate candidate, Callback callback)`：写入手动锁定与映射后拉详情。
  - `public void cancel(Object tag)`（可选实现，供页面销毁释放回调）。
  - `public interface Callback { void onResult(@Nullable MediaMetadata metadata); default void onSupplementing(); default void onSupplementFinished(); }`、
  `onSupplementing/onSupplementFinished` 用于详情页在多源聚合补位阶段展示与收起状态提示；
    `public interface CandidatesCallback { void onResult(List<MediaCandidate> candidates); }`
- 数据层不得在 `Vod` 上写回网络结果，UI 展示时自行与 `Vod` 现有字段合并：百科字段优先用于展示，
  缺失时回退 `Vod.getName/getYear/getArea/getTypeName/getDirector/getActor/getContent/getPic`。
- UI 需保留现有选集、线路、清晰度、简介等交互；新字段为空时隐藏对应区域，不显示空标题。

### 数据源与匹配

- 多源顺序：按类型分主源串行回退，命中即停。动画 `Bangumi → AniList → TMDB → 豆瓣 → Wikidata`；
  剧集 `TMDB → TVmaze → 豆瓣 → Bangumi → Wikidata`（Bangumi 走 type=6 三次元条目，兜底韩剧、日剧与国产剧）；
  电影 `TMDB → 豆瓣 → Wikidata`。TMDB 未配置 Key 时直接跳过。
- 分季：`VodQuery` 从标题/备注解析季号（第N季 / 第八季 / Season N / S0N，取不到为 0）；评分时季号相同加分、不同重罚，
  有季号查询优先带季号的条目（如豆瓣的分季条目）。
- 季级详情：剧集命中且季号 > 0 时，TMDB 追加 `/tv/{id}/season/{n}`（zh-CN）、TVmaze 追加 `/shows/{id}/seasons`，
  用季简介、季海报、首播年（与 TMDB 季评分）覆盖整部剧字段，其余沿用剧集；季号参与详情缓存键
  （`detail:v4:provider:externalId[:sN]`）与 `MediaMetadata.getSeason()`；读写详情缓存与发详情请求统一用
  有效季号（映射自带季号 > 0 就用它，否则沿用查询季号，`select()` 写入的映射季号同理），保证读写键一致。
- 统一身份信息：`MediaIdentity`（`metadata` 包公开类）在打开详情或开始播放时由 `Vod`/播放元数据构建，
  一次性准备清洗后的片名、季号、集号、年份，并调用 `TitleDictionary` 预取英文原名（结果写入本地别名缓存）；
  年份取自 `Vod.getYear()`（取不到再回退标题），与 `VodQuery` 口径一致；集号兼容 `S01E02`、`第N集`（含中文数字）、
  `EP03` 与裸数字；`prepare()` 以 `PREFETCH` 最低优先级触发预取，调用线程不做任何缓存或网络 I/O；
  字幕搜索与弹幕搜索的预填内容（片名、季、集）均取自该对象，剧集不再把「第X季」带进搜索词。
- 多语言别名：豆瓣 `sub_title` 只要包含拉丁、韩文、假名、西里尔等可检索文字即可作为别名（纯中文译名不采用），
  因此韩剧/日剧的中文名可解析到韩文原名或英文名；TVmaze 用别名搜索时，首位候选在年份一致或别名为非拉丁文字时
  兜底提分（TVmaze 已按原名/别名命中），如「梦响年代」→ 韩文 `천천히 강렬하게` → TVmaze `Tantara`。
- 类型兜底：站点分类/备注没有剧集信号但 `Vod.getFlags()` 存在多条分集时按剧集处理，避免《梦响年代》这类条目被判成电影而跳过 TVmaze；
  TvMaze 对韩文/日文假名等非拉丁原名（无论来自别名还是关键词本身）首位候选兜底提分。
- 单季兜底：剧集未明确季号但资料源响应里只有一个正季号时（多数韩剧/迷你剧），自动按该季拉取分集资料。
  详情缓存、搜索/映射/未命中缓存键均带版本号，解析规则调整后旧缓存自动失效重拉。
- 剧照加载降级：`ImgUtil.load` 支持失败回调并在 `onResourceReady` 校验图片尺寸（<32px 视为代理占位图失败），
  Glide 使用 6 秒超时的独立 OkHttp 客户端；选集卡片另有 8 秒看门狗，请求被取消/排队/无回调时也隐藏剧照回退为固定宽度文字卡片
  （不再改宽度以免 ConstraintLayout 0dp 文本塌陷）；失败 URL 缓存 5 分钟；预取限制为前 6 张。
- 中文转英文：`TitleDictionary` 按「豆瓣 `subject_suggest.sub_title`（标题相似度 ≥ 0.9）→ Wikidata → TMDB（有 key）」
  解析英文原名，结果缓存为 `kind=alias`（30 天）；缓存查询与整条解析链都在后台线程执行，主线程调用零 I/O，
  整链限时 2.5 秒（定时任务在真实结果到达时取消，回调仍用 `AtomicBoolean` 保证只回调一次）；
  仅在 HTTP 成功且确认无译名时写 6 小时空结果负缓存，网络失败、调度器失败或未配置 TMDB Key 时不写；
  供 TVmaze 通过 `VodQuery.withAlias` 带上英文原名（失败回落原关键词），也供字幕搜索将中文片名换成英文关键词。
- TMDB：`https://api.themoviedb.org/3`，v3 `api_key` 来自设置 `tmdb_api_key`；按 `Vod.typeName`
  与标题判断 movie/tv，`/search/movie` 或 `/search/tv`（`language=zh-CN`），详情使用
  `append_to_response=credits,external_ids,release_dates,content_ratings,reviews`（电影）或
  `aggregate_credits,external_ids,content_ratings,reviews`（剧集）；`reviews.results` 前 5 条解析为短评
  （`author`/`content`/`created_at`，评分 `author_details.rating` 由 10 分制折算为 1~5 星，正文截断至 500 字）；
  详情图 `https://image.tmdb.org/t/p/w500`。必须遵守：署名、缓存不超过 6 个月、商用需另行授权。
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
  仅处理剧集，简介去除 HTML；需按 CC BY-SA 署名。
- Wikidata：`https://www.wikidata.org/w/api.php`，免 Key，CC0；`wbsearchentities` 搜索后以 `wbgetentities`
  取标签与 `P31`（按常见影视类 QID 过滤电影/剧集）、`P577` 年份；详情取 `P57/P58/P161/P136/P495/P272/P2047/P18`
  并经 `wbgetentities` 解析实体标签，`sitelinks.zhwiki` 存在时取 `zh.wikipedia.org` 摘要作简介。
  Wikimedia 域名在部分网络环境不可达，故置于各类型末尾兜底。
- 豆瓣（非官方）：`movie.douban.com/j/subject_suggest?q=` 搜索（候选的 `originalTitle` 取 `sub_title` 并参与标题评分），`m.douban.com/rexxar/api/v2/{movie|tv}/{id}`
  取详情，需移动端 UA 与 `Referer`；接口无官方保障，失败时交由后续源处理。
  详情成功后再取其 `/{movie|tv}/{id}/interests?count=5&order_by=hot` 作为热门短评，
  短评请求失败或解析为空只回落为空列表，不影响详情返回；演员列表非空时取
  `/{movie|tv}/{id}/celebrities` 读取 `latin_name`、`character` 与头像，中文名与拉丁原名以
  `CastMember.name / CastMember.originalName` 分开保存并在演员卡片分两行展示，原生英文名不重复对照；
  演职员表请求失败时保留基础详情演员列表。豆瓣海报、演员头像与剧照统一追加
  `@Referer=https://m.douban.com/`，避免 `*.doubanio.com` 因缺少站内 Referer 返回 418。剧集详情额外请求
  `/{tv}/{id}/photos?start=0&count=min(episodes_count,50)`，取 `image.normal/large/small.url` 按 `position`
  升序映射为第 1..N 集 `EpisodeInfo` 剧照，图片地址追加 `@Referer=https://m.douban.com/` 规避豆瓣图床 418；
  照片请求失败或为空只回落为空剧照列表，不阻塞基础详情与其他增强请求。
- 匹配：标题繁简与符号归一化（复用 `Trans.t2s` 或项目已有工具），去除“第X季/第X集/HD/国语”等尾缀；
  中文字幕类字样排在「中字」之前剔除，避免残留单字；hd/bd/1080p/720p/480p/2160p/4k/8k/tc/ts 等拉丁缩写
  按词边界剔除，不会把 The Witcher、Watchmen 这类单词从中间切开；
  评分加权标题相似度（同时看标题与英文原名）、年份差、类型与地区；低于阈值返回 null；命中后缓存 `provider + externalId`
  映射，后续直接拉详情。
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

- `MediaMetadataAggregator`（`metadata` 包内部类）在 `MediaMetadataService.fetchDetail` 详情成功后接入：
  写入映射后立即回调主源结果用于展示，再在后台聚合其它源补齐缺失字段；聚合结果与主源不同时
  （需要汉化时先翻译）再次回调并写入详情缓存；主源字段始终优先且不被覆盖；
  手动锁定源仍是主源，允许其它源补缺。
- 缺口判定 `needsSupplement`：关键字段缺口包括 `rating == null`、`cast` 少于 3 人、
  `directors` / `writers` / `productionCompanies` / `genres` 为空、`overview` / `posterUrl` 为空、
  `area` 或 `year` 为空、`runtimeMinutes <= 0`、剧集 `episodes` 为空；另把 `comments` 为空也视为缺口。
- 评价来源标记：`MetadataProvider.providesReviews()` 仅豆瓣、Bangumi、AniList、TMDB 返回 true，
  TVmaze、Wikidata 返回 false；只缺短评时跳过没有评价的来源，避免把聚合时间耗在无短评接口上。
- 候补源顺序：`orderedProviders` 中排除主源的可用源，再补 `allProviders` 中未出现的可用源，最多尝试 3 个（`MAX_SECONDARY=3`）；
  主源缺短评时把具备评价能力的候补源稳定前移（如主源 TMDB 时豆瓣排在 TVmaze 前），保证先轮到豆瓣等评价源。
  每个候补源先 `searchCandidates`，候选用 `pickSecondaryCandidate` 严格筛选：分数不低于 `TitleMatcher.MATCH_THRESHOLD`；
  查询与候选年份均非 0 时要求年份差不超过 1；季号均大于 0 时要求相等；
  且查询 `normalizedTitle` 与候选标题或原名归一化的相似度 `>= 0.9`，或候选分数 `>= 88`（提供方按别名搜索兜底提分的候选），
  防止《嗜血法医》把衍生剧演员合进来；选中后按候选季号（缺失时沿用查询季号）拉取详情。
- 合并规则（只补缺，主源非空不覆盖）：主源无评分而次源有则取次源的 `rating` / `ratingCount` / `ratingSource`，
  评分已有但 `ratingCount <= 0` 时补次源计数；`cast` 按姓名去重合并，总数上限 20；
  `directors` / `writers` / `productionCompanies` / `genres` 取并集去重；
  `overview` / `posterUrl` / `backdropUrl` / `year` / `area` / `contentRating` / `originalTitle` 为空才补；
  `runtimeMinutes <= 0`、`episodes` 为空时才补；短评按「主源在前 + 次源补足」合并，
  每个来源最多 5 条，按作者与正文去重，总条数上限 15 条。任意字段变化时署名追加次源署名
  （`主源署名 / 次源署名`，已包含则不重复）。每合并一步重新检查缺口，填补完即停。
- 超时兜底：聚合启动时调度 10 秒看门狗（守护线程 `ScheduledExecutorService`；豆瓣单条评价链
  搜索、详情、短评串行受 0.5 请求/秒限流至少需要数秒，6 秒会截断短评），到点或所有候补源尝试完毕
  通过 `AtomicBoolean` + `AtomicReference` 只回调一次当前最佳合并结果；候补源搜索/详情失败或异常均不影响主源结果。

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

- 详情页影视资料区顶部提供 `statusRow`：加载时显示进度圈与「正在加载影视资料…」，
  主源返回后若进入后台多源聚合补位则切换为「正在多源补齐影视资料…」直至聚合结束；
  首批剧照预取期间显示「正在加载剧照…」；未命中时显示「未找到匹配的影视资料，点击重试」，
  点击后以 `MANUAL` 优先级重新请求；自动补全关闭时不显示提示。状态按
  初始加载/刷新 → 多源补位 → 剧照预取的优先级在 `updateMetadataStatus` 中统一收敛。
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
- 详情缓存键带版本号 `DETAIL_VERSION`（当前 v9；map/search/miss 保持 v3，alias 保持 v2），解析或字段变化时统一递增让旧缓存失效重拉。
- 缓存策略：内存 L1（按 key 的短时 Map）+ Room L2；详情 TTL 默认 14 天（可在设置中调整，最大 180 天），
  搜索结果 TTL 24 小时，搜索与详情的空结果缓存 1 小时（`miss:` 键）；译名别名缓存 30 天，
  仅在各源 HTTP 成功且确认无译名时写 6 小时空结果；支持过期后先返回旧值再后台刷新（stale-while-revalidate）。
- 归一化后片名为空的别名键不写缓存（`aliasKey` 返回 null），不同纯符号片名不会共用同一个 `alias:` 键。
- 手动锁定：`kind=lock`、键 `lock:<queryKey>`，不过期；自动匹配、刷新均优先使用锁定条目且不回退其它源，
  直到用户重新选择或清空缓存。
- 请求调度：每个 Provider 独立令牌桶与单并发（TMDB 4 req/s、TVmaze 2 req/s、Douban/AniList 0.5 req/s），
  全局队列优先级为当前观看 > 手动刷新 > 预取（`MediaIdentity.prepare()` 预取英文原名走最低的 `PREFETCH`）；
  请求连接/读取超时 8 秒；429 遵循 `Retry-After`，
  5xx/超时指数退避加抖动，最多重试 2 次；连续失败触发 30 秒熔断，403/418/451 反爬拦截直接计入熔断；
  相同 key single-flight。Glide 图片加载独立限制为全局 8 并发、单 Host 4 并发，避免头像与剧照突发请求。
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

- 空占位与站点演员清洗（占位仅在 `MediaMetadataSetting.isEnrichEnabled()` 开启时启用，关闭补全保持旧的隐藏行为）：
  统一占位样式为 `DetailPlaceholder`（`white_50`、13sp、行距 2dp），所有分区保留区域并在无数据时显示灰字占位：
  评分缺失时评分卡不隐藏，`ratingValue` 显示「—」、`ratingSource` 显示「暂无评分」；
  类型缺失时显示 `genresEmpty`「暂无类型」；导演/编剧/制片公司为空时用 `detail_*` 格式串显示灰色「暂无」；
  演员区优先展示资料源演员（沿用 `useCast` 条件），卡片第一行中文名，第二行在存在外文原名时显示原名（原生英文名不重复显示），再下一行角色；其次回退站点 `Vod.getActor()`：
  回退值按 `/` 切分并丢弃匹配 `^\d{4}$` 的纯年份 token（如 TVmaze 站点的「2026」），清洗后为空视为无演员；
  两者都没有且补全开启时显示演员区标题与 `castEmpty` 空占位「暂无演员信息」（演员列表 RecyclerView 隐藏）；
  短评为空时保留短评区并显示 `commentsEmpty`「暂无短评」；简介两路来源都为空时显示「暂无简介」且简介区保持可见。
  三份 `view_detail_metadata.xml`（`layout/`、`layout-w600dp/`、`layout-w600dp-land/`）均包含
  `genresEmpty`、`castEmpty`、`commentsEmpty` 与统一占位样式。
- 目标：移动端视频详情页（竖屏单栏与 `layout-w600dp-land` 双栏 infoPanel）升级，风格克制高级：
  沿用白字深底、Material 3 控件、现有圆角/描边资源与 16dp 边距；不做夸张动效、不使用外部新库。
- 展示内容：标题与年份/地区/类型元信息（标题始终优先显示爬虫源名称，不因资料补全而被覆盖；
  原名对照缺失时回落资料标题，继续在宽屏双栏标题右侧、手机竖屏标题下方独立一行以灰字展示，
  与爬虫名重复时隐藏）、评分（分数 + 来源）、导演、编剧、制片公司、演员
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
- 点刷新会优先重拉当前主源的详情并重新聚合补位（不换源），只有找不到当前主源时才重新匹配；换源通过「选择资料」；
  匹配不到时自动弹候选面板，手动选定后再刷新不会被自动匹配覆盖。
- 主源缺评分/演员等字段时，聚合服务按顺序向其它源补齐并再次回调刷新展示后写入详情缓存；
  主源缺短评时优先尝试具备评价能力的候补源（豆瓣/Bangumi/AniList/TMDB），每源最多 5 条合并展示且主源在前；
  超时或候补源失败不影响主源展示；《梦响年代》这类 TVmaze 缺分缺演员的条目可由豆瓣补齐评分与演员，
  站点 actor 为「2026」时不显示为演员并在补全开启时展示空占位。
- 剧集标题带季号（如「嗜血法医 第八季」）时，TMDB/TVmaze 命中后详情换成该季的简介、海报与首播年；
  美剧中文名能经 Wikidata 转英文原名在 TVmaze 命中（网络不可达时回落原关键词）；
  候选面板各源结果先回先显，不用等最慢的源。
- Bangumi/AniList 对动画条目有效，TVmaze 对剧集有效，豆瓣与 Wikidata 作为中文条目兜底；相同条目二次打开命中缓存不再发网络请求；设置中可清缓存、关自动补全、
  调缓存天数；移动端竖屏、大屏双栏和 leanback 编译均通过。
