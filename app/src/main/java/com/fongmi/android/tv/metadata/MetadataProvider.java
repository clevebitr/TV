package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.List;

interface MetadataProvider {

    String id();

    /** 来源显示名，供候选选择面板区分来源。 */
    String sourceName();

    String attribution();

    boolean isAvailable();

    /** 该来源是否能返回用户短评，聚合只向具备短评的来源补评价。 */
    default boolean providesReviews() {
        return false;
    }

    /** 搜索候选条目，由调用方按分数挑选与过滤。 */
    void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback);

    void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback);

    interface CandidatesCallback {
        void onResult(List<MetadataCandidate> candidates, boolean failed);
    }

    interface DetailCallback {
        void onResult(@Nullable MediaMetadata metadata, boolean failed);
    }
}
