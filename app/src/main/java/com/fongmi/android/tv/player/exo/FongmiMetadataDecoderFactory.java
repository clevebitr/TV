/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.fongmi.android.tv.player.exo;

import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.metadata.MetadataDecoderFactory;
import androidx.media3.extractor.metadata.MetadataDecoder;

import com.fongmi.android.tv.player.exo.extractor.FongmiMimeTypes;
import com.fongmi.android.tv.player.exo.extractor.metadata.mmt.MmtDataDecoder;

/** Adds the MMT metadata decoder to the official {@link MetadataDecoderFactory#DEFAULT}. */
@UnstableApi
public final class FongmiMetadataDecoderFactory implements MetadataDecoderFactory {

  public static final MetadataDecoderFactory DEFAULT = new FongmiMetadataDecoderFactory();

  @Override
  public boolean supportsFormat(Format format) {
    if (FongmiMimeTypes.APPLICATION_MMT_DATA.equals(format.sampleMimeType)) {
      return true;
    }
    return MetadataDecoderFactory.DEFAULT.supportsFormat(format);
  }

  @Override
  public MetadataDecoder createDecoder(Format format) {
    if (FongmiMimeTypes.APPLICATION_MMT_DATA.equals(format.sampleMimeType)) {
      return new MmtDataDecoder();
    }
    return MetadataDecoderFactory.DEFAULT.createDecoder(format);
  }
}
