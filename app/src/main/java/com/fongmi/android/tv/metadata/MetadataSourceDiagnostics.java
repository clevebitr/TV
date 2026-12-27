package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 来源诊断状态：按 queryKey 有界保存每个来源最近一次成功/失败/无结果状态、简明原因与时间。
 * 失败来源面板与编排器共享同一份持久状态，供后续刮削面板按条目读取每来源结果。
 */
final class MetadataSourceDiagnostics {

    /** 单来源最近一次诊断状态。 */
    enum State {
        UNKNOWN,
        OK,
        NO_RESULT,
        SEARCH_FAILED,
        DETAIL_FAILED,
        DISABLED,
        MISSING_KEY
    }

    /** 不可变诊断快照：状态、原因与更新时间。 */
    static final class Status {

        final State state;
        final String reason;
        final long updatedAt;

        Status(State state, String reason, long updatedAt) {
            this.state = state == null ? State.UNKNOWN : state;
            this.reason = reason == null ? "" : reason;
            this.updatedAt = updatedAt;
        }

        boolean isFailure() {
            return state == State.SEARCH_FAILED || state == State.DETAIL_FAILED || state == State.DISABLED || state == State.MISSING_KEY;
        }

        State getState() {
            return state;
        }

        String getReason() {
            return reason;
        }

        long getUpdatedAt() {
            return updatedAt;
        }
    }

    private static final int QUERY_LIMIT = 64;

    private final Object lock = new Object();
    private final Map<String, Map<String, Status>> byQuery = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Map<String, Status>> eldest) {
            return size() > QUERY_LIMIT;
        }
    };

    void recordSuccess(String queryKey, String providerId, String reason) {
        put(queryKey, providerId, State.OK, reason);
    }

    void recordNoResult(String queryKey, String providerId, String reason) {
        put(queryKey, providerId, State.NO_RESULT, reason);
    }

    void recordFailure(String queryKey, String providerId, State state, String reason) {
        State value = state == null || state == State.OK || state == State.NO_RESULT ? State.SEARCH_FAILED : state;
        put(queryKey, providerId, value, reason);
    }

    @Nullable
    Status getStatus(String queryKey, String providerId) {
        if (queryKey == null || queryKey.isEmpty() || providerId == null || providerId.isEmpty()) return null;
        synchronized (lock) {
            Map<String, Status> sources = byQuery.get(queryKey);
            return sources == null ? null : sources.get(providerId);
        }
    }

    /** 按 queryKey 读取每个来源的最近诊断快照，返回副本避免调用方持有内部状态。 */
    Map<String, Status> snapshot(String queryKey) {
        if (queryKey == null || queryKey.isEmpty()) return Collections.emptyMap();
        synchronized (lock) {
            Map<String, Status> sources = byQuery.get(queryKey);
            return sources == null ? Collections.emptyMap() : new LinkedHashMap<>(sources);
        }
    }

    /** 按 queryKey 读取指定来源最近诊断原因，无记录或原因为空时返回空串。 */
    String reasonOf(String queryKey, String providerId) {
        Status status = getStatus(queryKey, providerId);
        return status == null ? "" : status.reason;
    }

    /** 按 queryKey 读取指定来源最近诊断时间，无记录时返回 0。 */
    long updatedAtOf(String queryKey, String providerId) {
        Status status = getStatus(queryKey, providerId);
        return status == null ? 0L : status.updatedAt;
    }

    /** 当前条目失败来源集合，保持失败记录的先后顺序。 */
    Set<String> failedProviders(String queryKey) {
        if (queryKey == null || queryKey.isEmpty()) return Collections.emptySet();
        synchronized (lock) {
            Map<String, Status> sources = byQuery.get(queryKey);
            if (sources == null || sources.isEmpty()) return Collections.emptySet();
            Set<String> failed = new LinkedHashSet<>();
            for (Map.Entry<String, Status> entry : sources.entrySet()) {
                if (entry.getValue() != null && entry.getValue().isFailure()) failed.add(entry.getKey());
            }
            return failed;
        }
    }

    void clear(String queryKey) {
        if (queryKey == null || queryKey.isEmpty()) return;
        synchronized (lock) {
            byQuery.remove(queryKey);
        }
    }

    void clearAll() {
        synchronized (lock) {
            byQuery.clear();
        }
    }

    private void put(String queryKey, String providerId, State state, String reason) {
        if (queryKey == null || queryKey.isEmpty() || providerId == null || providerId.isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized (lock) {
            Map<String, Status> sources = byQuery.get(queryKey);
            if (sources == null) {
                sources = new LinkedHashMap<>();
                byQuery.put(queryKey, sources);
            }
            // 同一来源重复失败保持首次失败顺序，与旧 LinkedHashSet 的遍历顺序一致
            sources.put(providerId, new Status(state, reason, now));
        }
    }
}
