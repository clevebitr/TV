# 平板播放页与平板导航栏

## 综述

手机版在 `sw600dp` 横屏平板上改用双栏播放页：左侧 70% 宽度放播放器与简介，右侧 30% 放线路、
清晰度与选集；播放器高度按视频比例计算，信息区至少保留 15%。首页在同一条件下显示左侧导航栏，
搜索页不带全局导航。手机与平板竖屏仍用原布局。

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

播放页使用资源限定符 `layout-sw600dp-land/activity_video.xml`，只在最小宽度不小于 600dp 且横屏时生效。
平板竖屏回落到默认布局，与手机一致；手机横屏仍走全屏播放的旧逻辑。
布局根节点的 `android:tag` 仍为 `land`，`VideoActivity.isLand()` 与 `isPort()` 依赖该标记。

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
竖屏播放器的默认高度同样取 16:9，并限制在 150dp 与半屏之间。状态栏高度取自 `statusBar` 视图，全屏隐藏系统栏时比例仍然正确。

### 内容宽度

大屏上按内容形态分两类，规则收在 `ResUtil#capContentWidth`：

- 网格类（首页、收藏、历史、类型页、搜索结果）：通栏。列数与卡片尺寸由 `Product.getColumn/getSpec`
  按屏幕宽度计算，限宽会破坏「大屏多放几列」并让卡片尺寸与容器不符。
- 表单类（搜索页、设置页及四个设置子页）：限宽到 840dp 并居中，手机与非平板窗口维持通栏。

### 全屏与画中画

进入全屏或画中画时播放器铺满，`updateTabletChrome` 把右侧面板与信息区设为不可见；
退出后恢复可见，并重新执行尺寸计算。

### 导航栏

`activity_home.xml` 同时包含底部导航与左侧导航栏，运行时只显示其一：`ResUtil.isPad` 且横屏时显示
`NavigationRailView`，其余情况显示底部导航。两套导航共用 `menu_nav`。

目的地只有一份状态（`HomeActivity#current`）：`change()` 先切 fragment，再由 `renderNav()` 把菜单项可见性与
选中项一次写给两个导航栏，两者之间不再互相复制选中态。重建或主题切换后以 fragment manager 的主 fragment 为准
重算当前目的地，避免出现「内容在设置页、导航高亮在影视」这类错位。`renderNav()` 通过 `applying` 标志位
屏蔽自身的监听回调，取代原先「摘掉监听再装回」的写法。

目的地与回退关系由 `MENU_IDS`、`PARENTS` 两张表描述：设置子页（2~5）高亮「设置」，返回键按 `PARENTS` 上溯，
`onBackInvoked` 不再依赖魔法数字与 `isVisible(n)` 判断。

搜索页不带全局导航：搜索是独立的模态页，`activity_search.xml` 只保留一个 `FragmentContainerView`，
侧边栏随窗口一起滑入的问题因此消失，离开搜索页仍可走返回键或系统返回。平板横屏下
`SearchActivity` 调用 `ResUtil.capContentWidth` 把内容限宽到 840dp 并居中，避免输入框与结果铺满整屏。

### 横竖屏切换

`HomeActivity` 与 `VideoActivity` 都在 manifest 中接管了 `orientation` 配置变更，不会自动重建，
而布局限定符只在重建时重新解析。因此 `VideoActivity` 在平板横竖屏切换时主动 `recreate`；
全屏或画中画期间不重建，避免播放界面被收起。`HomeActivity` 不重建，只切换导航栏形态。
