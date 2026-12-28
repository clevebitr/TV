package com.fongmi.android.tv.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/** 异步增强合并纯逻辑：补空规则、字段来源标注与 IMDb 编号补入。 */
public class MediaMetadataAggregatorTest {

    @Test
    public void enhancementOnlyMergesImdbWhenMissingAndTagsSource() {
        MediaMetadata current = MediaMetadata.builder()
                .title("流浪地球")
                .provider("tmdb")
                .externalId("1")
                .build();
        MediaMetadata enhanced = MediaMetadata.builder()
                .provider("douban")
                .externalId("2")
                .imdbId("tt1234567")
                .build();

        MediaMetadata merged = MediaMetadataAggregator.applyEnhancementOnly(current, enhanced, "douban");

        assertEquals("tt1234567", merged.getImdbId());
        assertEquals("douban", merged.getFieldSources().get(MediaMetadata.FIELD_IMDB_ID));
    }

    @Test
    public void enhancementOnlyKeepsExistingImdb() {
        MediaMetadata current = MediaMetadata.builder()
                .title("流浪地球")
                .provider("tmdb")
                .externalId("1")
                .imdbId("tt0000001")
                .build();
        MediaMetadata enhanced = MediaMetadata.builder()
                .provider("douban")
                .externalId("2")
                .imdbId("tt1234567")
                .build();

        MediaMetadata merged = MediaMetadataAggregator.applyEnhancementOnly(current, enhanced, "douban");

        assertSame(current, merged);
        assertEquals("tt0000001", merged.getImdbId());
    }
}
