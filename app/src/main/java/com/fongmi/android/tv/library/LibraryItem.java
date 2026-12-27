package com.fongmi.android.tv.library;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.ArrayList;
import java.util.List;

/** 影视库展示条目：观看记录提供追剧进度，资料缓存提供海报与影片信息。 */
public final class LibraryItem {

    private final History history;
    @Nullable
    private MediaMetadata metadata;

    public LibraryItem(History history) {
        this.history = history;
    }

    public History getHistory() {
        return history;
    }

    @Nullable
    public MediaMetadata getMetadata() {
        return metadata;
    }

    public void setMetadata(@Nullable MediaMetadata metadata) {
        this.metadata = metadata;
    }

    public String getKey() {
        return history.getKey();
    }

    public String getSiteKey() {
        return history.getSiteKey();
    }

    public String getVodId() {
        return history.getVodId();
    }

    public String getSiteName() {
        return empty(history.getSiteName());
    }

    public String getTitle() {
        String title = empty(history.getVodName());
        if (!title.isEmpty()) return title;
        return metadata == null ? "" : metadata.getTitle();
    }

    public String getOriginalTitle() {
        if (metadata == null) return "";
        String original = metadata.getOriginalTitle();
        return original.equalsIgnoreCase(getTitle()) ? "" : original;
    }

    public String getEpisode() {
        return cleanEpisode(history.getVodRemarks());
    }

    /** 过滤站点清晰度、语言与更新状态类备注，仅保留可展示的集名。 */
    public static String cleanEpisode(@Nullable String remark) {
        String value = empty(remark);
        if (value.isEmpty() || value.matches("\\d{4}")) return "";
        String upper = value.toUpperCase(java.util.Locale.ROOT);
        if (upper.matches("^(HD|BD|TC|TS|DVD|WEB|WEB-DL|WEBRIP|HDRIP|BLURAY|BLU-RAY|4K|1080P|720P|2160P|2160P\\.?|高清|超清|蓝光|正片|抢先版|枪版)$")) return "";
        if (value.contains("更新至") || value.contains("更新到") || value.matches("全\\d+集")) return "";
        if (upper.contains("HD") || upper.contains("BD") || upper.contains("1080P") || upper.contains("720P") || upper.contains("4K")) return "";
        if (value.contains("中字") || value.contains("国语") || value.contains("粤语") || value.contains("高清") || value.contains("超清")) return "";
        return value;
    }

    public String getHistoryPic() {
        return empty(history.getVodPic());
    }

    public String getPoster() {
        List<String> candidates = getPosterCandidates();
        return candidates.isEmpty() ? "" : candidates.get(0);
    }

    /** 按优先级返回候选海报，当前候选加载失败时由图片层依次回退。 */
    public List<String> getPosterCandidates() {
        String metadataPoster = metadata == null || metadata.getPosterUrl() == null ? "" : empty(metadata.getPosterUrl());
        String historyPic = getHistoryPic();
        String backdrop = metadata == null || metadata.getBackdropUrl() == null ? "" : empty(metadata.getBackdropUrl());
        List<String> result = new ArrayList<>(3);
        if (MediaMetadataSetting.isOverride()) {
            addCandidate(result, metadataPoster);
            addCandidate(result, historyPic);
            addCandidate(result, backdrop);
        } else {
            addCandidate(result, historyPic);
            addCandidate(result, metadataPoster);
            addCandidate(result, backdrop);
        }
        return result;
    }

    private static void addCandidate(List<String> result, String url) {
        if (url != null && !url.trim().isEmpty() && !result.contains(url.trim())) result.add(url.trim());
    }

    public String getBackdrop() {
        if (metadata != null && metadata.getBackdropUrl() != null) return metadata.getBackdropUrl();
        return getPoster();
    }

    public String getOverview() {
        return metadata == null ? "" : empty(metadata.getOverview());
    }

    public String getYear() {
        return metadata == null ? "" : empty(metadata.getYear());
    }

    public String getArea() {
        return metadata == null ? "" : empty(metadata.getArea());
    }

    public float getProgress() {
        long position = history.getPosition();
        long duration = history.getDuration();
        if (position <= 0 || duration <= 0 || position > duration) return 0f;
        return Math.min(1f, position / (float) duration);
    }

    public boolean hasProgress() {
        return getProgress() > 0f;
    }

    public long getCreateTime() {
        return history.getCreateTime();
    }

    /** 构造供资料层匹配查询的 Vod，保留历史记录中的标题、备注与站点信息。 */
    public Vod toVod() {
        Vod vod = new Vod();
        vod.setId(getVodId());
        vod.setName(getTitle());
        vod.setPic(getHistoryPic());
        // 查询语义使用历史原始备注，保留「更新至」「全 N 集」等剧集信号；展示集名仍由 getEpisode() 清洗
        vod.setRemarks(empty(history.getVodRemarks()));
        vod.setSite(VodConfig.get().getSite(getSiteKey()));
        return vod;
    }

    private static String first(String first, String second) {
        return first == null || first.isEmpty() ? empty(second) : first;
    }

    private static String empty(String value) {
        return value == null ? "" : value.trim();
    }
}
