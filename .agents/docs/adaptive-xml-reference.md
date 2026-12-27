# Android 自适应布局 XML/Views 实现参考

## 综述

本项目 mobile flavor 采用 Java、XML 与 ViewBinding，依赖中已有 `com.google.android.material:material:1.14.0`；
leanback 电视布局独立维护。XML/Views 没有官方开箱即用的完整 Material 3 Adaptive Scaffold，
该组件属于 Compose Material3 Adaptive。官方在 Views 体系下的方案是 Material Components Views
配合 AndroidX WindowSizeClass/WindowMetrics、SlidingPaneLayout、ConstraintLayout 与 RecyclerView。

Material Components for Android 的 Views 实现已进入维护模式，当前版本仍然稳定可用；
后续实现应复用官方控件与布局容器，不应继续手写大而全的自定义自适应框架，也不应引入第三方自适应或缩放库。
本文是后续 AI 与开发者实现 Android 自适应布局的参考，约束以当前 `syncplay-5.9.8` 分支代码为准。

## 目录

- 推荐依赖与职责
- 窗口分档与资源限定符
- 小窗、分屏与画中画
- 推荐布局模式
- 官方实例与文档索引
- 项目落地约束与实现检查清单
- 已知教训

## 细节

### 推荐依赖与职责

| 依赖或 API | 当前状态 | 职责 |
| --- | --- | --- |
| `com.google.android.material:material:1.14.0` | 已引入（`gradle/libs.versions.toml`、`app/build.gradle`） | `NavigationBarView`、`BottomNavigationView`、`NavigationRailView`、`NavigationView`、Material 主题与控件 |
| `androidx.window:window` / `window-core` | 已引入（`mobileImplementation`，1.5.0） | 运行时读取当前窗口尺寸：`WindowMetricsCalculator` 与 `WindowSizeClass` |
| `androidx.slidingpanelayout:slidingpanelayout` | 已引入（`mobileImplementation`，1.2.0） | List-Detail 双栏与滑出面板，处理拖拽、测量与面板开合状态 |
| `androidx.constraintlayout:constraintlayout` | 已引入（`mobileImplementation`，2.2.1） | 双栏百分比、可见性切换与 `ConstraintSet` 约束调整 |
| `androidx.recyclerview:recyclerview:1.4.0` | 已引入 | Feed、网格与列表；`GridLayoutManager` 跨度按窗口宽度计算 |
| `WindowInsetsCompat`（`androidx.core:core`） | 已可用 | 系统栏、刘海与手势区的边到边适配；`VideoActivity` 已有实例 |
| `NavigationUI` | 当前依赖未声明 AndroidX Navigation | 仅在未来引入 `androidx.navigation:navigation-ui` 时用于同步菜单选中态；当前优先沿用统一菜单资源与单一状态源 |

不引入 Compose、Compose Material3 Adaptive、Stance 或任何第三方自适应/缩放框架。
仓库中的 `androidautosize` 仅用于 `leanbackImplementation`，不要扩展到 mobile flavor。

### 窗口分档与资源限定符

以 `WindowSizeClass` 的宽度分档为准，结合 `w<N>dp` 资源限定符：

| 分档 | 窗口宽度 | 典型资源 | 典型形态 |
| --- | --- | --- | --- |
| Compact | `< 600dp` | 默认 `layout/`、`values/` | 单栏、底部导航、详情独立页面 |
| Medium | `600–839dp` | `layout-w600dp/`、`values-w600dp/` | 列表与详情并排或可滑动；`NavigationRailView` |
| Expanded | `>= 840dp` | `layout-w840dp/`、`values-w840dp/` | List-Detail 常驻双栏、Supporting pane、抽屉导航；表单类内容限宽约 840dp 并居中 |

- 资源限定符使用 `w<N>dp`、`h<N>dp` 描述当前可用窗口宽度与高度；`sw<N>dp` 描述设备最小宽度。多窗口、自由窗口与分屏下系统按当前窗口尺寸下发 Configuration，
  `sw600dp` 只说明设备本身，不代表当前窗口足够宽，不能作为小窗或分屏的唯一判断。
- 默认 `layout/` 必须能作为 Compact 小窗的完整兜底；不得出现只有 `layout-sw600dp-land/` 才完整的页面。
- 运行时使用 `WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity)` 结合
  `androidx.window.core.layout.WindowSizeClass` 获取当前窗口宽度，不使用 `DisplayMetrics` 或整屏尺寸。
- 项目多个 Activity 声明了 `configChanges`，资源限定符不会自动重新解析；尺寸变化后需通过
  `onConfigurationChanged`、`onMultiWindowModeChanged` 或主动重建更新布局，避免沿用旧布局。

### 小窗、分屏与画中画

- 应用已声明 `android:resizeableActivity="true"`（`app/src/main/AndroidManifest.xml`），应保持；自适应页面不要新增方向锁定，
  既有播放页横屏策略保持不变。
- 在 `onMultiWindowModeChanged` 与 `onConfigurationChanged` 中重新计算当前窗口的 `WindowSizeClass`；
  不在 `onCreate` 中缓存一次性屏幕尺寸。
- `VideoActivity`、`LiveActivity` 已声明 `android:supportsPictureInPicture="true"`，PiP 回调由
  `onPictureInPictureModeChanged` 处理（现有 `VideoActivity`、`LiveActivity` 与 `PiP.java` 实现）。
- 进入 PiP 时隐藏控制区、侧栏与信息面板，只保留播放画面；PiP 与普通自由窗口必须区分：
  自由窗口仍按当前窗口宽度呈现完整页面，PiP 则进入精简播放态，不渲染双栏或列表。

### 推荐布局模式

- **List-Detail**：使用 `SlidingPaneLayout` + 两个子容器（列表 + `FragmentContainerView`），列表宽度与详情容器由布局声明；
  面板可滑动时通过 `SlidingPaneLayout.PanelSlideListener` 与 `OnBackPressedCallback` 处理返回键关闭详情，
  参考 `list-detail-sliding-pane` 的 `SlidingPaneBackManager.kt`；不要手写拖拽、测量或拦截触摸事件。
- **Feed 与网格**：使用 `RecyclerView` + `GridLayoutManager`，跨度由 `WindowSizeClass` 或可用宽度计算，
  可通过 `values/`、`values-w600dp/`、`values-w840dp/` 中的 integers 资源声明；
  参考 `feed-view` 的 `column_count` 与 `fragment_sweets_feed.xml`。
- **Navigation**：Compact 使用 `BottomNavigationView`/`NavigationBarView`，Medium 与 Expanded 使用 `NavigationRailView`，
  更宽或需要分组入口时使用 `NavigationView` + `DrawerLayout`；多个导航组件共用同一菜单资源，
  并只维护一份选中态。当前 `activity_home.xml` 已同时声明 `rail` 与 `navigation` 并共用 `menu_nav.xml`，
  `HomeActivity` 统一渲染选中项；未来引入 AndroidX Navigation 时可用 `NavigationUI` 同步。
- **Supporting pane 与详情**：使用 `ConstraintLayout` 约束实现并排双栏或上下分区（如 `layout_constraintWidth_percent`、
  `layout_constraintHeight_percent`），窄窗口改为上下排列或通过可见性只显示其一；需要独立生命周期时使用 Fragment 容器，
  参考 `supporting-pane-views`、`supporting-pane-fragments`。
- **内容宽度**：设置页、搜索页、表单与长文本列表限宽约 840dp 并居中，正文行宽需受控；
  首页网格、收藏、历史等网格页保持通栏多列，不因限宽破坏列数与卡片尺寸。
- **播放页**：保持统一播放布局，按运行时约束或最小化资源限定符适配信息区，不要复制出多份平板横屏布局导致漏改
  `surface_view`；具体约束沿用 `VideoActivity` 现有平板逻辑。
- **Edge-to-edge**：统一用 `WindowInsetsCompat` 处理系统栏、刘海与手势区，避免硬编码状态栏像素高度；
  参考 `VideoActivity` 的 `ViewCompat.setOnApplyWindowInsetsListener`。

### 官方实例与文档索引

优先级从高到低，外部仓库仅作为布局结构与行为参考，落地代码须改写为项目现有的 Java/XML/ViewBinding 风格：

| 来源 | 关键路径与用途 |
| --- | --- |
| [android/adaptive-apps-samples](https://github.com/android/adaptive-apps-samples) | 首选 Views 布局示例集合；`CanonicalLayouts/` 下包含视图版与 Compose 版，优先取 `-view`、`-views`、`-fragments` 目录 |
| `CanonicalLayouts/list-detail-sliding-pane` | `app/src/main/res/layout/fragment_list.xml`（`SlidingPaneLayout` + `RecyclerView` + `FragmentContainerView`）、`SlidingPaneBackManager.kt`（返回键与面板状态）、`MainActivity.kt` |
| `CanonicalLayouts/feed-view` | `res/values{,-w600dp,-w840dp}/integers.xml`（`column_count` 为 1/2/5）、`res/layout-w600dp/`、`res/layout-w840dp/`、`ui/SweetsFeedFragment.kt`（`GridLayoutManager`） |
| `CanonicalLayouts/supporting-pane-views` | `res/layout/activity_main.xml` 与 `res/layout-w840dp/activity_main.xml`（`ConstraintLayout` 百分比及上下布局切换） |
| `CanonicalLayouts/supporting-pane-fragments` | `res/layout/activity_main.xml` 与 `res/layout-w840dp/activity_main.xml`（`FragmentContainerView` 双栏/上下切换） |
| `CanonicalLayouts/list-detail-activity-embedding` | `res/xml/split_configuration.xml`、`WindowInitializer.kt`、`res/layout/activity_main.xml` 与 `res/layout/activity_detail.xml`（Activity Embedding 双栏，适合仅作系统级分屏参考） |
| [material-components/material-components-android](https://github.com/material-components/material-components-android/tree/master/catalog/java/io/material/catalog/adaptive) | Java + XML 最佳匹配；`AdaptiveListViewDemoActivity.java`、`AdaptiveListViewDemoFragment.java`、`AdaptiveListViewDetailDemoFragment.java`、`AdaptiveFeedDemoActivity.java`、`AdaptiveSupportingPanelDemoActivity.java`、`AdaptiveHeroDemoActivity.java`、`AdaptiveMusicPlayerDemoActivity.java` 及各 `res/layout/cat_adaptive_*.xml` |
| MDC `AdaptiveUtils.java` | 仅借鉴导航组件切换思路；其中 `MEDIUM_SCREEN_WIDTH_SIZE = 600`、`LARGE_SCREEN_WIDTH_SIZE = 1240` 为硬编码阈值，不得照搬 |
| MDC [CanonicalLayouts.md](https://github.com/material-components/material-components-android/blob/master/docs/adaptive/CanonicalLayouts.md) | Canonical Layouts 的 Views 实现说明与 `ConstraintSet` 用法 |

官方文档链接（均为 Views 路径）：

- [Responsive/adaptive design with views](https://developer.android.com/develop/ui/views/layout/responsive-adaptive-design-with-views)
- [Canonical layouts](https://developer.android.com/develop/ui/views/layout/canonical-layouts)
- [Two-pane layouts](https://developer.android.com/develop/ui/views/layout/twopane)
- [Build responsive navigation](https://developer.android.com/develop/ui/views/layout/build-responsive-navigation)
- [Use window size classes](https://developer.android.com/develop/ui/views/layout/use-window-size-classes)
- [`WindowSizeClass` API](https://developer.android.com/reference/androidx/window/core/layout/WindowSizeClass)
- [Multi-window support](https://developer.android.com/guide/topics/large-screens/multi-window-support)
- [Picture-in-picture](https://developer.android.com/develop/ui/views/picture-in-picture)

不建议参考或引入：Compose 示例与 Now in Android（API 体系不适用）；Compose Material3 Adaptive（设计行为可参考，
XML 不能直接复用）；第三方 Stance（Android 0.1.0 未正式发布且以 Compose 为主）；AutoSize、AndroidAutoLayout 等缩放库。

### 项目落地约束与实现检查清单

- 仅使用 Java、XML、ViewBinding；禁止 Kotlin、Compose 与第三方自适应/缩放库；不照搬外部示例语言与架构。
- 不复制 `AdaptiveUtils.java` 的 600/1240 硬编码阈值；宽度分档统一采用 600/840 与 `WindowSizeClass`。
- 不使用 `DisplayMetrics`、整屏尺寸或 `sw600dp` 判断当前窗口；以小窗为默认场景，`layout/` 必须完整可用。
- 不手写 `ViewGroup` 测量、滑动、拖拽或 Insets；分别交由 `SlidingPaneLayout`、`ConstraintLayout`、
  `RecyclerView`、`WindowInsetsCompat` 与 Material 导航控件处理。
- 资源分层以 `layout/` 兜底，按需增加 `layout-w600dp/`、`layout-w840dp/` 与对应 `values-*`；
  不新建 `layout-sw600dp-land/` 之类的独立播放布局副本。
- 保留 leanback flavor 独立，不改动 `app/src/leanback/` 与 `leanbackImplementation` 依赖。
- 验证配置变化、横竖屏、分屏、自由窗口与 PiP 下不丢失 Fragment/View 状态；Activity 接管 `configChanges` 时手动更新分档。
- 新增依赖需同时登记 `gradle/libs.versions.toml` 与 `app/build.gradle`，并确认离线 Gradle 构建可验证通过。

### 已知教训

播放页双栏布局使用按当前窗口宽度生效的 `app/src/mobile/res/layout-w600dp-land/activity_video.xml`，
与默认 `app/src/mobile/res/layout/activity_video.xml` 一样必须使用 `surface_type="surface_view"`；
残留 `surface_type="none"` 会导致只有声音没有画面。
后续不应再维护此类独立平板横屏布局副本，以免播放器属性与主布局失配。
