package com.fongmi.android.tv.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 刮削状态快照：按媒体类型计算字段缺口、演员缺口口径与已保存候补顺序。 */
public class ScrapeStateTest {

    private static VodQuery query(String title, String mediaType) throws Exception {
        Constructor<VodQuery> constructor = VodQuery.class.getDeclaredConstructor(
                String.class, String.class, String.class, int.class, String.class, boolean.class,
                int.class, String.class, boolean.class, String.class, String.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance(title, "", "", 2024, mediaType, false, 0, "", false, "", "", true);
    }

    @Test
    public void movieExcludesEpisodesAndUsesCastGapThreshold() throws Exception {
        MediaMetadata metadata = MediaMetadata.builder()
                .title("某电影")
                .provider("tmdb")
                .externalId("1")
                .cast(Arrays.asList(
                        new CastMember("演员甲", "", ""),
                        new CastMember("演员乙", "", "")))
                .build();

        ScrapeState state = new ScrapeState("tmdb", "TMDB", false, Collections.emptyList(), metadata,
                "movie", Arrays.asList("douban", "omdb"));

        assertFalse(state.getCriticalFields().contains(MediaMetadata.FIELD_EPISODES));
        assertFalse(state.getMissingFields().contains(MediaMetadata.FIELD_EPISODES));
        assertTrue(state.getMissingFields().contains(MediaMetadata.FIELD_CAST));
        assertEquals(Arrays.asList("douban", "omdb"), state.getSecondaryOrder());
        assertTrue(ScrapeState.criticalFields().contains(MediaMetadata.FIELD_EPISODES));
    }

    @Test
    public void tvIncludesEpisodesAndThreeCastMembersCountAsFilled() throws Exception {
        MediaMetadata metadata = MediaMetadata.builder()
                .title("某剧集")
                .provider("tmdb")
                .externalId("2")
                .cast(Arrays.asList(
                        new CastMember("演员甲", "", ""),
                        new CastMember("演员乙", "", ""),
                        new CastMember("演员丙", "", "")))
                .episodes(Collections.singletonList(new EpisodeInfo(1, "第一集", null, "")))
                .build();

        ScrapeState state = new ScrapeState("tmdb", "TMDB", false, Collections.emptyList(), metadata,
                "tv", null);

        assertTrue(state.getCriticalFields().contains(MediaMetadata.FIELD_EPISODES));
        assertFalse(state.getMissingFields().contains(MediaMetadata.FIELD_EPISODES));
        assertFalse(state.getMissingFields().contains(MediaMetadata.FIELD_CAST));
        assertNull(state.getSecondaryOrder());
    }

    @Test
    public void tvWithoutEpisodesReportsEpisodeGap() throws Exception {
        MediaMetadata metadata = MediaMetadata.builder()
                .title("短剧")
                .provider("tmdb")
                .externalId("3")
                .build();
        List<String> missing = new ScrapeState("tmdb", "TMDB", false, Collections.emptyList(), metadata,
                "tv", Collections.emptyList()).getMissingFields();

        assertTrue(missing.contains(MediaMetadata.FIELD_EPISODES));
    }
}
