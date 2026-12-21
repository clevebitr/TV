# 一起看（Syncplay）已知问题

> 2026-12-21：本分支已同步官方 `release` 5.9.8（官方 AndroidX Media3 1.11.1）。上游已移除弹幕播放，房间聊天改由 `SyncPlayManager#notice` 显示在播放器状态叠层（非全萤幕为 Toast）；以下 5.5.x 记录保留供追溯，接口与实现已按 5.9.8 适配。


> 记录时间：2026-11-25 · 基线：`syncplay-5.5.6` 分支（App 5.5.6 + 一起看）
> 发布产物：`v5.5.9-syncplay`（4 个 APK，versionCode 559，已用仓库 Secrets 中的密钥签名）

---

## BUG-1 房间用户列表不显示 — 已修复（`5.5.7-syncplay` 待验证）

**现象**：已连接房间、进度能同步，但「一起看」面板里的「房间用户」区域看不到任何用户（甚至连自己也没有）。

**协议层已验证正常**（本地跑 `repos/syncplay` 的 `syncplayServer.py`，用 JVM 测试直连）：

```
USERS(1)
   [roomA] tester file=测试剧集 第3集 ready=false
```

双客户端测试里也打印了 `users: alice bob`，说明 `List` 请求/解析/回调链路是通的。

**相关代码**

| 位置 | 作用 |
| --- | --- |
| `sync/SyncPlayClient#requestList()` | 发送 `{"List": null}` |
| `sync/SyncPlayClient#handleList()` | 解析 `{"List":{room:{user:{...}}}}` |
| `sync/SyncPlayManager.Session#onUsers()` | 过滤空名 → `users` → `dispatchUsers()` |
| `SyncPlayDialog#render()` | `adapter.setItems(...)` + 控制 `recycler`/`empty` 可见性 |
| `ui/adapter/SyncPlayUserAdapter` | 简单 `RecyclerView.Adapter` |

**可能原因（按怀疑度排序）**

1. `CustomRecyclerView` 在 `NestedScrollView` 里 `wrap_content` 被测量成 0 高 —— 此时 `info`、`leave` 按钮都正常，只有列表区域空白，最容易误判为“没数据”。
   - 验证：临时给 `recycler` 加固定高度（如 `android:layout_height="120dp"`）或把列表改成普通 `LinearLayoutCompat`（代码里手动 addView），能显示即为测量问题。
2. `getUsers()` 返回空：请求 `List` 的时机早于服务端登录（`Hello` 尚未处理）而被丢弃。
   - 验证：在 `render()` 里打日志 `manager.getUsers().size()`；或点面板右上「刷新」按钮再观察。
3. 双方不在同一房间（「创建房间」在房间名为空时会各生成随机名），此时列表里只有自己。
   - 验证：面板 `info` 行显示的房名是否一致。

**已实施修复**

- 用户列表不再用 `RecyclerView`：`dialog_sync_play.xml` 换成 `LinearLayoutCompat#users`，`SyncPlayDialog#renderUsers()` 用 `AdapterSyncPlayUserBinding` 逐行 inflate，彻底规避 `NestedScrollView` 内的测量问题。
- `SyncPlayManager` 增加 join/leave 兜底：收到 `Set.user` 的 `joined`/`left` 事件时直接增删用户；打开面板且已连接时再主动 `requestUsers()` 一次。
- 删除不再使用的 `SyncPlayUserAdapter`。
- 本地实测（真服务器 + JVM 驱动）：客户端加入后列表显示 `alice bob`；`alice` 断线后立即变为 `bob`（不等 `List` 刷新）。

**原分析（保留）**

- 最省事：把 `recycler` 换成 `LinearLayoutCompat` + `LayoutInflater` 逐行填充，彻底规避滚动容器里的测量问题（用户量本身很小）。
- 或给 `recycler` 设置 `android:layout_height="wrap_content"` + `android:nestedScrollingEnabled="false"` 之外，再显式 `setHasFixedSize(true)` 并在 `roomGroup` 可见后 `requestLayout()`。
- 顺带：`Session#onRoomEvent("joined"|"left")` 后已经会 `requestUsers()`，如果确认是时机问题，可在 `onHello` 之后延迟 300ms 再请求一次。

---

## BUG-2 只能同步同一视频的进度，不能同步选集 — 已修复（`5.5.7-syncplay` 待验证）

**现象**：A 换集后，B 仍停留在原视频（只同步播放/暂停/进度）。

**现状设计**：`Set.file` 已经在收发，但接收端只弹提示，不切集。

| 位置 | 现状 |
| --- | --- |
| `SyncPlayManager#syncFile()` | 连接后/换集时发送 `Set.file`，名字取 `PlayerManager#getMediaTitle()`（剧集标题） |
| `SyncPlayManager.Session#onFileChanged()` | 只 `toast("%s 切换到 %s")`，不做切换 |
| `PlayerManager#getMediaTitle()` | 返回 `MediaMetadata.title`，拿不到 `Episode` 对象 |

**要实现的行为**：一端换集 → 另一端自动切到对应剧集，并继续保持进度同步。

**已实施修复**

- `SyncPlayManager` 新增 `EpisodeHandler { getEpisodeName(); switchEpisode(name) }`；`syncFile()` 优先用当前剧集名（回退到媒体标题）；收到他人 `Set.file` 且与本地不同时，先提示再回调 `switchEpisode`。
- 手机版 / 电视版 `VideoActivity` 在 `onResume/onPause` 注册、注销 `EpisodeHandler`：按 `Episode#getName()` 在 `mEpisodeAdapter.getItems()` 里匹配后调用 `mVod.selectEpisode(item)`；已选中则直接返回，避免回环。
- 电视版 `EpisodeAdapter` 补了 `getItems()`。
- 换集后本地 `syncFile()` 会再发一次同名（对端按“同名忽略”处理）。
- 本地实测（真服务器 + JVM 驱动）：对端发 `Set.file=第3集` → `[HANDLER] switchEpisode(第3集)` + 提示；重复发同名不再触发；本端换集后 `getEpisodeName()` 会上报新名字。

**原方案（保留供参考）**

1. **发送端拿稳定标识**
   - 在 `PlayerManager` 暴露当前剧集信息（例如 `getEpisodeName()` / `getEpisodeUrl()`），或在 `VodPlaybackController#selectEpisode()` 时把当前 `Episode` 记到 `PlaySpec`/`PlayerManager`。
   - `syncFile()` 发送 `episode.getName()`（同源同剧集名一致），必要时用 `vodId + "#" + urlHash` 兜底（Syncplay 文件名上限 250 字符，URL 可能超限，建议存 hash）。
2. **接收端加回调接口**
   ```java
   public interface EpisodeHandler { boolean switchEpisode(String file); }
   // SyncPlayManager: setEpisodeHandler/clearEpisodeHandler
   ```
   - `mobile/VideoActivity`（和 `leanback/VideoActivity`）在 `onResume/onPause` 注册/注销：
     ```java
     private boolean onSyncEpisode(String file) {
         Episode item = mEpisodeAdapter.getItems().stream()
             .filter(e -> file.equals(e.getName())).findFirst().orElse(null);
         if (item == null || item.isSelected()) return false;
         mVod.selectEpisode(item);   // 主线程
         return true;
     }
     ```
   - 匹配顺序建议：先按 `Episode#getUrl()`（最精确），再按 `Episode#getName()`。
3. **防回环 / 防抖动**
   - 收到的 file 与本地当前 file 相同 → 直接忽略。
   - 远端切集后本地会 `syncFile()` 再发一次同名（对端忽略），无需额外处理。
   - 切集后服务端会下发带 `doSeek` 的 `State`，沿用现有 `REMOTE_WINDOW`（1.5s）窗口即可避免被立刻拉回旧进度。
4. **提示文案**：`sync_play_file` 已有（`%1$s 切换到 %2$s`），命中切换时可再加一句“已为你切换”。

**已知局限**

- 双方必须使用**同一站点/同一剧集列表**才能按名称或 URL 匹配；不同源时无法自动切集（可退化为仅提示）。
- 直播（Live）不适用。

**后续验证清单**

- [ ] 两端进同一房间，A 点下一集 → B 3 秒内切到同一集，且进度对齐
- [ ] B 切集后 A 不会反向跳回
- [ ] 单端换集不会引发反复来回切集（防回环）
- [ ] 换集期间的暂停/播放状态与房间一致
- [ ] 用户列表在 1 人 / 2 人 / 3 人时都正确（BUG-1 回归）

## BUG-3 换集只用剧集名匹配，跨播放源时会静默失败 — 已修复

**现象**：两端播放源（爬虫站点）不同时，A 换集 B 没反应，也没有任何提示。

**实现**

- `Set.file` 载荷升级为 `剧集名\u0001站点key\u0001vodId`（`SyncPlayItem`，≤240 字符；对非本 App 客户端仍可读，用户列表/提示只显示剧集名）。
- 接收端按优先级处理：
  1. 同站点（或对端未携带源）→ 在本地剧集列表按名字匹配后 `mVod.selectEpisode(item)`；
  2. 不同站点 → 用 `VodConfig.get().getSite(key)` 解析站点，构造 `Vod(site, vodId)` 调 `mVod.selectSource(vod)`，并记下待选剧集，等详情返回后（`renderEpisodes`）自动选中；提示「已切换到播放源 X」；
  3. 站点不存在 / 剧集找不到 → 提示「无法切换到 X：未找到该剧集或播放源」（不再静默）。
- 防抖动：15 秒内不会反复切回刚离开的站点（避免两端互相来回切源）；`getCurrentItem()` 只有在 `History.siteKey == 当前站点` 时才上报 `vodId`，避免发出错配的 site/vod 组合。
- 本地实测（真服务器 + JVM 驱动）：
  ```
  [alice] file by bob raw=第1集|siteA|vod1
  [HANDLER] switchTo(第3集, site=siteB, vod=vod9)
  [NOTIFY] alice switched to 第3集
  [HANDLER] switchTo(第9集, site=siteB, vod=vod9)
  [NOTIFY] SWITCH FAILED 第9集   ← 失败反馈
  ```

**注意**：自动切源依赖目标站点存在于本机配置（同一个配置源/站点列表）；不同配置会提示失败。

**补充（`5.5.9-syncplay`）：让换集真正可靠**

对齐 Kazumi 的关键点，并修掉我们自己的问题：

1. **发送时机**：Kazumi 在「播放器完成初始化」时对比 `currentFileName` 再发 `Set.file`。我们原来只靠 `PlayerManager.onMediaItemTransition`，不可靠 → 现在在起播入口 `startPlayback()`（每次起播，含换集/切源）显式调用 `SyncPlayManager#onLocalMediaChanged()`，并同时推送一个 `doSeek` 的 `State` 把房间时间轴切到新集；`onMediaItemTransition` 保留作兜底。
2. **剧集标识**：除剧集名外增加 **index**（当前剧集列表序号）与站点/vodId，接收端匹配顺序 `名字 → index → 切源 → 失败提示`。
3. **加入房间不要抢房主**：原来连接后立刻发布自己的 file，新人一进房就把房主拉回自己的集数。现在连接阶段**不再发布 file**：
   - 空房间（`init` 无 user）→ 发自己的 file + `doSeek`（成为房主）；
   - 有人房间（`init` 有 user）→ 记住房主，`List` 回来后用房主的 file 自动切到同一集（`adoptAuthority()`）。

   本地实测：
   ```
   [NOTIFY] follow alice
   [HANDLER] switchTo(第5集 idx=4 site=siteA)   ← 入房即同步房主剧集
   --- alice switches episode
   [HANDLER] switchTo(第6集 idx=5 site=siteA)   ← 换集跟随
   ```
4. 剧集实体在 `renderEpisodeSelection` / `startPlayback` 时缓存（`syncEpisode`），不再依赖 adapter 的即时选中态。

**注意**：自动切源依赖目标站点存在于本机配置（同一个配置源/站点列表）；不同配置会提示失败。

---

## BUG-4 换集跟随在实际设备上仍失败 — 已修复（`5.5.10-syncplay`）

**现象**：A 换集后，B 收到 `Set.file` 但停留在原集（或提示「无法切换」），只在部分场景（同站点、双方都在播放页前台、剧集列表已加载）才偶发成功。

**根因（按影响排序）**

1. **跨源时不先匹配本地剧集**：`VideoActivity` 的 `switchTo()` 只在「对端站点 == 本地站点」时才在本地列表按名字找集；两端用了同一个剧的不同站点/不同搜索条目时，B 会直接走切源分支。目标站点在 B 的配置里不存在 → 直接失败（虽然 B 本地明明有同一集）。这与 BUG-3 里写的「先本地按名字匹配，再切源」不一致。
2. **`Set.user.file` 没有回写用户列表缓存**：`SyncPlayManager.users` 只在 `List` 回复时更新。房主换集后缓存里仍是旧文件，`adoptAuthority()` 会用旧集把已经跟到新集的 B **拉回旧集**（本地 JVM 驱动已复现：`switchTo(第2集)` 后紧跟 `switchTo(第1集)`）。
3. **播放页不在前台时文件事件直接丢失**：`EpisodeHandler` 只在 `onResume/onPause` 注册；B 在后台/PiP/播放暂挂时收到换集，`handler == null` 就只弹一个失败提示，恢复后也不会补切。
4. **发布集数依赖 handler 注册**：`startPlayback()` 里调无参 `onLocalMediaChanged()`，`getLocalItem()` 在 handler 为 null 时回退到 `PlayerManager.getMediaTitle()`，而它是**剧名**（每集相同），于是 B 认为文件没变。
5. **只搜索当前线路（flag）**：A 切到另一条线路的剧集时，B 的 `EpisodeAdapter` 只有当前线路的集数，找不到就失败。

**已实施修复**

- `SyncPlayItem` 增加第 5 段 `vodName`（剧名；超长时自动退回 4 段/纯集名），接收端据此判断是否同一部剧；仍兼容旧的 3/4 段格式。
- `VodPlaybackController#selectEpisode(name, index)`：按**名字 → 序号**在**所有线路**里查找，必要时先切线路再选集；找不到返回 false。
- 两端 `VideoActivity#switchTo()` 改为：先本地（同一部剧）按名字/序号选集，成功即返回；找不到且对端带源时才切源。
- `SyncPlayManager` 增加 `localItem` / `pendingRemote` / `flushPendingRemote()`：
  - 收到的远端换集若当时 handler 不可用，先缓存，`onStart` 注册 handler 或剧集列表刷新后自动补切；
  - `Set.user.file` 即时更新用户列表缓存，`adoptAuthority()` 不再用旧集覆盖；
  - `EpisodeHandler` 从 `onResume/onPause` 挪到 `onStart/onStop`（PiP、权限弹窗等 onPause-only 场景不再丢事件）；
  - `startPlayback()` 显式 `onLocalMediaChanged(getCurrentItem())`，不再回退到剧名；
  - 关键路径加 `Log.d("SyncPlay", ...)`（`adb logcat -s SyncPlay` 可看收发/切换过程）。
- 跨源待选集数改用 `selectEpisode(name, index)`，并保留「找不到」提示。

**本地验证（真 Syncplay 服务器 + JVM 驱动，含 manager 真实代码）**

```
--- A switches to ep2 while B has no handler
[SyncPlay] file from alice: 第2集|siteA|vod1|1|测试剧集
B local=第1集 (handler 未注册，先缓存)
--- B screen resumes
[SyncPlay] apply remote 第2集...
[B] switchTo(第2集 idx=1 site=siteA vodName=测试剧集)
B local=第2集
--- A switches to ep3
[B] switchTo(第3集 idx=2 ...)
B local=第3集
ALL OK
```

**回归验证清单**

- [ ] 两端同站点：A 换集 → B 3 秒内跟进，且不会被拉回
- [ ] 两端不同站点/不同搜索条目（同一部剧）：B 按本地同名/同序号集切换，不再误切源
- [ ] B 在后台/PiP 时 A 换集，B 回到播放页后自动跟到当前集
- [ ] A 切到另一条线路的剧集，B 也能跟到
- [ ] 用户在播放页内连续换集不会来回跳（防回环）

---

## BUG-5 换集消息实际未发出（主线程 TLS I/O）— 已修复（`5.5.11-syncplay`）

**现象**：两端都在 5.5.10、同一房间、都显示已连接，但 A 换集 B 完全没反应（日志里连 `publish file=` 都没有）；点「离开」有时直接闪退。

**设备日志（OPPO Pad，5.5.10）**

```
E/AndroidRuntime: FATAL EXCEPTION: main
  android.os.NetworkOnMainThreadException
    at com.android.org.conscrypt.ConscryptEngineSocket.close(...)
    at SyncPlayClient.close(...)
    at SyncPlayManager.leave(...)
    at SyncPlayDialog.onClick(...)
```

**根因**

- `SyncPlayClient.send()` / `close()` 直接在调用线程写 TLS socket；而 `Set.file`、`State`、`List` 大量由主线程触发（`startPlayback`、`onLocalPlayState`、对话框刷新）。
- 该机型上 Glide 的调试分支启用了 `StrictMode.detectNetwork().penaltyDeath()`，主线程写 socket 会抛 `NetworkOnMainThreadException`：
  - `sendFile()` / `sendState()` 里的 `catch (Exception ignored)` 把异常吞掉 → **换集消息静默丢失**，所以对端永远收不到 `Set.file`；
  - `leave()`/`close()` 没有兜底 → 主线程关 TLS socket 时直接崩溃。

**修复**

- `SyncPlayClient` 增加专用写线程 `SyncPlayWriter`：所有 `Set` / `State` / `List` 消息一律入队，由后台单线程按序写出；`Hello` 仍由连接线程同步发送以保证握手顺序。
- `close()` 也改为在写线程关闭 socket（TLS `close_notify` 同样会产生网络 I/O），不再在主线程关连接。
- 写失败时通过 `onClosed` 上报，不再静默。
- 增加 `connect` / `hello` / `closed` / `publish` / `file from` / `apply remote` / `switchTo` 日志（`adb logcat -s SyncPlay`）。

**验证**：5.5.11 安装后 `adb logcat -s SyncPlay` 应能看到 `publish file=...`、对端 `file from ...`、`switchTo ...`，换集跟随恢复；「离开」不再崩溃。

---

## BUG-6 退出播放页不离开房间、误发换集/进度重置 — 已修复（`5.5.12-syncplay`）

**现象**：用户/房主退出播放器页后仍留在房间；退出时对方进度被重置；空房间里的用户列表仍显示已退出的人；留在房间的人换集/暂停，已退出播放页的设备还会弹提示。

**根因**

- `SyncPlayManager` 是进程单例，`VideoActivity` 结束时没有调用 `leave()`，连接一直保持。
- 播放服务 `shutdown()` 会 `stopAndClear()` 清空媒体项，触发 `PlayerManager.onMediaItemTransition` / `onPlayWhenReadyChanged`，而 `SyncPlayManager` 没有判断播放器是否还有媒体，直接发布了一个 `Set.file` + `doSeek` 的 `State`，把房间进度拉回 0。
- 连接没断开，所以服务端仍认为该用户在房间里，后续事件也继续推给它。

**修复**

- 两端 `VideoActivity#onDestroy()` 在 `isFinishing()` 时调用 `leave()`。
- `SyncPlayManager.Player` 新增 `hasMedia()`；所有本地发布/状态推送在 `!hasMedia()` 时直接返回，不再发送空播放器的文件/进度。
- 播放器被清空后延迟 3 秒仍无媒体 → 自动 `leave()`（覆盖通知栏停止、系统回收等不经过 Activity 退出的路径）。
- 离开时若本端正在缓冲，先发一个恢复状态再断开，避免房间卡在暂停。

---

## BUG-7 缓冲同步 — 已实现（`5.5.12-syncplay`）

**目标**：线路/网络差的用户缓冲时，暂停整个房间，其他端提示“xxx 正在缓冲”；缓冲完成后自动继续。

**协议限制**：Syncplay 服务端会重建 `State.playstate`，只保留 `position/paused/doSeek/setBy`，自定义字段会被丢弃。因此缓冲标记放在 `Set.file` 的第 6 段：

```
第1集sitevodIdindex剧名1   ← 开始缓冲
第1集sitevodIdindex剧名2   ← 缓冲完成，恢复
第1集sitevodIdindex剧名            ← 普通文件（清除缓冲态，不自动恢复）
```

**实现**

- `PlayerManager.onPlaybackStateChanged` 通知 `SyncPlayManager.onLocalBuffering()`；缓冲 800ms 后才上报，避免瞬时抖动。
- 缓冲开始：`Set.file(buffering=1)` + `State(paused=true)`；每 5 秒重发一次文件心跳（20 秒超时保护）。
- 其他端收到 `buffering=1` → 暂停本地播放并提示；收到 `buffering=2` → 清除缓冲标记并恢复（即使 State 被 clientIgnore 丢弃也能恢复）；收到普通文件 → 只清除标记，不强行恢复。
- 缓冲端在缓冲期间手动暂停，结束时不发恢复；其他端也保持暂停。
- 用户离开/缓冲超时 → 自动恢复房间，不会永久卡住。
- `SyncPlayDialog` 用户列表显示「缓冲中」，并通过 `Listener.onBufferingChanged` 实时刷新。

---

## BUG-8 全屏观看时随机退回搜索结果页 — 已修复（`5.5.12-syncplay`）

**根因**

1. `SyncPlayClient.close()` 在写线程已关闭的竞态下会回到调用线程（主线程）关闭 TLS socket，触发 `NetworkOnMainThreadException` → 崩溃 → 回退到搜索页。
2. 观看中 Syncplay 跨源换集失败时，`VodPlaybackController.detailEmpty()` 可能调用 `finishVod()`，把播放器页关掉。

**修复**

- `close()` 的兜底关闭改为新建后台线程，绝不在主线程关 socket；`closeQuietly` 改为捕获 `Throwable`。
- 跨源换集设置 15 秒保护位；失败时提示「无法切换…」并留在当前播放页，不再 `finish()`。

---

## UI 面板重做（`5.5.12-syncplay`）

- 首次进入：两个大按钮（创建房间/加入房间）+ 同步服务器入口。
- 服务器页：官方服务器 + 自定义服务器列表，每项显示延迟（全部并行测速）、STARTTLS 开关、保存/返回。
- 创建房间：昵称 + 房间号（6-11 位数字，默认随机 8 位，可编辑/持久化），复制/重新生成，显示当前服务器。
- 加入房间：昵称 + 房间号（默认空，数字键盘，粘贴按钮），显示当前服务器。
- 已连接页保留房间号/延迟/用户列表/退出房间，用户列表实时显示「缓冲中」。

---

## BUG-9 高延迟下进度被反复拉回、缓冲被打断 — 已修复

**现象**：Syncplay 服务器延迟较高（或对端网络较差）时，进度会被反复 seek 拉回，播放器的缓冲进度几乎每次都被「拉回」重置；缓冲等待只有一闪而过的 toast，看不出房间为什么停住。

**根因（对照 `Syncplay/syncplay` 服务端源码）**

1. `syncplay/server.py` 的 `Room.getPosition()` 每秒把房间时间轴重锚到 `min(watchers)`，即**房间进度跟着最慢的成员**。
2. 我们原来的状态回执沿用收到的（或上一次事件快照的）`position`，于是“落后的位置”被写回服务端 → 房间时间轴被拽回去 → 所有人 drift 变大 → 再 seek 回来 → 缓冲又被清空，形成循环。
3. 纠偏 seek 只受 `REMOTE_WINDOW`(1.5s) 限流；seek 后播放器重新缓冲时 `getPosition()` 仍是旧值/目标值，下一批 State 又满足 drift → 反复 seek。
4. 自己纠偏 seek 触发的 `onPositionDiscontinuity`（media3 会在 seek 完成后再次回调 `SEEK_ADJUSTMENT`）超过 1.5s 窗口后会被 `onLocalSeek()` 当成用户 seek 广播出去 → 双端互相 seek。
5. 纠偏 seek 引起的重缓冲 800ms 后被当成“本端网络慢”，于是把整个房间暂停。

**修复**

- 状态回执改到主线程按**实时播放位置**构造（`Session#onStateReply` → `replyState()`），并遵循服务端「min(watchers)」语义：上报 `max(本端位置, 房间位置估计)`，落后的客户端不再把房间拽回去。
- `SyncPlayClient` 补齐协议语义：自己的 state 变更未被服务端 ack 前，回执只发 ping + `ignoringOnTheFly`（与官方客户端一致），并加 3 秒兜底避免永久静音。
- 纠偏 seek：延迟相关死区（`SEEK_DRIFT + rtt/2`，最多 +2.5s）、递增冷却（4/6/8/10s）、缓冲中不 seek，`seekGuardTarget` 按位置+时间窗口过滤自己 seek 的回声。
- 纠偏 seek 造成的重缓冲有 6 秒宽限期（`seekBufferingUntil`），不会再误报“本端缓冲”去暂停房间。
- 收到对端缓冲状态时立即本地暂停（`pauseForBuffering()`），不等 paused State，避免先跑远再被拉回。

**缓冲等待叠加层**

- 新增 `sync/SyncPlayOverlay` + `res/layout/view_sync_buffering.xml`：等待对端缓冲时在播放器内叠加「正在等待 xxx 缓冲…」+ 加载指示器，`SyncPlayManager#getBufferingMessage()` 提供文案，`onBufferingChanged` 驱动刷新。
- 两端 `VideoActivity#initView()` 挂载到 `mBinding.video`（`index 1`，在播放器之上、控件之下），`onDestroy()` 解绑；本端缓冲仍沿用播放器自带的加载指示器。

---

## BUG-10 用「变速追平」替代频繁 seek，并兼容播放器倍速 — 已实现

**目标**：与官方客户端一致——小偏差不 seek（seek 会丢弃当前缓冲），而是短暂调整播放速率慢慢追平；同时用户的倍速选择、UI 显示与历史记录必须不受影响。

**实现**

- `PlayerManager` 拆成两个值：`speed`（用户选择，UI/历史/`getSpeedText()` 都用它）与 `tempo`（同步用的临时倍率，不持久化、不上 UI）。
  - `getSpeed()` 仍返回实时速率（DLNA / `server/process/Media` 用），新增 `getUserSpeed()`。
  - `setSpeed/addSpeed/subSpeed/toggleSpeed` 全部基于 `getUserSpeed()`；用户手动调速会清掉 `tempo`。
  - 新增 `setSyncTempo(float)`：`speed * tempo` 应用到播放器，不支持变速的播放器返回 false。
  - `PlaybackAction.applySpeedText()` 与 `ControlDialog` 历史写入改回「用户速度」，避免把 0.95 记进历史/播放器面板。
- `SyncPlayManager` 阈值改成官方语义：`SEEK_DRIFT` 1.5s → 4s（`rewindThreshold`），落后 5s 以上才向前 seek（`fastforwardThreshold`）；偏差 >1.5s 时 `0.95x`（落后则 `1.05x`）追平，回到 0.15s 内恢复 1.00x，并 toast 提示一次。
- 暂停/缓冲/seek/换集/离开都会 `resetTempo()`，不会把 0.95 带到下一集或下一个状态。

**为什么落后方向用 1.05x**：官方 `dontSlowDownWithMe` 场景下落后端只上报全局位置、不做任何补偿，会长期落后；我们既然已经用 `max(本端, 房间)` 上报，落后端用一个对称的微加速收敛，比等 5s 再跳更平滑。

---

## 关于「换集改用 Set.playlistIndex」的评估（未实现）

服务端语义（`server.py` / `protocols.py`）：

- `Set.playlistChange{files}` → `room.setPlaylist` 广播给房间；`playlistIsValid()` 限制 **250 项 / 合计 10000 字符**。
- `Set.playlistIndex{index}` → `room.setPlaylistIndex` 并把 `{user,index}` 广播给**所有人（含发送者）**；客户端 `changeToPlaylistIndex` 只是取 `roomPlaylist[index]` 这个名字。
- 加入房间时服务端一定会发一次 `playlistChange` + `playlistIndex`（我们目前把这条当成 `init` 事件用）。

结论：**不建议作为换集主通道**，理由是 index 只有在「所有人共享同一份 playlist」时才唯一；我们两端可能来自不同采集源，集名/集数不同，index 会指错集。当前 `Set.file` 里的 `剧集sitevodIdindex剧名` 反而是 name-first、index-fallback、可跨源定位的，更稳。

如果确实要和**官方客户端（mpv/VLC/GUI）**混房间，可以再加一层互操作（不影响现有通道）：
1. 只在房间 playlist 为空或与本端完全一致时发 `Set.playlistChange`（避免两端互相覆盖），超长直接不发。
2. 换集时额外发 `Set.playlistIndex`。
3. `hadFirstPlaylistIndex` 区分「加入时的 init」与「实时切集」，否则我们现在的 `handleSet` 会把每次切集误判成 init。
4. 接收端仍以 `Set.file` 为准，`playlistIndex` 只作为兜底映射。

---

## 附：本轮发布信息

- 分支：`syncplay-5.5.6`（`fongmi` 保持 5.8.9；旧状态在 `backup/5.8.9-syncplay`）
- 本次版本：`5.5.12-syncplay`（versionCode `562`，tag `v5.5.12-syncplay`）
- CI：`.github/workflows/release.yml`（先从 `FongMi/media` 的 `3c2cbe8ac7` 构建 20 个 media3 AAR，再打 4 个 APK 并发布）
  - 发布步骤加了 `target_commitish: ${{ github.sha }}`：之前手动触发时 tag 被建在默认分支，`v5.5.6`~`v5.5.9` 四个 tag 全部指向 `2a3115ee6`；现在保证 tag 指向实际构建的提交。
- 签名：仓库 Secrets `ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`（keystore 备份在维护者本机 `~/.tv-signing/`）
- 已修：`Player is accessed on the wrong thread`（连接前在主线程快照播放器状态）；自定义服务器/昵称/房间持久化；输入框文字贴边

---

## BUG-11 换集后跟随端跳到新集后半段 — 已修复（`5.5.15-syncplay` 待验证）

**现象**：A 换集后，**只有跟随端 B** 跳到新集的后半段，跳到的位置约等于旧集末尾，新集比旧集短时甚至超过新集时长。偶发，弱源（走解析）时更容易出现。

**根因**

1. `VideoActivity#startPlayback()` 先 `startPlayer()`，`needParse() || useParse` 时走 `player().parse(...)`，**异步**换源；此刻播放器里仍是旧集。紧随其后的 `onLocalMediaChanged(item)` 在 `pushLocalMediaChange()` 里读 `getPosition()` / `getDuration()`，读到的是**旧集的位置**。
2. `sendState(doSeek=true)` 把这个位置发出去，服务端 `forcePositionUpdate` 直接把它当房间位置广播（`server.py:180`），跟随端按 `State(doSeek)` 在新集里 seek 到同一秒数。
3. 发布端自己看不到这一点：`applyState` 对 `setBy == 自己` 的 State 直接返回，所以只有对端跳。
4. 之后房间也纠不回来：`roomPosition / roomPositionAt` 只在 `close()` 清零，换集不重置；`sendState(doSeek=false)` 取 `max(本端位置, estimateRoomPosition())`，两端都把旧时间轴报回去，服务端 `min(watchers)` 也只能得到旧值。

**修复**

- 集数真正变化时（`SyncPlayItem#matches` 为假）重锚房间时间轴：`resetRoomTimeline(0, true)` 并发 `State{position:0, paused:true, doSeek:true}`，与官方客户端 `changeToPlaylistIndex(resetPosition=True)` 一致。
- 换集进行中置 `switchPending`：忽略远端 State（位置、暂停与 seek 均不处理），不发布本端暂停/seek 事件，也不再上报本端缓冲（新集加载不是弱网）。两端同时换集时，若仍处理对端的「换集暂停」，双方会互相把房间按住，形成死锁；`finishSwitch()` 会用本端真实状态收尾，因此这段时间忽略暂停是安全的。
- 新集就绪后再发布真实位置：`onMediaItemTransition`（新媒体已进播放器）与播放器 `STATE_READY` 两个入口都会调用 `finishSwitch()`；8 秒仍未就绪（例如切换失败）由 `checkSwitchExpired()` 用当前真实位置解锁房间，不会把房间永久停在 0。
- `applyState` 也用自己的回显更新房间时间轴估计（`setBy == 自己` 只跳过播放器动作），换集后 `max(本端, 估计)` 不再把旧时间轴写回。
- 收到他人换集、`switchTo()` 前后同样置 `switchPending` 并重锚估计。
- 换集时顺带清掉旧集的缓冲标记与心跳，避免「旧集的缓冲中」跟着心跳继续广播。

**验证要点**（`adb logcat -s SyncPlay`）

- 发布端应看到 `episode changed, room timeline reset`，随后是 `episode ready at <ms>`。
- 跟随端在换集后不应出现 `seek to <旧集末尾秒数>`；`episode ready at` 的值应与发布端接近。

---

## BUG-12 缓冲状态互相暂停（一端缓冲、另一端反复进入等待）— 已修复（`5.5.15-syncplay` 待验证）

**现象**：一人缓冲把房间暂停后，另一人恢复没多久又被判为「自己缓冲」，反过来暂停房间，两端轮流卡在「等待 xxx 缓冲」；切集后尤其容易出现。

**根因**

1. `resumeIfBufferingPaused()` 只判断 `remoteBuffering` 是否为空，不看本端是否仍在缓冲。本端缓冲会话结束时也可能发出「解除暂停」，此时对端仍在缓冲，房间被提前放开后又立刻暂停，形成来回。
2. 被暂停端的源在暂停期间往往掉连接，恢复播放必然重新拉流；`onLocalBuffering` 只对「自己纠偏 seek 后 6 秒」设了宽限，对这种**预期内的重缓冲**没有宽限，800ms 后就被报成一次新的缓冲事件，触发对端暂停。
3. 缓冲心跳每 5 秒刷新 20 秒软超时，缓冲端彻底卡死时房间会被无限期暂停。
4. 缓冲标记挤在 `Set.file` 第 6 段，`encode()` 长度超限时**静默丢弃**该段，对端会把心跳当成「普通文件」，按「缓冲结束但保持暂停」处理。

**修复**

- `resumeIfBufferingPaused()` 增加互锁：本端仍在缓冲时不解除暂停；解除时同时设置 `resumeGraceUntil`。
- `REMOTE_RESUME_GRACE`（8 秒）：因远端暂停/换集而恢复后的第一次重缓冲不计入缓冲事件。
- 本端缓冲结束但房间里仍有人缓冲时，不再发「解除暂停」，只上报当前状态。
- 本端缓冲结束后调用 `resumeIfBufferingPaused()`，覆盖「被别人的缓冲暂停着、自己的缓冲也结束了」这一路径。
- `BUFFERING_MAX`（45 秒）硬上限：软超时仍由心跳续期，硬超时不续期，到点强制清除该用户的缓冲标记并恢复房间，提示「缓冲过久，已继续播放」。
- `SyncPlayItem#encode()` 超长时优先牺牲 `vodName`（必要时留空段），缓冲标记不再被丢弃。

**验证要点**

- 一端拔网/限速触发缓冲：另一端只暂停一次，恢复后 8 秒内不再因重缓冲反向暂停。
- 切集后两端都经历加载缓冲：不应出现「A 缓冲 → B 暂停 → B 缓冲 → A 暂停」的循环。
- 缓冲端进程被杀：对端最多 45 秒后自动恢复。

---

## 新增：断线自动重连 — 已实现（待验证）

**背景**：`SyncPlayClient.onClosed` 之前直接 `close()`，弱网抖一下或切后台回来就掉出房间，只能重进面板手动加入。

**实现**

- `connect()` 拆成 `connect()`（记录目标）+ `open()`（建连）；`detach()` 只断开连接、保留 `endpoint/room/username/tls`，`close()` 才清空目标。
- 掉线后按 2/4/8/16/16/16 秒退避重连，最多 6 次；面板停留在房间页并显示「连接断开，N 秒后重连」。
- 重连期间 `isReconnecting()` 为真，`leave()` 会取消待重连并回到大厅。
- 服务端 `Error`（密码错、房间名非法等）标记 `isFatal()`，不重试，直接断开并提示，避免死循环。
- 重连成功后与「新用户入房」同一路径：不发布自己的文件，走 `init`/`adoptAuthority` 跟随房间当前集数与位置；`JOIN_GRACE` 生效，避免刚回来就被旧状态拽走。
- 服务端 `PROTOCOL_TIMEOUT = 12.5` 秒才判定离线，退避窗口内的重连通常能拿回原来的身份与位置。

**注意**：若旧连接尚未被服务端判定离线，`findFreeUsername` 可能给昵称加后缀，此时以 `Hello` 返回的名字为准（`username` 已刷新），旧身份会在 12.5 秒后自然消失。

---

## 新增：房间聊天弹幕 — 已实现（待验证）

**协议**（`syncplay/protocols.py`、`syncplay/server.py`）

- 发送：顶层 `{"Chat":"文本"}`；未知顶层命令会被服务端 `dropWithError`，因此不能自造命令名。
- 接收：`{"Chat":{"username":"...","message":"..."}}`；服务端 `sendChat` 广播给房间内**所有人（含发送者）**，所以本地不做回显。
- 长度：服务端按 `maxChatMessageLength`（默认 150）截断，`Hello.features` 里带该值，客户端已读取。
- 版本门槛 `CHAT_MIN_VERSION = 1.5.0`，我们声明 1.7.0；`--disable-chat` 的服务端会静默忽略。

**实现**

- `Hello` 的 `features.chat` 改为 `true`；
- `SyncPlayClient`：`sendChat()`、`handleChat()`、`onChat` 回调；发送走既有写线程，不在主线程做 TLS I/O。
- `SyncPlayManager`：`sendChat()` 限频 1.2 秒，`appendChat()` 把消息交给 `Player#sendDanmaku()` 渲染成弹幕（复用 `PlayerManager → PlaybackService → PlaybackActivity` 的既有通道）。
- 面板：原先的聊天区已移出面板（见下一节），房间页只保留房间信息与用户列表。

**验证要点**

- 两端进同一房间，A 发一句话：B 立刻以弹幕形式看到，A 自己也看到一次（不是两次）。
- 消息不再进面板，历史只留在 `logcat` 的 `chat` 行。
- 服务端 `--disable-chat` 时发送不报错、也不显示。

---

## 新增：评论叠夹层与状态 HUD — 已实现（待验证）

**背景**：房间聊天原先放在「一起看」面板里，看剧时发一句话要先暂停全屏、唤出面板；同步状态（暂停、等待缓冲、倍速微调）只靠 Toast，全屏时既挡画面又留不住。

**实现**

- 评论组件从面板搬到播放叠夹层：`view_control_vod_action.xml` 新增 `chat` 行（样式按钮 + 输入框 + 发送），宽 300dp，夹在动作条的「缩放」与「字幕」之间，动作条 `gravity=center_vertical` 让文字项与输入框同一中线、行高随内容自适应；`dialog_sync_play.xml` 与 `SyncPlayDialog` 中的聊天区（标题、日志、预设短语、输入框）全部删除，面板只保留房间信息与用户列表。
- 显示条件：`isFullscreen() && !isLock() && SyncPlayManager.isSyncing()`，其余情形恒隐藏；重连期间保持可见，避免输入中被打断。发送走既有的 `SyncPlayManager#sendChat()`，服务端回显后由 `Player#sendDanmaku()` 渲染，发送者同样只有一条。
- 房间聊天以弹幕承载，因此发送时若弹幕开关处于关闭状态会临时打开；离开房间或退出播放页后恢复原值，用户手动切换过则以手动为准。
- 控制叠层的自动隐藏以软键盘为信号：键盘弹出且输入框有焦点时不计时，键盘收起后重新计时；点击画面仍可立即收起。
- 样式按钮打开 `DanmakuSettingDialog`，字号、透明度、描边、投影、样式与颜色均可边看边调。
- 状态 HUD：`view_sync_hud.xml`（`SyncPlayHud`）挂在 `activity_video.xml` 的 `video` 容器里、**控制叠层之前**，右对齐、`marginTop/marginEnd = 12dp`；呈现方式是 12sp 白字加文字阴影，没有底板，单行截断，`maxWidth = 220dp`，以求尽量不挡画面。三行独立增减：倍速行、等待行（`sync_play_overlay_wait`）、通知行（暂停/继续/进出房/换集等）。控制叠层可见时 `SyncPlayHud#setSuppressed(true)` 整体让位，避免与顶栏右侧按钮互压。
- 缓冲提示只有一个入口：HUD 显示时（全屏）由等待行承担，居中卡片 `SyncPlayOverlay` 自动让位；HUD 不在时（TV 端、手机未全屏）仍由该卡片提示；`addRemoteBuffering()` 不再额外发一条通知行。
- `SyncPlayManager` 增加 `hudEnabled/notice`：全屏且前台时状态文案进 HUD（4 秒后自动消失，连续消息覆盖上一条），其余情形回落 `Notify.show()`。`onStop()` 会关闭 HUD，后台播放时的房间提示仍走 Toast。
- 倍速自检：倍速只在收到远端状态时才会被重新评估，而客户端不周期性发包，房间安静下来微调就会一直挂着。因此 `tempo != 1` 时每 2 秒用 `estimateRoomPosition()` 重算一次漂移：`|drift| ≤ TEMPO_RESET` 回 1 倍速，反向超过 `TEMPO_DRIFT` 则反向微调，播放状态变化时直接复位。
- `applyTempo()` 不再弹 Toast：倍速变化只推 `onNoticeChanged` 让 HUD 刷新，回到容差并 `resetTempo()` 后该行自动消失。
- 倍速锁定：`SyncPlayManager#isSpeedLocked()` 以 `isSyncing()`（已连接或重连中）为判据，房间配置存在但从未连上时照常可调。为真时动作条的倍速项隐藏、`onSpeed()` 提示「房间内无法调整倍速」、长按加速手势（`onSpeedUp/onSpeedEnd`）直接忽略、`ControlDialog` 的倍速滑杆禁用并回弹。
- 手机端收纳：动作条在房间内被压缩（隐藏播放器/解码/循环/缩放/片头片尾/倍速/弹幕源/版本/章节），空出的位置放「更多」，点击打开既有的 `ControlDialog`；`刷新` 与 `重播` 面板没有对应入口，因此仍留在动作条。该面板的可见性改由 `PlaybackAction.hasXxx(player)` 推导，不再镜像被压缩的动作条。

**验证要点**

- 未进房间、房间未连上、锁屏状态下叠夹层都没有评论行；断线重连期间评论行不消失。
- 两端同房：A 在叠夹层发一句话，两端各出现一次弹幕；1.2 秒内连发只提示「发得太快了」，输入框内容保留；发送成功后键盘收起、控制条恢复自动隐藏。
- 偏差进入 `TEMPO_DRIFT` 后右上角出现倍速行，追平后自动消失；与「房间暂停」同时发生时 HUD 自动增高为两行。
- 远端成员缓冲：全屏时只有右上角等待行，未全屏时只有画面中央卡片，不再同时出现。
- 退出全屏或切后台后状态提示恢复 Toast，倍速行不显示。
- 弹幕开关原本关闭：发一句话后自动打开，退出房间或退出播放页后仍为关闭。
- 房间内长按画面不再加速；设置面板的倍速滑杆不可拖动。房间地址填错、连接失败后倍速仍可调整。
