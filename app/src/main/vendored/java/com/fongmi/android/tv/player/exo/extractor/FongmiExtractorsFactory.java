/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.fongmi.android.tv.player.exo.extractor;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.heif.HeifExtractor;
import androidx.media3.extractor.jpeg.JpegExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;

import com.fongmi.android.tv.player.exo.extractor.asf.AsfExtractor;
import com.fongmi.android.tv.player.exo.extractor.dsd.DffExtractor;
import com.fongmi.android.tv.player.exo.extractor.dsd.DsfExtractor;
import com.fongmi.android.tv.player.exo.extractor.dts.DtsExtractor;
import com.fongmi.android.tv.player.exo.extractor.mmt.TlvExtractor;
import com.fongmi.android.tv.player.exo.extractor.rm.RmExtractor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Wraps the official {@link DefaultExtractorsFactory} and appends the vendored fork extractors.
 *
 * <p>Official extractors run first so default MP4/MKV/TS/HLS/audio playback keeps its existing
 * sniffing order. The vendored extractors only run after all official extractors have declined the
 * input.
 */
@UnstableApi
public final class FongmiExtractorsFactory implements ExtractorsFactory {

  private final DefaultExtractorsFactory officialFactory = new DefaultExtractorsFactory();
  private SubtitleParser.Factory subtitleParserFactory = new DefaultSubtitleParserFactory();
  private boolean textTrackTranscodingEnabled = true;

  public synchronized FongmiExtractorsFactory setJpegExtractorFlags(
      @JpegExtractor.Flags int flags) {
    officialFactory.setJpegExtractorFlags(flags);
    return this;
  }

  public synchronized FongmiExtractorsFactory setHeifExtractorFlags(
      @HeifExtractor.Flags int flags) {
    officialFactory.setHeifExtractorFlags(flags);
    return this;
  }

  @Override
  public synchronized ExtractorsFactory experimentalSetTextTrackTranscodingEnabled(
      boolean textTrackTranscodingEnabled) {
    this.textTrackTranscodingEnabled = textTrackTranscodingEnabled;
    officialFactory.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled);
    return this;
  }

  @Override
  public synchronized ExtractorsFactory setSubtitleParserFactory(
      SubtitleParser.Factory subtitleParserFactory) {
    this.subtitleParserFactory = subtitleParserFactory;
    officialFactory.setSubtitleParserFactory(subtitleParserFactory);
    return this;
  }

  @Override
  public synchronized ExtractorsFactory experimentalSetCodecsToParseWithinGopSampleDependencies(
      int codecsToParseWithinGopSampleDependencies) {
    officialFactory.experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies);
    return this;
  }

  @Override
  public synchronized ExtractorsFactory setParseHagcMetadata(boolean parseHagcMetadata) {
    officialFactory.setParseHagcMetadata(parseHagcMetadata);
    return this;
  }

  @Override
  public synchronized Extractor[] createExtractors() {
    return createExtractors(Uri.EMPTY, Collections.emptyMap());
  }

  @Override
  public synchronized Extractor[] createExtractors(
      @Nullable Uri uri, Map<String, List<String>> responseHeaders) {
    Extractor[] official = officialFactory.createExtractors(
        uri == null ? Uri.EMPTY : uri, responseHeaders);
    List<Extractor> vendored = new ArrayList<>();
    vendored.add(new RmExtractor());
    vendored.add(new AsfExtractor());
    vendored.add(new DsfExtractor());
    vendored.add(new DffExtractor());
    vendored.add(new DtsExtractor());
    vendored.add(
        new TlvExtractor(
            subtitleParserFactory,
            textTrackTranscodingEnabled ? 0 : TlvExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA));
    Extractor[] result = Arrays.copyOf(official, official.length + vendored.size());
    for (int i = 0; i < vendored.size(); i++) {
      result[official.length + i] = vendored.get(i);
    }
    return result;
  }
}
