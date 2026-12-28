package com.fongmi.android.tv.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 缓存模型直接由 Gson 读写：校验字段名往返、旧缓存缺省字段与嵌套模型兼容。 */
public class MediaMetadataCodecTest {

    private final Gson gson = new Gson();

    @Test
    public void detailRoundTripsThroughBuilderWithNestedModelsAndConfidence() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(MediaMetadata.FIELD_TITLE, "tmdb");
        sources.put(MediaMetadata.FIELD_COMMENTS, "douban");
        MediaMetadata metadata = MediaMetadata.builder()
                .title("流浪地球")
                .originalTitle("The Wandering Earth")
                .overview("简介")
                .posterUrl("/poster.jpg")
                .backdropUrl("/backdrop.jpg")
                .year("2019")
                .area("中国大陆")
                .genres(Collections.singletonList("科幻"))
                .directors(Collections.singletonList("郭帆"))
                .writers(Collections.singletonList("龚格尔"))
                .productionCompanies(Collections.singletonList("中影"))
                .cast(Collections.singletonList(new CastMember("吴京", "Wu Jing", "刘培强", "/avatar.jpg")))
                .comments(Collections.singletonList(new MediaComment("影迷", "好看", 4.5, "2024-01-01", 12)))
                .episodes(Collections.singletonList(new EpisodeInfo(1, "第一集", "/still.jpg", "2024-01-01")))
                .season(1)
                .rating(8.9)
                .ratingCount(1000)
                .ratingSource("TMDB")
                .contentRating("PG")
                .runtimeMinutes(125)
                .provider("tmdb")
                .externalId("123")
                .imdbId("tt1234567")
                .attribution("TMDB")
                .fetchedAt(1700000000000L)
                .fieldSources(sources)
                .matchConfidence(MatchConfidence.MEDIUM)
                .build();

        String json = gson.toJson(metadata);
        MediaMetadata restored = gson.fromJson(json, MediaMetadata.Builder.class).build();

        assertEquals("流浪地球", restored.getTitle());
        assertEquals("The Wandering Earth", restored.getOriginalTitle());
        assertEquals("简介", restored.getOverview());
        assertEquals("/poster.jpg", restored.getPosterUrl());
        assertEquals("/backdrop.jpg", restored.getBackdropUrl());
        assertEquals("2019", restored.getYear());
        assertEquals("中国大陆", restored.getArea());
        assertEquals(Collections.singletonList("科幻"), restored.getGenres());
        assertEquals(Collections.singletonList("郭帆"), restored.getDirectors());
        assertEquals(Collections.singletonList("龚格尔"), restored.getWriters());
        assertEquals(Collections.singletonList("中影"), restored.getProductionCompanies());
        assertEquals(1, restored.getCast().size());
        assertEquals("吴京", restored.getCast().get(0).getName());
        assertEquals("Wu Jing", restored.getCast().get(0).getOriginalName());
        assertEquals(1, restored.getComments().size());
        assertEquals(4.5, restored.getComments().get(0).getRating(), 0.0001);
        assertEquals(1, restored.getEpisodes().size());
        assertEquals("/still.jpg", restored.getEpisodes().get(0).getStillUrl());
        assertEquals(1, restored.getSeason());
        assertEquals(8.9, restored.getRating(), 0.0001);
        assertEquals(1000, restored.getRatingCount());
        assertEquals("TMDB", restored.getRatingSource());
        assertEquals("PG", restored.getContentRating());
        assertEquals(125, restored.getRuntimeMinutes());
        assertEquals("tmdb", restored.getProvider());
        assertEquals("123", restored.getExternalId());
        assertEquals("tt1234567", restored.getImdbId());
        assertEquals("TMDB", restored.getAttribution());
        assertEquals(1700000000000L, restored.getFetchedAt());
        assertEquals(sources, restored.getFieldSources());
        assertEquals(MatchConfidence.MEDIUM, restored.getMatchConfidence());
    }

    @Test
    public void legacyDetailJsonMissingNewFieldsFallsBackToDefaults() {
        MediaMetadata restored = gson.fromJson("{\"title\":\"旧缓存\",\"provider\":\"tmdb\",\"externalId\":\"9\"}", MediaMetadata.Builder.class).build();

        assertEquals("旧缓存", restored.getTitle());
        assertTrue(restored.getCast().isEmpty());
        assertTrue(restored.getFieldSources().isEmpty());
        assertEquals(MatchConfidence.HIGH, restored.getMatchConfidence());
    }

    @Test
    public void candidateRoundTripsAndLegacyFieldsNormalize() {
        MetadataCandidate candidate = new MetadataCandidate();
        candidate.provider = "tmdb";
        candidate.externalId = "123";
        candidate.title = "流浪地球";
        candidate.mediaType = "movie";
        candidate.year = 2019;
        candidate.season = 1;
        candidate.titleSeason = 1;
        candidate.score = 92.5;
        candidate.titleSimilarity = 1.0;
        candidate.confidence = MatchConfidence.MEDIUM;
        candidate.searchDirection = "main";
        candidate.searchKeyword = "流浪地球";

        MetadataCandidate restored = MetadataCache.normalizeCandidate(gson.fromJson(gson.toJson(candidate), MetadataCandidate.class));
        assertNotNull(restored);
        assertEquals("tmdb", restored.provider);
        assertEquals("123", restored.externalId);
        assertEquals(2019, restored.year);
        assertEquals(1, restored.titleSeason);
        assertEquals(92.5, restored.score, 0.0001);
        assertEquals(MatchConfidence.MEDIUM, restored.confidence);
        assertEquals("main", restored.searchDirection);

        MetadataCandidate legacy = MetadataCache.normalizeCandidate(gson.fromJson("{\"provider\":\"douban\",\"externalId\":\"42\",\"title\":\"旧候选\"}", MetadataCandidate.class));
        assertNotNull(legacy);
        assertEquals("", legacy.originalTitle);
        assertEquals("", legacy.searchKeyword);
        assertEquals(0, legacy.titleSeason);
        assertEquals(MatchConfidence.HIGH, legacy.confidence);

        assertNull(MetadataCache.normalizeCandidate(gson.fromJson("{\"provider\":\"douban\"}", MetadataCandidate.class)));
    }

    @Test
    public void scrapeConfigRoundTripsDirectly() {
        ScrapeConfig config = new ScrapeConfig(Arrays.asList("tmdb", "douban", "tmdb"), true);
        ScrapeConfig restored = gson.fromJson(gson.toJson(config), ScrapeConfig.class);
        restored.setSecondaryOrder(restored.getSecondaryOrder());

        assertEquals(Arrays.asList("tmdb", "douban"), restored.getSecondaryOrder());
        assertTrue(restored.isOverrideExisting());
    }
}
