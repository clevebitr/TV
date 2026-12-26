# 手机与平板自适应布局

## 综述

手机版按当前窗口宽度分档与横竖屏状态适配手机、平板、分屏和自由窗口：Compact 使用单栏与底部导航，
Medium/Expanded 使用 `NavigationRailView` 与可用双栏；播放页窗口宽度达到 600dp 且横屏时使用双栏
播放与选集布局。布局判断依据当前窗口尺寸，不依据设备屏幕的 `sw600dp` 属性。

## 目录

- 生效条件
- 播放页版式
- 尺寸计算
- 内容宽度
- 全屏与画中画
- 导航栏
- 横竖屏切换

## 细节

### 生效条件

播放页双栏布局使用 `layout-w600dp-land/activity_video.xml`，在当前窗口宽度不小于 600dp 且横屏时生效；
窗口宽度不足 600dp（分屏、小窗、自由窗口）或竖屏时回落到默认 `layout/activity_video.xml`。
布局根节点的 `android:tag` 为 `land`，单栏布局为 `port`，`VideoActivity.isLand()` 与 `isPort()` 依赖该标记。

### 播放页版式

- 左侧：播放器宽度占 70%，高度按视频比例换算，最高占可用高度 85%，信息区至少保留 15%。
- 右侧：`SwipeRefreshLayout` 包裹线路、清晰度、选集与自动换源，顺序与竖屏一致；面板左侧有 1dp
  分隔线（`bg_panel_right`），各区块以 `flagSection`、`qualitySection`、`episodeSection`、
  `quickSection` 包住，区块之间带 1dp 分隔线，区块为空时连同分隔线一起隐藏。
- 平板横屏线路用 `FlexboxLayoutManager` 自动换行排列（手机保持单行横向滚动），选集用
  `GridLayoutManager` 网格（手机保持横向滚动），换源区新增「换源」标题，标题与网格随内容显隐。
  选集列数按右侧面板宽度动态折算（目标单元格约 96dp，范围 3~6 列），选集按钮使用
  `shape_episode_item` 减少水平内边距并开启 11~14sp 自动字号，避免「第 xxx 集」过长被截断。
- 横屏选集使用 `MaxHeightRecyclerView` 限制最多 4 行高度（约 188dp），超出后在网格内部滚动，
  避免剧集过多把换源区推得过远。
- 横屏分栏比例可拖动：面板左缘 `panelHandle` 手柄支持左右拖动，比例限制在 45%~82%，
  保存在偏好 `video_panel_ratio`（默认 0.7）；全屏或画中画时手柄随右侧面板一起隐藏。
- 平板/宽屏下简介 `content` 默认折叠行数为 6（手机仍为 3），点击展开时按各自默认行数切换。
- 展开选集面板（`EpisodeGridDialog`）按最长集名决定基础列数，`EpisodeFragment` 按弹窗内
  RecyclerView 实测宽度换算列数，不再使用整窗宽度，避免底部面板较窄时按钮被压窄；
  选集按钮使用 11~14sp 自动字号，过长标题不会滚动截断。
- 详情页沉浸状态栏：`statusBar` 占位视图改为透明，视频区从屏幕顶端开始（状态栏图标叠在视频上），
  横屏右侧面板铺满窗口高度，其内容与左侧信息区通过 `applyPanelInsets` 预留状态栏/导航栏内边距。
- 信息区保留全部字段（标题、简介、站源、年份、导演、演员），可纵向滚动，点击与长按行为不变。
- 新版影视资料区（`view_detail_metadata`）按窗口形态切换布局：
  - 手机：`layout/view_detail_metadata.xml`，评分卡与类型标签纵向排列，资料字段单列，演员横向滑动。
  - 平板竖屏与大屏单栏：`layout-w600dp/view_detail_metadata.xml`，评分卡与类型标签同一行，
    资料字段两列，演员为 5 列网格（最多 2 行共 10 人）；`VideoActivity.applyInfoWidthCap`
    把单栏内容限制在 840dp 内并居中（容器 id `infoContent`）。
  - 平板横屏双栏：`layout-w600dp-land/view_detail_metadata.xml`，更紧凑的间距与 13sp 字段字号，
    演员为 4 列网格（最多 2 行共 8 人）。
- 评分卡与类型标签共处 `headRow`，两者均不可见时整行隐藏；演员列表的网格上限与网格间距
  依据 `GridLayoutManager` 的 `spanCount` 在代码中计算，不再依赖手机布局的固定横向间距。
- 资料状态提示位于 `view_detail_metadata` 顶部 `statusRow`：加载中显示进度圈与
  `metadata_status_loading`，无结果时显示 `metadata_status_not_found_retry` 并支持点击重新拉取；
  导演/编剧/公司/演员全为空时隐藏整块 `fieldsRow`。
- 海报网格列数统一由 `AdaptiveWindow.itemColumns` 计算：目标宽度按窗口宽度分档，
  小于 600dp 用 120dp、600~839dp 用 160dp、840dp 及以上用 200dp，再叠加「卡片大小」档位；
  首页/分类（`TypeFragment`）、收藏（`KeepActivity`）、历史（`HistoryActivity`）共用该规则。
  平板端 item 文字通过 `layout-w600dp/` 下的 `adapter_vod*.xml` 放大。
- 收藏页的搜索结果为横向卡片，`CollectFragment` 以 320dp 为目标列宽折算列数，
  `layout-w600dp/adapter_search.xml` 增大卡片高度与文字。
- 播放器保持 `app:surface_type="surface_view"`：本版用官方 AndroidX Media3，`none` 不会创建任何输出画面，只在有声音时黑屏。

### 尺寸计算

`VideoActivity.resizeTablet` 在根布局尺寸变化时按 70/30 分配宽度，并复用 `mFrameParams`。
`updateTabletHeight` 用播放器宽高比换算高度，再以可用高度的 85% 封顶，剩余高度给信息区；
视频尺寸变化时由 `changeHeight` 重新计算。视频尺寸未知时按 16:9 作为默认比例。
竖屏播放器的默认高度按当前窗口宽度取 16:9，并限制在 150dp 与半屏之间，窗口变化时重新计算。
状态栏高度取自 `statusBar` 视图，全屏隐藏系统栏时比例仍然正确。

### 内容宽度

大屏上按内容形态分两类：

- 网格类（首页、收藏、历史、类型页、搜索结果）：保持通栏。列数与卡片尺寸按当前窗口宽度与
  `PlayerSetting.getSize()` 计算，在布局变化后恢复首可见项与偏移。
- 表单类（设置页及设置子页、搜索页、模块页、字幕服务页）：内容列最大宽度约 840dp 并居中；
  使用声明式 `ConstraintLayout` 约束或 `ResUtil.capContentWidth`，窗口变窄时自动恢复全宽。

`ResUtil.capContentWidth` 以当前窗口宽度判断，不再读取 `ResUtil.isPad()` 或整屏尺寸。

### 全屏与画中画

进入全屏或画中画时播放器铺满，`updateTabletChrome` 把右侧面板与信息区设为不可见；
退出后恢复可见，并重新执行尺寸计算。PiP 进入时隐藏控制条与侧栏，保持播放状态。

### 导航栏

`activity_home.xml` 同时包含底部导航与左侧导航栏，运行时只显示其一：
`HomeActivity` 通过 `BaseActivity.isWindowAtLeastMedium()`（`WindowWidthSizeClass`）判断，
Compact 显示底部导航，Medium/Expanded 显示 `NavigationRailView`。两套导航共用 `menu_nav`。

目的地只有一份状态（`HomeActivity#current`）：`change()` 先切 fragment，再由 `renderNav()` 把菜单项可见性与
选中项一次写给两个导航栏，两者之间不再互相复制选中态。重建或主题切换后以 fragment manager 的主 fragment 为准
重算当前目的地，避免出现「内容在设置页、导航高亮在影视」这类错位。`renderNav()` 通过 `applying` 标志位
屏蔽自身的监听回调，取代原先「摘掉监听再装回」的写法。

目的地与回退关系由 `MENU_IDS`、`PARENTS` 两张表描述：设置子页（2~5）高亮「设置」，返回键按 `PARENTS` 上溯，
`onBackInvoked` 不再依赖魔法数字与 `isVisible(n)` 判断。

搜索页不带全局导航：搜索是独立的模态页，`activity_search.xml` 只保留一个 `FragmentContainerView`，
侧边栏随窗口一起滑入的问题因此消失，离开搜索页仍可走返回键或系统返回。搜索内容列最大宽度约 840dp。

### 横竖屏切换

`HomeActivity` 与 `VideoActivity` 都在 manifest 中接管了 `orientation` 配置变更，不会自动重建；
`BaseActivity` 在 `onConfigurationChanged`、`onMultiWindowModeChanged` 中按系统下发的配置重新计算窗口宽度分档并触发
`onAdaptiveLayoutChanged`。`VideoActivity` 以 `config.screenWidthDp >= 600` 与横屏状态判断双栏，与
`layout-w600dp-land` 资源限定符保持一致，仅在双栏/单栏形态需要切换且已处于 `RESUMED` 时主动 `recreate`
（否则记下待重建标志，在 `onResume` 后执行），全屏或画中画期间不重建；
`PlaybackServiceConnection` 在复用缓存连接前校验服务仍在运行，失效时解绑重连，避免拖动小窗/分屏尺寸重建时
持有已停止的播放服务。`HomeActivity` 不重建，只切换导航栏形态。
