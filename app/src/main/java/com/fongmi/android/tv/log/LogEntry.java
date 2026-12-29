package com.fongmi.android.tv.log;

import com.fongmi.android.tv.utils.Formatters;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 单条应用日志，文件与界面统一采用一行头加续行的文本格式。 */
public record LogEntry(long timeMillis, char level, String tag, String message) {

    private static final Pattern LINE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ([VDIWEF])/([^:]+): (.*)$");

    public String format() {
        String time = Formatters.LOG_TIME.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(timeMillis), ZoneId.systemDefault()));
        return time + " " + level + "/" + tag + ": " + message;
    }

    public LogEntry appendLine(String line) {
        return new LogEntry(timeMillis, level, tag, message + "\n" + line);
    }

    public boolean contains(String needle) {
        return (tag + " " + message).toLowerCase(Locale.ROOT).contains(needle);
    }

    static LogEntry parse(String line, long fallbackTime) {
        Matcher matcher = LINE.matcher(line);
        if (!matcher.matches()) return null;
        long time = fallbackTime;
        try {
            time = LocalDateTime.parse(matcher.group(1), Formatters.LOG_TIME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // 时间戳损坏时保留内容，由文件修改时间兜底排序与展示。
        }
        return new LogEntry(time, matcher.group(2).charAt(0), matcher.group(3), matcher.group(4));
    }
}
