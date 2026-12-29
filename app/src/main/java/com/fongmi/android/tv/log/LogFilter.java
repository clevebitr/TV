package com.fongmi.android.tv.log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 日志查看器的关键字与等级筛选。 */
public final class LogFilter {

    private LogFilter() {
    }

    public static List<LogEntry> apply(List<LogEntry> entries, String query, Set<Character> levels) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        boolean filterLevel = levels != null && !levels.isEmpty();
        if (needle.isEmpty() && !filterLevel) return entries;
        List<LogEntry> result = new ArrayList<>();
        for (LogEntry entry : entries) {
            if (filterLevel && !levels.contains(entry.level())) continue;
            if (!needle.isEmpty() && !entry.contains(needle)) continue;
            result.add(entry);
        }
        return result;
    }
}
