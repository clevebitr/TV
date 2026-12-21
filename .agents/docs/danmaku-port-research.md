# 弹幕移植与弹幕源管理调研

## 综述

当前 `syncplay-5.9.8` 已同步上游 `release` 5.9.8，使用官方 AndroidX Media3 1.11.1；旧分支
`syncplay-5.5.6` 的弹幕搜索、设置与渲染链路在切换官方 Media3 时被上游移除。当前仓库仅残留
数据模型、布局、字符串与部分播放状态字段，无法渲染弹幕，也无法搜索或管理弹幕源。

旧基线的弹幕源只是单个 API URL，不具备多源概念；`Danmaku` 表示单集搜索结果或弹幕文件地址。
若需要用户添加、编辑、启停与排序弹幕源，应在恢复旧功能的同时新增独立源模型与存储层，再按阶段
接入渲染，避免整体回退到旧私有 Media3 架构。

## 目录

- 旧基线实现
- 当前分支现状
- 弹幕源模型与存储
- 搜索与播放链路
- 渲染接入方案
- 实施阶段与最小范围
- 风险与待决事项

## 细节

### 旧基线实现

- 渲染依赖私有 Media3 fork 的 `androidx.media3.ui.danmaku` 模块，核心为 `DanmakuView` 与
  `DanmakuController`；对应本地未跟踪产物为 `app/libs/lib-ui-danmaku-release.aar`，不属于第三方
  DanmakuFlameMaster。
- 核心 Java 类包括 `api/DanmakuApi`、`setting/DanmakuSetting`、`ui/dialog/DanmakuDialog`、
  `DanmakuSearchDialog`、`DanmakuSettingDialog`、`DanmakuSettingPanel`，以及移动端
  `SettingDanmakuFragment`、`DanmakuApiDialog` 与 TV 端 `SettingDanmakuActivity`、`DanmakuApiDialog`。
- 播放链路通过 `PlayerManager`、`PlaybackActivity` 与 `VideoActivity` 将弹幕配置、启用状态、
  数据源、搜索结果与聊天消息传入私有播放器 UI；`VodPlaybackMedia`、`VodPlaybackController`
  负责自动搜索与结果回填。
- 旧弹幕设置包含显示开关、字号、透明度、粗体、描边/投影、颜色模式、滚动时长、时间偏移、
  屏幕最大数量、显示区域、行数与间距等偏好项；`DanmakuSetting` 负责边界约束与配置输出。
- 旧弹幕源由 `Config.danmaku` 或偏好项 `danmaku_api_url` 提供单个 URL，由 `DanmakuApi` 以
  GET/POST 规则请求并解析；`DanmakuApiDialog` 仅支持编辑或清空该 URL。
- 旧 `Danmaku{name,url}` 是单集弹幕结果，不是源配置；`Result.danmaku` 可携带多个结果并在
  播放页临时选择或追加，不持久化。

### 当前分支现状

- 当前可用性缺口：弹幕搜索、设置对话框、源编辑、渲染均缺失；`HomeActivity` 的设置子页索引 3
  无对应 Fragment，移动端与 TV 设置入口未开放弹幕页。
- 当前残留内容：
  - `bean/Danmaku`、`gson/DanmakuAdapter`、`ui/adapter/DanmakuAdapter`
  - `PlaySpec` 的弹幕列表与 `selectDanmaku`、`toggleDanmaku`、`clearDanmaku`、`addDanmaku`
  - `Result.danmaku`、`Config.danmaku`、`VodConfig` 的 `danmaku` 字段和 `Site.danmaku`
  - 移动端与 TV 的部分 `dialog_danmaku*.xml`、`view_danmaku_*.xml`、`fragment_setting_danmaku.xml`、
    `activity_setting_danmaku.xml` 及字符串
  - `VideoActivity` 的 `syncDanmakuEnabled`、`hideDanmaku` 与 `ControlDialog` 中的弹幕入口占位
- 当前 `/remote/danmaku` 分支不完整，缺少有效分发；`RefreshEvent` 的弹幕事件无消费者；
  `PlaybackContent`、`DanmakuData` 相关代码暂无调用。
- 上游关闭弹幕链路的关键提交为 `9b0e882f6`（切换官方 AndroidX Media3）；`../fengmi_TV` 的
  `fongmi` 5.9.8 仍保留完整弹幕实现，但依赖新版私有 `DanmakuPlayerViewController`，本地旧 AAR
  不包含该 API，不能直接照搬。

### 弹幕源模型与存储

- 新增 `DanmakuSource`，至少包含：`id`、`name`、类型（`legacy`/`dandanplay`/`bilibili`/`customJson`）、
  URL 或模板、请求方式、可选 headers/body 模板、`enabled`、`builtIn`、优先级、可选应用凭据与备注。
- 使用 `Prefers` 以 JSON 保存源列表；现有备份/恢复会自动包含自定义源。启动时将旧的
  `danmaku_api_url` 与 `Config.danmaku` 迁移为首条自定义源，重复 URL 去重。
- 内置源与自定义源分离：内置源默认启用且可重置，自定义源支持新增、编辑、删除、启用、排序；
  源校验需检查 URL 合法性、超时、响应大小与解析失败回退。
- UI 入口：移动端恢复 `SettingDanmakuFragment` 并增加“弹幕源管理”，TV 端恢复
  `SettingDanmakuActivity`；新增源管理列表与编辑对话框，提供测试连接、保存、删除与启停；
  设置页保留旧弹幕显示项。

### 搜索与播放链路

- 自动搜索：播放准备或换集时，按优先级遍历启用源；若爬虫 `Result.danmaku` 已有结果则优先使用，
  同时遵守 `Site.danmaku == 0` 的禁用配置。
- 手动搜索：`DanmakuSearchDialog` 支持关键词与集数、源选择、结果列表、点击选中；搜索结果与当前
  播放项关联，避免换源/换集竞态覆盖。
- 多源请求需支持取消、超时、错误隔离与结果去重；单源失败不得阻塞播放或阻塞其他源。
- `DanmakuApi` 恢复并重构为统一搜索入口，保留旧版 URL 模板/GET/POST 兼容；后续为
  dandanplay/Bilibili 等增加独立适配器，不把协议细节耦合进源管理 UI。
- 播放数据链路恢复 `VodPlaybackMedia.searchDanmaku`、`VodPlaybackHost.loadDanmaku`、
  `VodPlaybackController.applyPlaybackResult`、`PlayerManager` 与 `PlaybackService` 的回调，
  移动端与 TV 端 `VideoActivity` 恢复弹幕按钮与状态同步。
- `/remote/danmaku` 与 `Action` 的弹幕推送/刷新命令在恢复时补齐，避免保留永久返回冲突的死路径。

### 渲染接入方案

- 推荐保持官方 Media3 1.11.1，不整体恢复旧私有 Media3 fork。优先方案是将旧 `ui-danmaku` 核心
  源码内嵌为可追踪的独立模块/源集，避免依赖未入库的 `lib-ui-danmaku-release.aar` 导致 CI 不可复现；
  若短期采用本地 AAR，需先验证其来源、许可与发布可复现性。
- 新增 `DanmakuPlayerController` 封装 `DanmakuView` 与 `DanmakuController`，由
  `PlaybackActivity`/`VideoActivity` 管理 bind/unbind 与生命周期；在移动端单栏、移动端
  `layout-w600dp-land` 双栏与 TV 播放布局中加入弹幕覆盖层。
- 同步点覆盖：播放/暂停、seek、倍速、换集、缓冲、错误恢复、全屏、横竖屏、分屏、PiP、
  Web 播放切换、一起看节奏控制与聊天消息；弹幕关闭时一起看聊天仍由现有 HUD 承担。
- 注意层级与触摸：弹幕层应与字幕、控制条、`widget` 与一起看叠层协调，避免遮挡控制按钮或
  抢占手势；PiP 与后台音频场景不创建/显示弹幕层。
- 第三种不推荐方案是恢复完整私有 Media3/MPV 架构，维护成本高且与当前 release 依赖冲突。

### 实施阶段与最小范围

- 第一阶段（建议先做）：弹幕源模型与存储、旧 URL 迁移、源管理 UI、搜索与选择、设置页入口、
  播放页按钮与数据链路；渲染接口先预留空实现，可独立验证源管理与搜索。
- 第二阶段：内嵌 `ui-danmaku` 源码模块并接入 `DanmakuPlayerController` 覆盖层，打通播放同步、
  自适应布局、PiP 与一起看聊天；同时验证官方 Media3 1.11.1 的二进制/R8 兼容性。
- 可选第三阶段：内置 dandanplay/Bilibili 适配、源导入导出、直播弹幕、弹幕内容列表、外部字体
  与持久化弹幕缓存。
- 第一阶段关键文件方向：`setting/DanmakuSetting`、`bean/DanmakuSource`、
  `setting/DanmakuSourceStore`、`api/DanmakuApi`、`ui/dialog/Danmaku*`、
  `SettingDanmakuFragment`/`SettingDanmakuActivity`、`PlaySpec`、`PlayerManager`、
  `PlaybackService`、两套 `VideoActivity` 与设置入口布局。

### 风险与待决事项

- 私有 `ui-danmaku` AAR 未纳入版本控制且来源较旧，需确认内嵌源码或替换为成熟第三方库的许可与
  兼容性；不得假定 fongmi 5.9.8 的新 API 可用。
- 第三方弹幕源存在签名、Cookie、反爬与接口变化风险；自定义 URL 需防范超时、大响应、SSRF 与
  凭据进入备份明文的泄露风险。
- 现有自适应布局、一起看 HUD、字幕层与播放页 PiP 交互复杂，弹幕覆盖层需逐项回归。
- 待确认决策：
  1. 第一阶段源类型先支持旧版通用模板 + 自定义 JSON，还是同时实现 dandanplay/Bilibili 内置适配。
  2. 是否一次性完成源管理与渲染接入，或先交付第一阶段再评估渲染。
  3. 一起看聊天是否继续使用现有 HUD，还是后续统一并入弹幕渲染层。
