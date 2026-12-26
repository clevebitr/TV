package com.fongmi.android.tv.playback.vod;

import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaMetadata;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.metadata.MediaIdentity;
import com.fongmi.android.tv.player.media.MediaItemFactory;


public final class VodPlaybackMedia {

    private static final String EPISODE_LABEL = "com.fongmi.android.tv.playback.vod.EPISODE_LABEL";
    private static final String REMARKS = "com.fongmi.android.tv.playback.vod.REMARKS";

    public static MediaMetadata metadata(History history, @Nullable Flag flag, Episode episode, @Nullable Result result) {
        String title = history.getVodName();
        if (result != null && !result.getList().isEmpty()) title = result.getVod().getName(title);
        String name = episode.getName();
        if (name.equals(title)) name = "";
        String remarks = result != null ? result.getVod().getRemarks() : "";
        MediaIdentity.of(title, name, remarks).prepare();
        MediaMetadata metadata = MediaItemFactory.buildMetadata(title, name, artwork(history, result));
        Bundle extras = new Bundle();
        if (flag != null && flag.getEpisodes().size() >= 2 && !name.isEmpty()) extras.putString(EPISODE_LABEL, name);
        extras.putString(REMARKS, remarks);
        return metadata.buildUpon().setExtras(extras).build();
    }

    /** 从播放元数据还原统一身份：集名优先取扩展字段，缺失时回退 artist。 */
    public static MediaIdentity identity(@Nullable MediaMetadata metadata) {
        String title = metadata == null || metadata.title == null ? "" : metadata.title.toString();
        String remarks = metadata == null || metadata.extras == null ? "" : metadata.extras.getString(REMARKS, "");
        return MediaIdentity.of(title, episodeLabel(metadata), remarks);
    }

    public static String episodeLabel(@Nullable MediaMetadata metadata) {
        if (metadata == null) return "";
        if (metadata.extras != null) {
            String label = metadata.extras.getString(EPISODE_LABEL, "");
            if (label != null && !label.isEmpty()) return label;
        }
        return metadata.artist == null ? "" : metadata.artist.toString();
    }

    static String artwork(History history, @Nullable Result result) {
        return result != null && result.hasArtwork() ? result.getArtwork() : history.getVodPic();
    }
}
