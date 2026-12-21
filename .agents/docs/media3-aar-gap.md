# media3 AAR 差异与补齐可行性

> 更新（2026-12-21）：本文件记录的是 5.5.6 私有 media3 基线。官方 `origin/release` 5.9.8 已改用官方 AndroidX Media3 1.11.1，不再依赖私有 AAR，并移除 MPV、弹幕、字幕/音频翻译与音频效果；本分支 `syncplay-5.9.8` 已同步，以下内容仅供追溯历史与 `fongmi` 分支参考。
>

> 记录时间：2026-12-01 · 基线：`syncplay-5.5.6` 分支 · 只读调研，未改动代码
> 结论先行：本项目依赖的 20 个 AAR 全部是作者 fork 的产物；公开仓库已看不到定制代码，
> 因此「靠公开源码补齐新版本 AAR」不可行，可行的是「冻结当前 pin + 备份产物」。

## 目录

1. 事实：fork 与上游的现状
2. 本项目需要的模块与私有符号
3. 新 TV 版需要的模块与差异
4. 补齐方案对比
5. 建议
6. 复现命令

## 1. 事实：fork 与上游的现状

| 对象 | 状态 | 是否含定制 |
| --- | --- | --- |
| `androidx/media`（上游 `release`） | 44 个 library 模块 | — |
| `FongMi/media` 的 `release`（默认分支） | 与上游一致，最新提交作者为上游人员 | 否 |
| `FongMi/media` 的 `main` / `media3-mkv-*` | 均为上游特性分支 | 否 |
| `FongMi/media@3c2cbe8a`（本项目 pin，2026-07-27，作者 FongMi） | 多出 `mpvplayer`、`ui_danmaku` 两个模块，另有就地 patch | 是 |
| `FongMi/TV@fongmi`（新版本 App） | `app/libs` 只有 `hook`/`tvbus`；`.gitignore` 忽略 `lib-*.aar`；仓库无构建 workflow | 是（AAR 私有产出） |

要点：

- 定制分成两类，**不是「上游 + 两个新模块」这么简单**：
  1. 新增模块：`mpvplayer`、`ui_danmaku`，以及后来的 `libass` 相关模块。
  2. 就地 patch：核心模块里新增/改造 API，例如上游 `PlayerView.java` 完全没有 danmaku 字样，而 fork 里有 `sendDanmaku(String)`；`common.MediaChapter`、`ui.PlayerSeekView` 也只存在于 fork。
- 因此**不能只把核心模块换成 Google Maven 的官方 AAR**，会缺类；也不能官方 AAR 与 fork AAR 混用同一模块（重复类）。
- 上游版本可用性：Google Maven 上 `media3-exoplayer` 已发布到 `1.11.0`、`1.11.1`、`1.12.0-rc01`，核心模块本身不缺。

## 2. 本项目需要的模块与私有符号

AAR 清单共 20 个，与 fork 根目录作者自己的 `move.txt` 逐项一致：`common, container, database, datasource, datasource-okhttp, datasource-rtmp, decoder, decoder-ffmpeg, decoder-mpegh, effect, exoplayer, exoplayer-dash, exoplayer-hls, exoplayer-rtsp, exoplayer-smoothstreaming, extractor, mpvplayer, session, ui, ui-danmaku`。

其中**上游不存在**的符号只有 10 个，`3c2cbe8a` 全部能满足：

| 模块 | 私有符号 |
| --- | --- |
| `lib-mpvplayer` | `MpvPlayer`, `MpvPlayerConfig`, `MpvAndroidOptions`, `MpvSubtitleOptions` |
| `lib-common` | `MediaChapter`, `MediaEdition` |
| `lib-ui` | `PlayerSeekView`（以及生成的 `R`） |
| `lib-exoplayer` | `DiskPreloadManager` |
| `lib-ui-danmaku` | `DanmakuConfig` |

## 3. 新 TV 版需要的模块与差异

`FongMi/TV@fongmi`（2026-11-27）共引用 170 个 media3 符号，其中**上游不存在**的 64 个，分布在 11 个模块：

| 模块 | 私有符号数 | 代表符号 |
| --- | --- | --- |
| `lib-common` | 17 | `DiscMenuController`, `DecoderMode`, `SubtitleContent`, `SubtitleOffsets`, `AudioChannelMix` |
| `lib-exoplayer` | 17 | `DecoderManager`, `BdjRuntime`, `SecondaryTextOutput`, `SubtitleTranscriptSession`, `EndTrimMediaSource` |
| `lib-mpvplayer` | 11 | `MpvPlayer`, `MpvLibrary`, `MpvDecoderMode`, `MpvDrmSupport`, `MpvVideoEqualizer` |
| `lib-libass`（私有） | 5 | `LibassPlaybackSession`, `LibassSubtitleController`, `LibassConfiguration` |
| `lib-effect` | 3 | `ColorToneAdjustEffect`, `DetailAdjustEffect`, `VideoAdjustment` |
| `lib-ui-danmaku` | 3 | `Danmaku`, `DanmakuConfig`, `DanmakuPlayerViewController` |
| `lib-datasource` | 2 | `IsoUri`, `ProgressiveIsoCache` |
| `lib-decoder-ffmpeg` | 2 | `FfmpegMotionInterpolationController`, `FfmpegMotionRenderersFactory` |
| `lib-ui` | 2 | `PlayerSeekView`（以及生成的 `R`） |
| `lib-exoplayer-hls` | 1 | `CmgConfiguration` |
| `lib-ui-libass`（私有） | 1 | `LibassPlayerViewController` |

即：新版本在原有基础上又增加了 libass 字幕渲染、BD/DVD 菜单、字幕转录与二次文本输出、运动插帧、杜比视界策略、解码器选择管理等能力，全部落在私有 patch 与私有模块里。

## 4. 补齐方案对比

| 方案 | 可行性 | 工作量 | 风险 |
| --- | --- | --- | --- |
| A. 冻结当前 pin，镜像源码 + 备份 AAR | 已完成 | ≈0 | 低（镜像在 `clevebitr/media`，AAR 在 `media3-deps`） |
| B. 自建最小 fork：官方 media3 1.11.0 + 回植 `mpvplayer`/`ui_danmaku`/现状 patch | 可行 | 中（约 1~2 周） | 中；需逐项验证 patch 是否仍适用 |
| C. 补齐到新 TV 的全部私有 API | 不可行 | 数周以上且无源可依 | 高；libass、BD-J、字幕增强等从未公开 |
| D. 放弃 fork，改官方 Maven + 砍掉依赖私有 API 的功能 | 可行 | 中高 | 功能损失：MPV 引擎、弹幕、章节、BD 菜单、字幕增强 |
| E. 从第三方渠道获取作者编译的 AAR | 不建议 | — | 来源不明、版本不可控、供应链与许可风险 |

## 5. 建议

1. **已做**：`FongMi/media@3c2cbe8a` 已镜像到 `clevebitr/media`（原始 SHA 保留，`main` 指向该提交，另有一个 `MIRROR.md` 说明来源），`.github/media3-deps.env` 的 `MEDIA3_FORK_REPO` 已指向镜像。保留原 SHA 的原因是 AAR 资产名由它派生，改名会触发一次无意义的重编。
2. AAR 产物已备份在 `media3-deps` release（`media3-aars-3c2cbe8a…-36dd48ed.zip`，约 45 MB），该 release 不要删除。
3. 需要新版本某个功能时，先对照第 3 节的符号表：命中私有符号的，只能放弃或自研；只用到上游符号的，理论上可以只用官方 AAR。
4. 长期若确定不再需要 MPV 与弹幕，再考虑 D，并可顺带把 `app/build.gradle` 的 `fileTree` 换成 Maven 依赖。

## 6. 复现命令

```bash
# 上游与 fork 的模块列表差异
gh api "repos/androidx/media/contents/libraries" --jq '.[]|select(.type=="dir")|.name' | sort
gh api "repos/FongMi/media/contents/libraries?ref=<sha>" --jq '.[]|select(.type=="dir")|.name' | sort

# 某个类是否属于上游
gh api "repos/androidx/media/contents/libraries/ui/src/main/java/androidx/media3/ui/PlayerView.java?ref=release" --jq .content | base64 -d | grep -c -i danmaku

# App 用到的 media3 符号
grep -rho "androidx\.media3\.[a-zA-Z0-9_.]*" --include=*.java --include=*.kt app/src | sort -u
```
