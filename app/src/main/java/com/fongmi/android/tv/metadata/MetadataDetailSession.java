package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.log.AppLog;
import com.github.catvod.utils.Task;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 详情请求会话：统一包装 provider.detail 的回调转发、结果单次投递与异步增强看门狗。
 * 每个会话只交付一次 onResult；声明等待异步增强且基础结果成功时，onEnhancementFinished 也只回调一次。
 */
final class MetadataDetailSession {

    /** 调用方只需实现自己的缓存、合并与收尾逻辑；增强回调默认忽略。 */
    interface Listener {
        void onResult(@Nullable MediaMetadata metadata, boolean failed);

        default void onEnhanced(MediaMetadata enhanced) {
        }

        default void onEnhancementFinished() {
        }
    }

    private static final String TAG = "MetadataDetailSession";

    private final Listener listener;
    private final boolean awaitEnhancement;
    private final long enhancementTimeoutMs;
    private final AtomicBoolean resultDelivered = new AtomicBoolean();
    private final AtomicBoolean providerFinished = new AtomicBoolean();
    private final AtomicBoolean enhancementNotified = new AtomicBoolean();
    private final AtomicReference<ScheduledFuture<?>> watchdog = new AtomicReference<>();

    private MetadataDetailSession(Listener listener, boolean awaitEnhancement, long enhancementTimeoutMs) {
        this.listener = listener;
        this.awaitEnhancement = awaitEnhancement;
        this.enhancementTimeoutMs = enhancementTimeoutMs;
    }

    static void start(MetadataProvider provider, VodQuery query, String externalId, RequestScheduler.Priority priority, boolean awaitEnhancement, long enhancementTimeoutMs, Listener listener) {
        MetadataDetailSession session = new MetadataDetailSession(listener, awaitEnhancement, enhancementTimeoutMs);
        try {
            provider.detail(query, externalId, priority, session.callback());
        } catch (Exception e) {
            AppLog.w(TAG, "来源详情调用异常: " + provider.id() + " " + query.key, e);
            session.fail();
        }
    }

    private MetadataProvider.DetailCallback callback() {
        return new MetadataProvider.DetailCallback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata, boolean failed) {
                if (!resultDelivered.compareAndSet(false, true)) return;
                try {
                    listener.onResult(metadata, failed);
                } catch (Exception e) {
                    AppLog.w(TAG, "详情结果回调异常", e);
                }
                afterResult(metadata, failed);
            }

            @Override
            public void onEnhanced(MediaMetadata enhanced) {
                if (enhanced == null || enhancementNotified.get()) return;
                try {
                    listener.onEnhanced(enhanced);
                } catch (Exception e) {
                    AppLog.w(TAG, "详情增强回调异常", e);
                }
            }

            @Override
            public void onEnhancementFinished() {
                providerFinished.set(true);
                if (resultDelivered.get()) notifyEnhancementFinished();
            }
        };
    }

    /** 基础结果成功且需要等待增强时启动看门狗；来源漏回调或提前结束都在此收口。 */
    private void afterResult(@Nullable MediaMetadata metadata, boolean failed) {
        if (!awaitEnhancement || metadata == null || failed) return;
        if (providerFinished.get()) {
            notifyEnhancementFinished();
            return;
        }
        long timeout = enhancementTimeoutMs > 0 ? enhancementTimeoutMs : MetadataEnrichmentPolicy.ENHANCEMENT_TIMEOUT_MS;
        try {
            watchdog.set(Task.scheduler().schedule(this::notifyEnhancementFinished, timeout, TimeUnit.MILLISECONDS));
        } catch (Exception e) {
            AppLog.w(TAG, "安排增强看门狗失败", e);
            notifyEnhancementFinished();
        }
    }

    private void notifyEnhancementFinished() {
        if (!enhancementNotified.compareAndSet(false, true)) return;
        ScheduledFuture<?> future = watchdog.getAndSet(null);
        if (future != null) future.cancel(false);
        try {
            listener.onEnhancementFinished();
        } catch (Exception e) {
            AppLog.w(TAG, "增强结束回调异常", e);
        }
    }

    private void fail() {
        if (!resultDelivered.compareAndSet(false, true)) return;
        try {
            listener.onResult(null, true);
        } catch (Exception e) {
            AppLog.w(TAG, "详情失败回调异常", e);
        }
    }
}
