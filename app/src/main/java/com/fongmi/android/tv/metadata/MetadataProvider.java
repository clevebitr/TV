package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

interface MetadataProvider {

    String id();

    /** 来源显示名，供候选选择面板与重试面板区分来源。 */
    String sourceName();

    String attribution();

    boolean isAvailable();

    /** 该来源真实支持的能力集合；默认无能力，由各 Provider 显式声明。 */
    default Set<MetadataCapability> capabilities() {
        return EnumSet.noneOf(MetadataCapability.class);
    }

    /** 来源需要用户配置 API Key 才可用，供来源面板区分「未配置 Key」与「已关闭」。 */
    default boolean requiresKey() {
        return false;
    }

    /** 需要 Key 的来源是否已填写 Key。 */
    default boolean hasKey() {
        return true;
    }

    /** 该来源是否能返回用户短评，聚合只向具备短评能力的来源补评价。 */
    default boolean providesReviews() {
        return capabilities().contains(MetadataCapability.REVIEWS);
    }

    /** 该来源的详情是否会先回调基础结果，再异步回调增强资料；聚合等场景据此等待增强完成。 */
    default boolean hasAsyncEnhancement() {
        return capabilities().contains(MetadataCapability.ASYNC_ENHANCEMENT);
    }

    /** 搜索候选条目，由调用方按分数挑选与过滤。 */
    void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback);

    void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback);

    interface CandidatesCallback {
        void onResult(List<MetadataCandidate> candidates, boolean failed);
    }

    interface DetailCallback {
        void onResult(@Nullable MediaMetadata metadata, boolean failed);

        /** 基础详情返回后异步到达的增强资料（短评、演职员、剧照等）；默认忽略以兼容旧 Provider。 */
        default void onEnhanced(MediaMetadata metadata) {
        }

        /** 异步增强资料全部请求结束（成功或失败）；未声明 ASYNC_ENHANCEMENT 的来源无需调用。 */
        default void onEnhancementFinished() {
        }
    }
}
