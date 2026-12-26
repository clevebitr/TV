package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

/** 分集资料：集号、集标题与剧照地址，来自季级详情接口。 */
public final class EpisodeInfo {

    private final int number;
    private final String title;
    @Nullable
    private final String stillUrl;
    private final String airDate;

    public EpisodeInfo(int number, @Nullable String title, @Nullable String stillUrl, @Nullable String airDate) {
        this.number = number;
        this.title = title == null ? "" : title.trim();
        String still = stillUrl == null ? "" : stillUrl.trim();
        this.stillUrl = still.isEmpty() ? null : still;
        this.airDate = airDate == null ? "" : airDate.trim();
    }

    public int getNumber() {
        return number;
    }

    public String getTitle() {
        return title;
    }

    @Nullable
    public String getStillUrl() {
        return stillUrl;
    }

    public String getAirDate() {
        return airDate;
    }
}
