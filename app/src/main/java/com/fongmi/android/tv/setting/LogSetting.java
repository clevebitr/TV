package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/** 应用日志本地记录开关，默认关闭；关闭时仅保留 logcat 输出。 */
public class LogSetting {

    public static boolean isRecordEnabled() {
        return Prefers.getBoolean("log_record", false);
    }

    public static void putRecordEnabled(boolean enabled) {
        Prefers.put("log_record", enabled);
    }
}
