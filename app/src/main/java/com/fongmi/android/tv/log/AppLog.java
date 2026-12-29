package com.fongmi.android.tv.log;

/**
 * 应用日志统一入口：始终保留 logcat 输出，并在本地记录开关开启时写入应用自采日志缓冲。
 *
 * <p>业务代码通过本类而非 {@code android.util.Log} 记录日志，才能被原生日志查看器采集与导出。
 */
public final class AppLog {

    public static final int VERBOSE = 2;
    public static final int DEBUG = 3;
    public static final int INFO = 4;
    public static final int WARN = 5;
    public static final int ERROR = 6;
    public static final int ASSERT = 7;

    private AppLog() {
    }

    public static int v(String tag, String msg) {
        return write('V', VERBOSE, tag, msg, null);
    }

    public static int v(String tag, String msg, Throwable tr) {
        return write('V', VERBOSE, tag, msg, tr);
    }

    public static int d(String tag, String msg) {
        return write('D', DEBUG, tag, msg, null);
    }

    public static int d(String tag, String msg, Throwable tr) {
        return write('D', DEBUG, tag, msg, tr);
    }

    public static int i(String tag, String msg) {
        return write('I', INFO, tag, msg, null);
    }

    public static int i(String tag, String msg, Throwable tr) {
        return write('I', INFO, tag, msg, tr);
    }

    public static int w(String tag, String msg) {
        return write('W', WARN, tag, msg, null);
    }

    public static int w(String tag, String msg, Throwable tr) {
        return write('W', WARN, tag, msg, tr);
    }

    public static int e(String tag, String msg) {
        return write('E', ERROR, tag, msg, null);
    }

    public static int e(String tag, String msg, Throwable tr) {
        return write('E', ERROR, tag, msg, tr);
    }

    public static int wtf(String tag, String msg) {
        return write('F', ASSERT, tag, msg, null);
    }

    public static int wtf(String tag, String msg, Throwable tr) {
        return write('F', ASSERT, tag, msg, tr);
    }

    public static int wtf(String tag, Throwable tr) {
        return write('F', ASSERT, tag, tr == null ? null : tr.getMessage(), tr);
    }

    public static String getStackTraceString(Throwable tr) {
        return android.util.Log.getStackTraceString(tr);
    }

    public static int println(int priority, String tag, String msg) {
        char level = levelOf(priority);
        String text = msg == null ? "" : msg;
        int result = android.util.Log.println(priority, tag, text);
        if (LogStore.isRecordingActive()) LogStore.get().append(level, tag, text);
        return result;
    }

    public static boolean isLoggable(String tag, int level) {
        return android.util.Log.isLoggable(tag, level);
    }

    private static int write(char level, int priority, String tag, String msg, Throwable tr) {
        String text = msg == null ? "" : msg;
        if (tr != null) text = text.isEmpty() ? getStackTraceString(tr) : text + "\n" + getStackTraceString(tr);
        int result = android.util.Log.println(priority, tag, text);
        if (LogStore.isRecordingActive()) LogStore.get().append(level, tag, text);
        return result;
    }

    static char levelOf(int priority) {
        return switch (priority) {
            case VERBOSE -> 'V';
            case DEBUG -> 'D';
            case INFO -> 'I';
            case WARN -> 'W';
            case ERROR -> 'E';
            case ASSERT -> 'F';
            default -> 'D';
        };
    }
}
