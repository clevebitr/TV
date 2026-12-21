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

import android.content.Context;
import android.os.Looper;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.metadata.MetadataRenderer;

import java.util.ArrayList;

/** Uses the vendored MMT metadata decoder while keeping the official default renderer set. */
@UnstableApi
final class FongmiRenderersFactory extends DefaultRenderersFactory {

  // Matches DefaultRenderersFactory.METADATA_RENDERER_COUNT.
  private static final int METADATA_RENDERER_COUNT = 4;

  FongmiRenderersFactory(Context context) {
    super(context);
  }

  @Override
  protected void buildMetadataRenderers(
      Context context,
      MetadataOutput output,
      Looper outputLooper,
      int extensionRendererMode,
      ArrayList<Renderer> out) {
    for (int i = 0; i < METADATA_RENDERER_COUNT; i++) {
      out.add(new MetadataRenderer(output, outputLooper, FongmiMetadataDecoderFactory.DEFAULT));
    }
  }
}
