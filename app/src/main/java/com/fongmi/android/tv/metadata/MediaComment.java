package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

/** 用户短评条目，正文为空时不应展示；星级为 1~5，缺失时为 null。 */
public final class MediaComment {

    private final String author;
    private final String content;
    @Nullable
    private final Double rating;
    private final String time;
    private final int votes;

    public MediaComment(@Nullable String author, @Nullable String content, @Nullable Double rating, @Nullable String time, int votes) {
        this.author = author == null ? "" : author.trim();
        this.content = content == null ? "" : content.trim();
        this.rating = rating;
        this.time = time == null ? "" : time.trim();
        this.votes = Math.max(0, votes);
    }

    public String getAuthor() {
        return author;
    }

    public String getContent() {
        return content;
    }

    @Nullable
    public Double getRating() {
        return rating;
    }

    public String getTime() {
        return time;
    }

    public int getVotes() {
        return votes;
    }
}
