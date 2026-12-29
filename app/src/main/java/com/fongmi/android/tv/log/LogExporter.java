package com.fongmi.android.tv.log;

import android.os.Build;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.utils.Formatters;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.utils.Path;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

/** 生成可供反馈与排障的文本日志报告。 */
public final class LogExporter {

    private static final String SHARE_FILE = "log-report.txt";

    private LogExporter() {
    }

    public static String fileName() {
        return "tv-log-" + Formatters.FILE_TIME.format(LocalDateTime.now()) + ".txt";
    }

    public static String report() {
        List<LogEntry> entries = LogStore.get().entries();
        StringBuilder builder = new StringBuilder(Math.min(LogStore.MAX_MEMORY_CHARS, 64 * 1024) + entries.size() * 64);
        builder.append("TV Application Log Report\n\n");
        builder.append("Exported: ").append(Formatters.LOG_TIME.format(LocalDateTime.now())).append('\n');
        builder.append("Version: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        builder.append("Variant: ").append(BuildConfig.FLAVOR).append('\n');
        builder.append("Build type: ").append(BuildConfig.BUILD_TYPE).append('\n');
        builder.append("Device: ").append(Util.getDeviceName()).append('\n');
        builder.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        builder.append("ABIs: ").append(String.join(", ", Build.SUPPORTED_ABIS)).append('\n');
        builder.append("Log entries: ").append(entries.size()).append('\n');
        builder.append("Retention: up to ").append(LogStore.MAX_FILES).append(" files, ").append(LogStore.MAX_FILE_BYTES / 1024).append(" KB each\n");
        if (LogStore.get().isTrimmed()) builder.append("Note: earlier entries were trimmed from memory.\n");
        builder.append('\n');
        for (LogEntry entry : entries) builder.append(entry.format()).append('\n');
        return builder.toString();
    }

    public static File writeShareFile() throws IOException {
        File file = new File(Path.cache(), SHARE_FILE);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(report().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        return file;
    }
}
