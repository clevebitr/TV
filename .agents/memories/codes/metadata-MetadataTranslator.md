# 译文重建遗漏新增字段

## 现象

开启自动汉化后，影视资料详情里刚接入的短评与季号消失；关闭汉化则正常。
问题只在标题或简介需要翻译的条目上出现，中文条目看不出异常。

## 根因

`MetadataTranslator.rebuild`（`app/src/main/java/com/fongmi/android/tv/metadata/MetadataTranslator.java:194`）
在翻译完成后用 `MediaMetadata.builder()` 重新构造对象，字段靠逐个 `.xxx(source.getXxx())` 复制。
`MediaMetadata` 新增 `comments`、`season` 时只改了模型、缓存与 Provider，没有同步 `rebuild`，
译文对象就退回了 Builder 默认值（空列表与 0），随后 `MetadataCache.putDetail` 把这份缺字段的译文写入缓存。

## 证据

- `MetadataTranslator.rebuild` 原实现只复制到 `cast` 字段，直接跳到 `rating`。
- 调用链 `MediaMetadataService.fetchDetail` → `MetadataTranslator.translate` → `rebuild` → `MetadataCache.putDetail`，
  译文回调覆盖了先前展示的原文对象。

## 处置

- 在 `rebuild` 中补 `.comments(source.getComments())` 与 `.season(source.getSeason())`。
- 后续给 `MediaMetadata` 加字段时，按本文件检查清单同步：`MediaMetadata.Builder`、`MetadataCache.DetailDto`、
  `MetadataTranslator.rebuild`、以及 UI 渲染处。
