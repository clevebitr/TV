# MetadataCache 模型字段直接序列化

## 结论

缓存 JSON 直接由 Gson 读写模型字段，不再维护独立 DTO：

- 详情：写入读取 `MediaMetadata` 私有字段，读取反序列化到 `MediaMetadata.Builder` 再 `build()` 清洗
  （列表不可变拷贝、空串归一、字段来源清理、`matchConfidence` 缺失按 HIGH）。
- 候选与条目配置：直接读写 `MetadataCandidate` 与 `ScrapeConfig`；候选缺省字段由 `normalizeCandidate` 补齐。
- 因此新增或重命名 `MediaMetadata` 字段时，必须同步 `MediaMetadata.Builder` 同名同类型字段，并检查
  `TRACKED_FIELDS`/`hasFieldValue` 与导出逻辑；无需再改独立 DTO。
- `app/proguard-rules.pro` 已保留这些模型类与 Builder 的字段名，避免 R8 混淆破坏缓存兼容。
- `MediaMetadataCodecTest` 校验往返、嵌套模型、旧缓存缺省字段与候选规范化；字段重命名导致的不兼容由测试与
  缓存版本升级兜底，旧版本前缀需加入 `MetadataCache.STALE_PREFIXES`。
