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

/**
 * MIME type and codec constants added by the FongMi Media3 fork that are absent from the official
 * Media3 1.11.1 {@code MimeTypes} class.
 *
 * <p>Values are kept identical to the fork's constants so that vendored extractors keep their
 * original format signalling. Constants that already exist in official {@code MimeTypes} (for
 * example {@code AUDIO_DSD}, {@code AUDIO_DTS_HD} or {@code AUDIO_DTS}) are intentionally not
 * duplicated here.
 */
public final class FongmiMimeTypes {

  private FongmiMimeTypes() {}

  public static final String VIDEO_MMT_TLV = "video/mmt-tlv";
  public static final String VIDEO_WMV = "video/x-ms-wmv";
  public static final String VIDEO_WMV1 = "video/x-ms-wmv1";
  public static final String VIDEO_WMV2 = "video/x-ms-wmv2";
  public static final String VIDEO_RV10 = "video/x-rv10";
  public static final String VIDEO_RV20 = "video/x-rv20";
  public static final String VIDEO_RV30 = "video/x-rv30";
  public static final String VIDEO_RV40 = "video/x-rv40";

  public static final String AUDIO_MP4_ALS = "audio/x-mp4-als";
  public static final String AUDIO_WMA1 = "audio/x-ms-wmav1";
  public static final String AUDIO_WMA2 = "audio/x-ms-wmav2";
  public static final String AUDIO_WMA_PRO = "audio/x-ms-wmapro";
  public static final String AUDIO_WMA_LOSSLESS = "audio/x-ms-wmalossless";
  public static final String AUDIO_WMA_VOICE = "audio/x-ms-wmavoice";
  public static final String AUDIO_COOK = "audio/cook";
  public static final String AUDIO_ATRAC3 = "audio/atrac3";
  public static final String AUDIO_ATRAC3P = "audio/atrac3p";
  public static final String AUDIO_SIPR = "audio/x-sipr";
  public static final String AUDIO_RALF = "audio/x-ralf";
  public static final String AUDIO_DTS_HD_MA = "audio/vnd.dts.hd;profile=dtsma";
  public static final String AUDIO_MEDIA3_DTS_HD_MA_CORELESS =
      "audio/x-exoplayer-dtsma-coreless";
  public static final String AUDIO_DSD_LSBF_PLANAR = "audio/vnd.dsd-lsbf-planar";
  public static final String AUDIO_DSD_MSBF_PLANAR = "audio/vnd.dsd-msbf-planar";
  public static final String AUDIO_DST = "audio/vnd.dst";

  public static final String APPLICATION_RM = "application/vnd.rn-realmedia";
  public static final String APPLICATION_MMT_DATA = "application/x-mmt-data";

  public static final String CODEC_DTS_HD_MA_X = "dtsma-x";
  public static final String CODEC_DTS_HD_MA_X_IMAX = "dtsma-x-imax";
}
