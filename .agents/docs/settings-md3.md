# 设置页的 Material 3 版式

## 综述

手机版设置页（主设置、播放设置、预载设置）改用 Material 3 的列表版式：
分组标题、圆角分组容器、56dp 起高的条目，开关类设置改用开关控件，取值类设置改用「标题 + 取值 + 箭头」。
版式由三个公共控件与一组样式支撑，业务页（首页、直播、搜索等）布局未改动。

背景模糊作为实验性外观项加入主设置页，作用于整个壁纸背景；受系统渲染能力限制，仅在 Android 12 及以上提供。
背景颜色同样位于「外观」分组：壁纸类型包含「纯色」一档，底色铺在壁纸图片之下，两者互不顶替。
设置页提供「弹幕」入口进入独立弹幕设置页（搜索接口、自动搜索、爬虫优先与播放面板入口）；
「其他」分组提供「日志」入口进入手机端应用日志查看与管理页，详见 `log-viewer.md`。
播放设置页包含「上下滑切换」开关（默认关闭，关闭时不触发点播换集与直播换台）。

## 目录

- 公共控件
- 版式规范
- 背景模糊
- 接入方式

## 细节

### 公共控件

均位于 `app/src/main/java/com/fongmi/android/tv/ui/widget`，资源位于 `app/src/main/res`，供后续页面复用。

| 控件 | 职责 |
| --- | --- |
| `SettingSectionView` | 分组标题，统一字号、字距与上下留白 |
| `SettingGroupView` | 圆角分组容器，负责底板、轮廓裁剪与条目分隔线 |
| `SettingItemView` | 设置条目，支持标题、摘要、取值、箭头、开关 |

`SettingItemView` 的 XML 属性定义在 `app/src/main/res/values/attrs.xml`：

| 属性 | 说明 |
| --- | --- |
| `settingTitle` | 标题 |
| `settingSummary` | 摘要，可省略 |
| `settingValue` | 尾部取值，可省略 |
| `settingIcon` | 前置图标，可省略 |
| `settingChevron` | 是否显示箭头，默认显示 |
| `settingSwitch` | 是否使用开关，显示开关时箭头隐藏 |
| `settingChecked` | 开关初始状态 |

运行时接口：`setTitle`、`setSummary`、`setValue`、`setIcon`、`setChevronVisible`、
`setSwitchVisible`、`setChecked`、`isChecked`、`setOnSwitchChangedListener`。

`setOnSwitchChangedListener` 的参数是自定义接口，不是 `CompoundButton.OnCheckedChangeListener`。
`setChecked` 只同步显示状态，不触发回调，因此可用于初始化与外部状态回填。

### 版式规范

- 页面左右留白 16dp，分组之间由分组标题的上下留白分隔，页面底部留白 16dp。
- 分组容器圆角 16dp，底板为 15% 黑色，分隔线为 10% 白色并从两侧内缩 16dp。
- 条目最小高度 56dp，左右内边距 16dp、上下 8dp；标题用 Body Large，取值与摘要用 Body Medium。
- 标题占据剩余宽度，取值上限 140dp 且中段省略，箭头与开关互斥。
- 含额外操作按钮的条目（点播、直播、壁纸）使用 `Widget.App.Setting.Row` 横排，
  条目不显示箭头，右侧放 48dp 的图标按钮。
- 开关类设置点击整行与点击开关等效；取值类设置点击整行弹出单选对话框或切换取值。

相关样式定义在 `app/src/mobile/res/values/styles.xml`：`Widget.App.Setting.Row`、
`Widget.App.Setting.IconButton`、`Widget.App.Setting.Button`。

### 背景模糊

- 设置项为主设置页「外观」分组中的「背景模糊」，取值关、轻、强，对应模糊半径 0、12dp、24dp。
- 取值保存在 `Setting.getWallBlur`，半径由 `Setting.getWallBlurRadius` 换算为像素。
- `CustomWallView` 通过 `ConfigEvent.blur()` 接收即时变更，仅重新建立渲染效果，不重新加载壁纸。
- 实现基于 `View.setRenderEffect`，要求 Android 12 及以上；低版本不显示该设置项。

### 接入方式

新增设置页时按以下顺序书写：`SettingSectionView` 声明分组，`SettingGroupView` 包裹条目，
条目使用 `SettingItemView` 并在代码中调用 `setValue` 或 `setChecked` 同步状态。
开关类条目不要调用 `setOnClickListener`，否则会覆盖整行切换开关的内部行为。
