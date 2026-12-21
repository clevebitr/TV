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
- 右侧：`SwipeRefreshLayout` 包裹线路、清晰度、选集与自动换源，顺序与竖屏一致。
- 选集沿用横向滚动的 `EpisodeAdapter`，自动换源网格为两列，均为竖屏排法。
- 信息区保留全部字段（标题、简介、站源、年份、导演、演员），可纵向滚动，点击与长按行为不变。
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
`BaseActivity` 在 `onConfigurationChanged`、`onMultiWindowModeChanged` 中重新计算窗口宽度分档并触发
`onAdaptiveLayoutChanged`。`VideoActivity` 在双栏/单栏形态需要切换时主动 `recreate`，
全屏或画中画期间不重建；`HomeActivity` 不重建，只切换导航栏形态。
