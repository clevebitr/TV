# Vendored FongMi Media3 extractors

These sources are copied from the Media3 fork that the old `lib-extractor-release.aar`
and the other private player AARs were built from:

- Upstream fork: <https://github.com/FongMi/media>
- Pinned commit: `3c2cbe8ac742c2fe15eff52f03eeb3b1b648848d` (`release-1.11.0-fongmi`)
- Mirror used for this import: <https://github.com/clevebitr/media> commit
  `2e2f5807bb2a846242e2ca2e37afbf9f56a8aaf3` (`MIRROR.md` records the same pinned SHA)

The fork is based on Media3 1.11.0; this app uses the official
`androidx.media3:*:1.11.1` artifacts. Only the missing, self-contained custom
extractors are vendored; official Media3 classes are not duplicated.

## Ported packages

- `extractor/rm` - RealMedia (`RM`/`RMVB`) container extractor
- `extractor/asf` - ASF (`ASF`/`WMA`/`WMV`) container extractor
- `extractor/dsd` - DSD (`DSF`/`DFF`/SACD sectors) extractors
- `extractor/dts` - raw DTS extractor, plus the fork's `DtsUtil` moved into this
  package to avoid clashing with official `androidx.media3.extractor.DtsUtil`
- `extractor/mmt` and `extractor/metadata/mmt` - MMT/TLV extractor and its
  metadata decoder
- `extractor/iso/IsoConstants.java` - shared sector-size constant needed by DSD

The packages are relocated under `com.fongmi.android.tv.player.exo.extractor`
and registered through `FongmiExtractorsFactory`, which runs all official
`DefaultExtractorsFactory` extractors first and appends the vendored ones.

## Adaptations for official 1.11.1

- Package names/imports relocated from `androidx.media3.extractor.*`.
- Fork-only `MimeTypes` constants moved to `FongmiMimeTypes`.
- Checker Framework annotations removed because official Media3 exposes them as
  compile-only annotations and the app does not declare that dependency.
- `MmtpReader` constructs official `H264Reader(SeiReader, allowNonIdrKeyframes,
  detectAccessUnits, containerMimeType)` with both flags enabled, matching the
  fork's removed-flag behavior as closely as possible.
- `MmtDataDecoder` is wired through `FongmiMetadataDecoderFactory` /
  `FongmiRenderersFactory`.

## Not ported yet

- `extractor/iso/{bdmv,dvd,sacd,udf}` and the fork's `IsoMediaSource` layer:
  official 1.11.1 has no ISO source, and BDMV playback additionally depends on
  the fork's modified `TsExtractor`/`TsPayloadReader` stack (192-byte M2TS,
  HDMV stream types) plus `MediaChapter`/`MediaEdition` APIs.
- TS extensions (`TrueHdReader`, `DtsProbeReader`, `Vc1Reader`, `PgsReader`,
  `LpcmReader`, `HlsSampleAesExtractorOutput`, DVD LPCM/private streams,
  `M2tsExtractor`): these require forking/replacing official `TsExtractor`,
  `DefaultTsPayloadReaderFactory` and `H265Reader` rather than appending a new
  extractor class.
