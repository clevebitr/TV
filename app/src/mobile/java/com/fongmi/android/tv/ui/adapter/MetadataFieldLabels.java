package com.fongmi.android.tv.ui.adapter;

import android.content.Context;

import androidx.annotation.StringRes;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.metadata.MediaMetadata;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 影视资料字段 key 到界面显示名的统一映射，字段缺口列表与来源贡献字段共用。 */
public final class MetadataFieldLabels {

    private static final List<String> KEY_FIELDS = Collections.unmodifiableList(Arrays.asList(
            MediaMetadata.FIELD_POSTER_URL,
            MediaMetadata.FIELD_BACKDROP_URL,
            MediaMetadata.FIELD_OVERVIEW,
            MediaMetadata.FIELD_YEAR,
            MediaMetadata.FIELD_AREA,
            MediaMetadata.FIELD_GENRES,
            MediaMetadata.FIELD_DIRECTORS,
            MediaMetadata.FIELD_WRITERS,
            MediaMetadata.FIELD_PRODUCTION_COMPANIES,
            MediaMetadata.FIELD_CAST,
            MediaMetadata.FIELD_RATING,
            MediaMetadata.FIELD_COMMENTS,
            MediaMetadata.FIELD_RUNTIME_MINUTES,
            MediaMetadata.FIELD_CONTENT_RATING,
            MediaMetadata.FIELD_EPISODES));

    private MetadataFieldLabels() {
    }

    /** 补全页展示的关键字段顺序，与 ScrapeState 的缺口口径一致。 */
    public static List<String> keyFields() {
        return KEY_FIELDS;
    }

    public static String name(Context context, String key) {
        int res = nameRes(key);
        if (res == 0) return key == null ? "" : key;
        return context.getString(res);
    }

    @StringRes
    public static int nameRes(String key) {
        if (key == null) return 0;
        switch (key) {
            case MediaMetadata.FIELD_TITLE:
                return R.string.metadata_field_title;
            case MediaMetadata.FIELD_ORIGINAL_TITLE:
                return R.string.metadata_field_original_title;
            case MediaMetadata.FIELD_OVERVIEW:
                return R.string.metadata_field_overview;
            case MediaMetadata.FIELD_POSTER_URL:
                return R.string.metadata_field_poster_url;
            case MediaMetadata.FIELD_BACKDROP_URL:
                return R.string.metadata_field_backdrop_url;
            case MediaMetadata.FIELD_YEAR:
                return R.string.metadata_field_year;
            case MediaMetadata.FIELD_AREA:
                return R.string.metadata_field_area;
            case MediaMetadata.FIELD_GENRES:
                return R.string.metadata_field_genres;
            case MediaMetadata.FIELD_DIRECTORS:
                return R.string.metadata_field_directors;
            case MediaMetadata.FIELD_WRITERS:
                return R.string.metadata_field_writers;
            case MediaMetadata.FIELD_PRODUCTION_COMPANIES:
                return R.string.metadata_field_production_companies;
            case MediaMetadata.FIELD_CAST:
                return R.string.metadata_field_cast;
            case MediaMetadata.FIELD_COMMENTS:
                return R.string.metadata_field_comments;
            case MediaMetadata.FIELD_RATING:
                return R.string.metadata_field_rating;
            case MediaMetadata.FIELD_RATING_COUNT:
                return R.string.metadata_field_rating_count;
            case MediaMetadata.FIELD_RATING_SOURCE:
                return R.string.metadata_field_rating_source;
            case MediaMetadata.FIELD_CONTENT_RATING:
                return R.string.metadata_field_content_rating;
            case MediaMetadata.FIELD_RUNTIME_MINUTES:
                return R.string.metadata_field_runtime_minutes;
            case MediaMetadata.FIELD_EPISODES:
                return R.string.metadata_field_episodes;
            case MediaMetadata.FIELD_IMDB_ID:
                return R.string.metadata_field_imdb_id;
            default:
                return 0;
        }
    }
}
