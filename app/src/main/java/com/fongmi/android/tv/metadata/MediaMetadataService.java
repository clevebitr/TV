package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Vod;
import com.github.catvod.utils.Task;

import java.util.List;

/** 影视资料补全公开入口：编排、能力选择、缓存与生命周期统一委托给 MetadataEnrichmentOrchestrator。 */
public final class MediaMetadataService {

    public interface Callback {
        void onResult(@Nullable MediaMetadata metadata);

        /** 主源详情返回后即将向其它源补齐缺失字段时回调。 */
        default void onSupplementing() {
        }

        /** 多源补齐阶段结束（可能带来也可能未带来新结果）。 */
        default void onSupplementFinished() {
        }

        /** 主源全部失败、关键字段补全失败或指定源重试失败时回调失败的来源名；已展示的旧资料保持不变。 */
        default void onFailed(List<String> sources) {
        }

        /** 本次任务（含异步增强与剧照回退）全部结束，UI 据此收起加载占位或隐藏空分区。 */
        default void onComplete() {
        }
    }

    public interface CandidatesCallback {
        /** 每个数据源返回后都会回调一次累计结果，供 UI 增量渲染。 */
        void onResult(List<MediaCandidate> candidates);

        /** 每次源返回后回调当前请求失败的来源名，便于区分「没搜到」与「请求失败」。 */
        default void onFailedSources(List<String> sources) {
        }

        /** 全部数据源都已返回（含失败）后回调一次。 */
        default void onComplete() {
        }
    }

    public interface ScrapeStateCallback {
        /** 异步读取完成后在主线程回调当前条目刮削快照；查询无效时为 null。 */
        void onResult(@Nullable ScrapeState state);
    }

    private static final MediaMetadataService INSTANCE = new MediaMetadataService();

    private final MetadataEnrichmentOrchestrator orchestrator = new MetadataEnrichmentOrchestrator();

    private MediaMetadataService() {
    }

    public static MediaMetadataService get() {
        return INSTANCE;
    }

    public void load(Vod vod, Callback callback) {
        orchestrator.load(vod, callback, null, RequestScheduler.Priority.CURRENT);
    }

    /** 可选重载：为回调绑定 tag，便于页面销毁时通过 cancel(tag) 释放。 */
    public void load(Vod vod, Callback callback, Object tag) {
        orchestrator.load(vod, callback, tag, RequestScheduler.Priority.CURRENT);
    }

    /** 手动刷新：优先重拉当前主源详情并重新聚合补位，不换源；已手动锁定的条目只重拉详情。 */
    public void refresh(Vod vod, Callback callback) {
        orchestrator.refresh(vod, callback, null);
    }

    /** 带会话标签的手动刷新：页面销毁时可通过 cancel(tag) 取消在途详情与聚合。 */
    public void refresh(Vod vod, Callback callback, Object tag) {
        orchestrator.refresh(vod, callback, tag);
    }

    /** 汇总全部启用数据源的候选条目，供手动选择面板使用。 */
    public void candidates(Vod vod, CandidatesCallback callback) {
        candidates(vod, null, callback);
    }

    /** 用自定义关键词搜索候选条目；关键词为空时按条目自身标题搜索。 */
    public void candidates(Vod vod, String keyword, CandidatesCallback callback) {
        orchestrator.candidates(vod, keyword, callback, null);
    }

    /** 带会话标签的候选搜索：页面销毁时可通过 cancel(tag) 一并取消在途搜索。 */
    public void candidates(Vod vod, String keyword, CandidatesCallback callback, Object tag) {
        orchestrator.candidates(vod, keyword, callback, tag);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    public void select(Vod vod, MediaCandidate candidate, Callback callback) {
        orchestrator.select(vod, candidate, callback, null);
    }

    public void select(Vod vod, MediaCandidate candidate, Callback callback, Object tag) {
        orchestrator.select(vod, candidate, callback, tag);
    }

    /** 同步刮削面板状态：条目配置、来源角色与最近诊断、当前资料与字段缺口。 */
    public void scrapeState(Vod vod, ScrapeStateCallback callback) {
        orchestrator.scrapeState(vod, callback);
    }

    /** 将指定来源自动匹配最佳候选并锁定为主来源，拉取详情后按条目配置重新聚合；失败保留旧资料。 */
    public void setPrimarySource(Vod vod, String providerId, Callback callback) {
        orchestrator.setPrimarySource(vod, providerId, callback, null);
    }

    public void setPrimarySource(Vod vod, String providerId, Callback callback, Object tag) {
        orchestrator.setPrimarySource(vod, providerId, callback, tag);
    }

    /** 按步骤重试指定来源：主来源写回并更新锁定，候补来源按覆盖规则并入并写回主来源缓存。 */
    public void retryProvider(Vod vod, String providerId, ScrapeStep step, Callback callback) {
        orchestrator.retryProvider(vod, providerId, step, callback, null);
    }

    public void retryProvider(Vod vod, String providerId, ScrapeStep step, Callback callback, Object tag) {
        orchestrator.retryProvider(vod, providerId, step, callback, tag);
    }

    /** 保留当前主来源与详情，按最新条目配置重新聚合候补来源字段。 */
    public void reaggregate(Vod vod, Callback callback) {
        orchestrator.reaggregate(vod, callback, null);
    }

    public void reaggregate(Vod vod, Callback callback, Object tag) {
        orchestrator.reaggregate(vod, callback, tag);
    }

    /** 保存条目级候补顺序与覆盖开关并回传当前缓存资料；不主动发网络请求。 */
    public void saveScrapeConfig(Vod vod, ScrapeConfig config, Callback callback) {
        orchestrator.saveScrapeConfig(vod, config, callback, null);
    }

    public void saveScrapeConfig(Vod vod, ScrapeConfig config, Callback callback, Object tag) {
        orchestrator.saveScrapeConfig(vod, config, callback, tag);
    }

    /** 清除条目锁定/配置/映射/搜索未命中与相关详情缓存，再按 AUTO 重新自动刮削。 */
    public void resetEntry(Vod vod, Callback callback) {
        orchestrator.resetEntry(vod, callback, null);
    }

    public void resetEntry(Vod vod, Callback callback, Object tag) {
        orchestrator.resetEntry(vod, callback, tag);
    }

    /** 预取：最低优先级。 */
    public void prefetch(Vod vod, Callback callback) {
        orchestrator.load(vod, callback, null, RequestScheduler.Priority.PREFETCH);
    }

    /** 可选重载：为预取回调绑定 tag，供海报墙等聚合页面销毁时统一取消。 */
    public void prefetch(Vod vod, Callback callback, Object tag) {
        orchestrator.load(vod, callback, tag, RequestScheduler.Priority.PREFETCH);
    }

    /** 只读本地缓存，不触发网络请求；供海报墙首屏直接展示已缓存封面与资料。 */
    @Nullable
    public MediaMetadata peekCached(Vod vod) {
        return orchestrator.peekCached(vod);
    }

    /** 判断条目近期是否已尝试过自动预取，供海报墙避免每次进入重复刮削未命中条目。 */
    public boolean hasRecentPrefetch(Vod vod) {
        return orchestrator.hasRecentPrefetch(vod);
    }

    /** 记录条目自动预取尝试；手动刷新与刮削不受该标记限制。 */
    public void markPrefetchAttempt(Vod vod) {
        orchestrator.markPrefetchAttempt(vod);
    }

    public void cancel(Object tag) {
        orchestrator.cancel(tag);
    }

    /** 来源显示名，供重试中的状态提示使用。 */
    public String sourceName(String providerId) {
        return orchestrator.sourceName(providerId);
    }

    /** 后台清空资料缓存并取消全部活动任务；可选回调在主线程执行，便于页面在清理后刷新。 */
    public void clearCache() {
        clearCache(null);
    }

    public void clearCache(@Nullable Runnable onComplete) {
        Task.execute(() -> {
            orchestrator.clearCache();
            if (onComplete != null) App.post(onComplete);
        });
    }

    /** 后台清理过期缓存与旧版本遗留键，冷启动调用，不阻塞主线程。 */
    public void pruneCache() {
        orchestrator.pruneCache();
    }
}
