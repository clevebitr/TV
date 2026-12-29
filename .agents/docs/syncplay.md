# 一起看（Syncplay）

## 综述

一起看通过 Syncplay 协议把同一房间的播放位置、暂停与切集状态保持同步。
协议层与同步状态机位于 main 的 `sync` 包，界面入口只在 mobile 形态提供；
TV/leanback 不提供创建、加入与房间管理入口，仅保留播放页的同步挂载与遥控换集能力。
房间成员聊天以房间弹幕形式渲染，不再占用右上角 HUD。

## 目录

- 分层与文件
- 连接与协议
- 同步策略
- 缓冲与切集
- 房间弹幕与聊天
- 配置与持久化
- 边界与已知取舍

## 细节

### 分层与文件

- 协议层（main）：`sync/SyncPlayClient` 负责 TCP/STARTTLS 连接、换行 JSON 读写、
  RTT 与 `State` 阻塞计数；`sync/SyncPlayEndpoint` 解析服务器地址；`sync/SyncPlayItem`
  编解码 `Set.file` 中的剧集来源与缓冲标记；`sync/SyncPlayUser` 对应用户行。
- 状态机（main）：`sync/SyncPlayManager` 单例持有会话与房间时间线，负责重连退避、
  漂移修正、缓冲互相暂停、换集协调、测速与通知派发；`sync/SyncPlayOverlay` 渲染缓冲等待卡片。
- 播放接入（main）：`player/PlayerManager` 实现 `SyncPlayManager.Player`
  （位置、播放态、缓冲态、`setSyncTempo`），并在用户倍速 `setSpeed` 入口检查倍速锁；
  `service/PlaybackService` 绑定/解绑播放器并在销毁时离开房间。
- 移动端界面（mobile）：`ui/dialog/SyncPlayDialog` 提供创建/加入/服务器/房间页，
  `sync/SyncPlayHud` 显示同步状态与自动调速；播放页 `VideoActivity` 实现
  `EpisodeHandler` 与 `Listener`，并负责房间弹幕的渲染路由。
- 设置：`setting/SyncPlaySetting` 只读写服务器地址、STARTTLS、昵称与最近房间号。

### 连接与协议

- 默认使用官方服务器列表与 STARTTLS；`SyncPlayClient` 的 `VERSION` 是 Syncplay 客户端
  协议兼容版本，不能替换为 `BuildConfig.VERSION_NAME`。
- 连接在专用守护线程池执行，读写线程分别命名；重连按 2/4/8/16 秒退避，最多 6 次，
  服务端明确拒绝时立即结束会话。首次建连失败同样进入退避重试。
- `List` 响应包含全服房间，`SyncPlayManager.onUsers` 只保留当前房间成员。
- 协议状态字段在 `SyncPlayClient` 内由 `stateLock` 保护，发送与接收状态不会互相覆盖。

### 同步策略

- 房间时间线以服务器广播的状态为基准，本地按最近一次状态外推当前房间位置。
- 小漂移用临时倍速微调（±5%），覆盖在用户选择的倍速之上，不修改用户倍速与界面显示；
  超过阈值才执行 seek，并对 seek 结果设置冷却与宽容差，避免反复回冲。
- 本地状态变化广播 `doSeek`；自身回声只用于重锚房间时间线，不驱动本地播放器。
- 房间时间线在收到远端状态时更新；被本地防抖窗口丢弃的远端状态不会污染时间线。
- 用户倍速在会话期间由同步层锁定，移动端与媒体会话入口统一被 `PlayerManager.setSpeed` 拒绝。

### 缓冲与切集

- 远端成员缓冲经 `Set.file` 自定义字段广播；本地缓冲经 800ms 确认后发布并启动 5 秒心跳。
  软超时 20 秒、硬超时 45 秒；硬超时后抑制该成员心跳直到其发出非缓冲 file 或离开，
  恢复播放时同时恢复本地播放。
- 缓冲状态跟随全局缓冲暂停标志，不发送用户手动暂停状态。
- 切集通过 `Set.file` 携带剧集、站点、vodId、集索引与剧名；`sameEpisode` 仅在来源缺失时
  退化为按集名匹配，有来源时要求站点/ID 匹配，或两端剧名一致才视为同一集。
- 切集期间 `switchPending` 阻止应用旧状态、回复保守的 0 秒暂停状态，并设置独立过期定时器；
  远端切集加载完成后按房间基准对齐，不广播本地历史续播位置。
- 播放页销毁时离开房间；服务销毁时同样释放会话，避免残留幽灵成员。

### 房间弹幕与聊天

- 聊天输入条位于全屏控制条内，发送后由服务器广播并回显一次。
- `SyncPlayManager.Listener.onChat` 把房间聊天交给移动端 `DanmakuPlayer.showRoomDanmaku`，
  以昵称前缀加固定青色渲染，不受剧集弹幕颜色覆盖/渐变与类型显隐影响。
- 房间弹幕无视剧集弹幕总开关与来源加载状态，弹幕层关闭或未加载剧集弹幕时仍会短暂显示，
  队列超过保持窗口或随切源/加载失败而清理；仅在画中画、Web 播放或页面隐藏时不渲染。
- 右上角 HUD 只承载同步状态（缓冲等待、自动调速、房间事件提示），不再显示聊天内容。

### 配置与持久化

- `SyncPlaySetting` 使用 `Prefers` 保存 `sync_play_endpoint`、`sync_play_tls`、
  `sync_play_nickname`、`sync_play_room`，业务代码不直接操作 SharedPreferences。
- 官方服务器强制使用 STARTTLS；自定义服务器由弹窗的 TLS 开关控制。

### 边界与已知取舍

- TV/leanback 不提供一起看入口，也不在设置页提供配置。
- 播放自然结束（`STATE_ENDED`）尚未作为独立同步事件广播；依赖自动下一集的切集流程处理。
- 平台对同一房间的昵称无重名校验，重名以服务端回复为准。
- 聊天仅保留当前会话内的弹幕回显，不保存历史记录。
