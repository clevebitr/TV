# app/build.gradle 踩坑记录

## rtmp-16kb

### 现象

APK 检测报告 `lib/arm64-v8a/librtmp-jni.so` 的 ELF `PT_LOAD` 段只按 4KB（`0x1000`）对齐，
在 16KB 页面大小的设备上无法加载，安装/上架检查给出 16KB 未对齐警告。

### 根因

`androidx.media3:media3-datasource-rtmp:1.11.1` 传递依赖 `io.antmedia:rtmp-client:3.2.0`，
该构件停留在 2021 年版本，其中的原生库在 NDK 未开启 16KB 对齐的时期编译；
上游 `ant-media/LibRtmp-Client-for-Android` 已在 PR #110（2025-09）合并 16KB 对齐支持，但未发布到 Maven Central。

### 证据

- `app/build/intermediates/merged_native_libs_blame/.../native-libs-blame-*.txt`：
  `librtmp-jni.so -> io.antmedia:rtmp-client:3.2.0`。
- 官方 3.2.0 的 arm64 `LOAD` 段 `p_align=0x1000`；替换后为 `0x4000`。
- 其余经检查的原生库（avif、gif、ffmpeg、mpv、mpegh 等）均为 `0x4000`。

### 处置

- 从 JitPack 获取已按 16KB 对齐重建的 fork：`com.github.mcxinyu:LibRtmp-Client-for-Android:v3.2.0.m2`。
  其 `classes.jar` 与 AndroidManifest 与原版字节一致，仅替换各 ABI 的 `librtmp-jni.so`。
- 固化到 `app/libs/rtmp-client-16k.aar`（sha256 `8fa44f51f823a73807a73fa06495bb0b7d624b0c2aea60675ff37df704b4b7cc`），
  在 `gradle/libs.versions.toml` 把 `media3-datasource-rtmp` 从 media3 bundle 中移除，
  在 `app/build.gradle` 显式声明该模块并 `exclude group: 'io.antmedia', module: 'rtmp-client'`，
  再附加本地 AAR。
- 验证口径：每个 64 位 `.so` 的 `PT_LOAD p_align >= 0x4000`，且 APK 内未压缩 `.so` 的数据起始偏移为 16384 的整数倍。
- 后续若官方发布 16KB 对齐版本，可直接恢复为 Maven 依赖并删除本地 AAR。
