package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import com.fongmi.android.tv.log.AppLog;

/** 单次任务内共享的别名解析 single-flight：成功、空结果或失败结果都只解析一次。 */
final class AliasResolver {

    private static final String TAG = "AliasResolver";

    private final String keyword;
    private final int year;
    private final String mediaType;
    private final List<TitleDictionary.Callback> waiters = new ArrayList<>();
    private String result;
    private boolean started;
    private boolean finished;

    AliasResolver(String keyword, int year, @Nullable String mediaType) {
        this.keyword = keyword == null ? "" : keyword;
        this.year = Math.max(0, year);
        this.mediaType = mediaType == null ? "" : mediaType;
    }

    void resolve(RequestScheduler.Priority priority, TitleDictionary.Callback callback) {
        String value;
        boolean completed;
        boolean starter = false;
        synchronized (this) {
            completed = finished;
            value = result;
            if (!completed) {
                waiters.add(callback);
                if (!started) {
                    started = true;
                    starter = true;
                }
            }
        }
        if (completed) {
            callback.onResult(value);
            return;
        }
        if (!starter) return;
        try {
            TitleDictionary.resolveAlias(keyword, year, mediaType, priority, alias -> finish(alias == null ? "" : alias.trim()));
        } catch (Exception e) {
            AppLog.w(TAG, "发起译名解析异常: " + keyword, e);
            finish("");
        }
    }

    private void finish(String value) {
        List<TitleDictionary.Callback> pending;
        synchronized (this) {
            if (finished) return;
            finished = true;
            result = value == null ? "" : value;
            pending = new ArrayList<>(waiters);
            waiters.clear();
        }
        for (TitleDictionary.Callback waiter : pending) {
            try {
                waiter.onResult(result);
            } catch (Exception e) {
                AppLog.w(TAG, "译名回调执行异常: " + keyword, e);
            }
        }
    }
}
