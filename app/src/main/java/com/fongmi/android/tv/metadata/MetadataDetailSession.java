package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

/** 统一入口：包装 provider.detail 调用与 onResult/onEnhanced/onEnhancementFinished 回调转发，含同步异常转发。 */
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
    private volatile boolean resultDelivered;

    private MetadataDetailSession(Listener listener) {
        this.listener = listener;
    }

    static void start(MetadataProvider provider, VodQuery query, String externalId, RequestScheduler.Priority priority, Listener listener) {
        MetadataDetailSession session = new MetadataDetailSession(listener);
        try {
            provider.detail(query, externalId, priority, session.callback());
        } catch (Exception e) {
            Log.w(TAG, "来源详情调用异常: " + provider.id() + " " + query.key, e);
            session.forwardFailure();
        }
    }

    private MetadataProvider.DetailCallback callback() {
        return new MetadataProvider.DetailCallback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata, boolean failed) {
                resultDelivered = true;
                listener.onResult(metadata, failed);
            }

            @Override
            public void onEnhanced(MediaMetadata enhanced) {
                listener.onEnhanced(enhanced);
            }

            @Override
            public void onEnhancementFinished() {
                listener.onEnhancementFinished();
            }
        };
    }

    private void forwardFailure() {
        if (resultDelivered) return;
        resultDelivered = true;
        listener.onResult(null, true);
    }
}
