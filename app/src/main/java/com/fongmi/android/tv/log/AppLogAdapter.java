package com.fongmi.android.tv.log;

import com.orhanobut.logger.LogAdapter;

/** 把 orhanobut Logger 的输出同时接入应用自采日志存储。 */
public final class AppLogAdapter implements LogAdapter {

    @Override
    public boolean isLoggable(int priority, String tag) {
        return LogStore.isRecordingActive();
    }

    @Override
    public void log(int priority, String tag, String message) {
        if (LogStore.isRecordingActive()) LogStore.get().append(AppLog.levelOf(priority), tag, message);
    }
}
