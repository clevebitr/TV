package com.fongmi.android.tv.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.Collections;

public class MetadataCandidateEvaluatorTest {

    private static VodQuery query(String title, String mediaType, boolean typeKnown, int year, int season, boolean anime, String imdbId) throws Exception {
        return query(title, "", mediaType, typeKnown, year, season, anime, imdbId);
    }

    private static VodQuery query(String title, String typeName, String mediaType, boolean typeKnown, int year, int season, boolean anime, String imdbId) throws Exception {
        Constructor<VodQuery> constructor = VodQuery.class.getDeclaredConstructor(
                String.class, String.class, String.class, int.class, String.class, boolean.class,
                int.class, String.class, boolean.class, String.class, String.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance(title, typeName, "", year, mediaType, anime, season, "", false, imdbId == null ? "" : imdbId, "", typeKnown);
    }

    private static MetadataCandidate candidate(String id, String title, int titleSeason, int year, String mediaType, double score, double similarity) {
        MetadataCandidate candidate = new MetadataCandidate();
        candidate.provider = "tmdb";
        candidate.externalId = id;
        candidate.title = title;
        candidate.mediaType = mediaType;
        candidate.year = year;
        candidate.season = 1;
        candidate.titleSeason = titleSeason;
        candidate.area = "";
        candidate.score = score;
        candidate.titleSimilarity = similarity;
        return candidate;
    }

    @Test
    public void seasonConflictIsRejectedWhileUnknownSeasonIsAllowed() throws Exception {
        VodQuery query = query("庆余年 第二季", "tv", true, 2024, 2, false, "");
        MetadataCandidate conflict = candidate("1", "庆余年", 3, 2024, "tv", 100, 1.0);
        MetadataCandidate unknown = candidate("2", "庆余年", 0, 2024, "tv", 100, 1.0);
        MetadataCandidate match = candidate("3", "庆余年 第二季", 2, 2024, "tv", 110, 1.0);

        assertFalse(MetadataCandidateEvaluator.isCandidateAdmissible(query, conflict));
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, unknown));
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, match));
    }

    @Test
    public void yearBeyondToleranceIsRejected() throws Exception {
        VodQuery query = query("流浪地球", "movie", true, 2019, 0, false, "");
        MetadataCandidate far = candidate("1", "流浪地球", 0, 2000, "movie", 100, 1.0);
        MetadataCandidate close = candidate("2", "流浪地球", 0, 2020, "movie", 100, 1.0);

        assertFalse(MetadataCandidateEvaluator.isCandidateAdmissible(query, far));
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, close));
    }

    @Test
    public void animeAllowsTwoYearTolerance() throws Exception {
        VodQuery query = query("进击的巨人", "tv", true, 2013, 0, true, "");
        MetadataCandidate candidate = candidate("1", "进击的巨人", 0, 2015, "tv", 100, 1.0);
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate));
    }

    @Test
    public void typeConflictIsRejectedWhenQueryTypeKnown() throws Exception {
        VodQuery query = query("三体", "tv", true, 2023, 0, false, "");
        MetadataCandidate movie = candidate("1", "三体", 0, 2023, "movie", 100, 1.0);
        assertFalse(MetadataCandidateEvaluator.isCandidateAdmissible(query, movie));
    }

    @Test
    public void manualCandidateBypassesHardRules() throws Exception {
        VodQuery query = query("三体", "tv", true, 2023, 1, false, "");
        MetadataCandidate candidate = candidate("1", "三体", 5, 1990, "movie", 0, 0);
        candidate.manual = true;
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate));
        assertEquals(MatchConfidence.HIGH, MetadataCandidateEvaluator.evaluateConfidence(query, candidate, 0, false));
    }

    @Test
    public void ambiguousEqualScoreWithoutYearFailsClosed() throws Exception {
        VodQuery query = query("同名作品", "movie", false, 0, 0, false, "");
        MetadataCandidate first = candidate("1", "同名作品", 0, 0, "movie", 100, 1.0);
        MetadataCandidate second = candidate("2", "同名作品", 0, 0, "movie", 100, 1.0);

        assertNull(MetadataCandidateEvaluator.pickChain(query, Arrays.asList(first, second)));
    }

    @Test
    public void corroboratedSingleMatchIsHighConfidence() throws Exception {
        VodQuery query = query("流浪地球", "movie", true, 2019, 0, false, "");
        // 分数未过 92 且相似度不足 0.95，只能靠年份一致佐证拿到 HIGH
        MetadataCandidate candidate = candidate("1", "流浪地球", 0, 2019, "movie", 85, 0.86);
        MetadataCandidate withoutYear = candidate("2", "流浪地球", 0, 0, "movie", 85, 0.86);

        assertEquals(MatchConfidence.HIGH, MetadataCandidateEvaluator.confidenceForDisplay(query, candidate));
        assertEquals(MatchConfidence.MEDIUM, MetadataCandidateEvaluator.confidenceForDisplay(query, withoutYear));
    }

    @Test
    public void titleSeasonIsParsedFromCandidateTitle() {
        assertEquals(2, MetadataCandidate.titleSeasonOf("庆余年 第二季", ""));
        assertEquals(3, MetadataCandidate.titleSeasonOf("Show", "Show Season 3"));
        assertEquals(0, MetadataCandidate.titleSeasonOf("流浪地球", ""));
    }

    @Test
    public void varietyAllowsTwoYearTolerance() throws Exception {
        VodQuery query = query("奔跑吧", "综艺", "tv", true, 2020, 0, false, "");
        MetadataCandidate candidate = candidate("1", "奔跑吧", 0, 2022, "tv", 100, 1.0);
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate));
    }

    @Test
    public void imdbMatchBypassesYearAndTypeConflict() throws Exception {
        VodQuery query = query("某片", "tv", true, 2023, 1, false, "tt1234567");
        MetadataCandidate candidate = candidate("1", "某片", 4, 1990, "movie", 30, 0.5);
        candidate.imdbId = "tt1234567";
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate));
        assertTrue(MetadataCandidateEvaluator.isStrictCandidateValid(query, candidate));
    }

    @Test
    public void weakQueryAllowsCrossTypeCandidates() throws Exception {
        VodQuery query = query("三体", "movie", false, 2023, 0, false, "");
        MetadataCandidate tv = candidate("1", "三体", 0, 2023, "tv", 100, 1.0);
        assertTrue(MetadataCandidateEvaluator.isCandidateAdmissible(query, tv));
    }

    @Test
    public void manualItemBindingBypassesTypeConflict() throws Exception {
        VodQuery query = query("三体", "tv", true, 2023, 0, false, "");
        MetadataCandidate binding = candidate("1", "三体", 0, 2023, "movie", 0, 0);
        binding.manual = true;
        assertTrue(MetadataCandidateEvaluator.acceptItemBinding(query, binding));
    }

    @Test
    public void detailYearValidationUsesSameTolerance() throws Exception {
        VodQuery anime = query("进击的巨人", "tv", true, 2013, 0, true, "");
        VodQuery movie = query("流浪地球", "movie", true, 2019, 0, false, "");
        assertTrue(MetadataCandidateEvaluator.isYearValueCompatible(anime, 2015));
        assertFalse(MetadataCandidateEvaluator.isYearValueCompatible(movie, 2015));
    }

    @Test
    public void panelDisplayMarksHardConstraintViolationLow() throws Exception {
        VodQuery query = query("庆余年 第二季", "tv", true, 2024, 2, false, "");
        MetadataCandidate conflict = candidate("1", "庆余年 第三季", 3, 2024, "tv", 100, 1.0);
        assertEquals(MatchConfidence.LOW, MetadataCandidateEvaluator.confidenceForDisplay(query, conflict));
    }

    @Test
    public void weakerSingleMatchIsMediumConfidence() throws Exception {
        VodQuery query = query("某部不太知名的电影", "movie", false, 0, 0, false, "");
        MetadataCandidate candidate = candidate("1", "某部不太知名的电影", 0, 0, "movie", 70, 0.7);

        MetadataCandidate picked = MetadataCandidateEvaluator.pickChain(query, Collections.singletonList(candidate));
        assertNotNull(picked);
        assertEquals(MatchConfidence.MEDIUM, picked.confidence);
    }

    @Test
    public void strictValidityChecksSeasonAndType() throws Exception {
        VodQuery query = query("庆余年 第二季", "tv", true, 2024, 2, false, "");
        MetadataCandidate wrongSeason = candidate("1", "庆余年 第三季", 3, 2024, "tv", 100, 1.0);
        MetadataCandidate wrongType = candidate("2", "庆余年 第二季", 2, 2024, "movie", 100, 1.0);
        MetadataCandidate valid = candidate("3", "庆余年 第二季", 2, 2024, "tv", 100, 1.0);

        assertFalse(MetadataCandidateEvaluator.isStrictCandidateValid(query, wrongSeason));
        assertFalse(MetadataCandidateEvaluator.isStrictCandidateValid(query, wrongType));
        assertTrue(MetadataCandidateEvaluator.isStrictCandidateValid(query, valid));
    }
}
