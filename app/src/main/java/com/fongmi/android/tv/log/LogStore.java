package com.fongmi.android.tv.log;

import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.setting.LogSetting;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Task;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 应用自采日志的内存缓冲与滚动文件存储。
 *
 * <p>内存按条数与字符数双重限额供查看器读取；磁盘按文件大小与数量自动滚动，
 * 不依赖 logcat 或系统日志权限。文件读写与清理都在串行后台线程完成，日志调用只做内存入队。
 * 内部读写错误直接写 android.util.Log，避免回写 LogStore 造成递归。
 */
public final class LogStore {

    public static final int MAX_FILES = 5;
    public static final long MAX_FILE_BYTES = 512L * 1024;
    public static final int MAX_ENTRIES = 5000;
    public static final int MAX_MEMORY_CHARS = 2 * 1024 * 1024;
    public static final int MAX_MESSAGE_CHARS = 16 * 1024;

    private static final int MAX_PENDING = 2000;
    private static final String ACTIVE_FILE = "app.log";
    private static final String TRUNCATED = " [truncated]";
    private static final String TAG = LogStore.class.getSimpleName();

    private static final boolean MAIN_PROCESS = App.isMainProcess();

    private final File dir;
    private final Object lock = new Object();
    private final ArrayDeque<LogEntry> entries = new ArrayDeque<>();
    private final ArrayDeque<LogEntry> pendingWrites = new ArrayDeque<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile boolean initialized;
    private boolean syncScheduled;
    private boolean pendingClear;
    private boolean trimmed;
    private long generation;
    private long memoryChars;

    public interface Listener {

        void onLogChanged();
    }

    private static final class Loader {

        static final LogStore INSTANCE = new LogStore(Path.logs());
    }

    public static LogStore get() {
        return Loader.INSTANCE;
    }

    /** 应用日志本地采集仅在主进程生效，避免独立进程并发写同一批滚动文件。 */
    public static boolean isRecordingActive() {
        return MAIN_PROCESS && LogSetting.isRecordEnabled();
    }

    LogStore(File dir) {
        this.dir = dir;
    }

    /** 开启本地记录或打开日志页时调用；历史加载与后续写入按串行顺序执行。 */
    public void init() {
        if (initialized) return;
        synchronized (lock) {
            if (initialized) return;
            Task.executeSerial(this::load);
            initialized = true;
        }
    }

    public void append(char level, String tag, String message) {
        if (!isRecordingActive()) return;
        if (!initialized) init();
        tag = tag == null ? "" : tag;
        message = message == null ? "" : message;
        if (message.length() > MAX_MESSAGE_CHARS) message = message.substring(0, MAX_MESSAGE_CHARS) + TRUNCATED;
        LogEntry entry = new LogEntry(System.currentTimeMillis(), level, tag, message);
        boolean schedule = false;
        synchronized (lock) {
            entries.addLast(entry);
            memoryChars += size(entry);
            trimMemoryLocked();
            pendingWrites.addLast(entry);
            while (pendingWrites.size() > MAX_PENDING) pendingWrites.removeFirst();
            if (!syncScheduled) {
                syncScheduled = true;
                schedule = true;
            }
        }
        if (schedule) Task.executeSerial(this::sync);
        notifyListeners();
    }

    public List<LogEntry> entries() {
        synchronized (lock) {
            return new ArrayList<>(entries);
        }
    }

    public boolean isTrimmed() {
        synchronized (lock) {
            return trimmed;
        }
    }

    public void clear() {
        boolean schedule = false;
        synchronized (lock) {
            entries.clear();
            memoryChars = 0;
            trimmed = false;
            pendingWrites.clear();
            pendingClear = true;
            generation++;
            if (!syncScheduled) {
                syncScheduled = true;
                schedule = true;
            }
        }
        if (schedule) Task.executeSerial(this::sync);
        notifyListeners();
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void load() {
        long startGeneration;
        synchronized (lock) {
            startGeneration = generation;
        }
        List<LogEntry> loaded = readFiles();
        synchronized (lock) {
            if (generation != startGeneration || pendingClear) return;
            if (!loaded.isEmpty()) {
                ArrayDeque<LogEntry> merged = new ArrayDeque<>(loaded.size() + entries.size());
                for (LogEntry entry : loaded) merged.addLast(entry);
                for (LogEntry entry : entries) merged.addLast(entry);
                entries.clear();
                entries.addAll(merged);
                memoryChars = 0;
                for (LogEntry entry : entries) memoryChars += size(entry);
                trimMemoryLocked();
            }
        }
        notifyListeners();
    }

    private List<LogEntry> readFiles() {
        List<LogEntry> loaded = new ArrayList<>();
        for (int i = MAX_FILES - 1; i >= 1; i--) readFile(new File(dir, rotatedName(i)), loaded);
        readFile(new File(dir, ACTIVE_FILE), loaded);
        return loaded;
    }

    private void readFile(File file, List<LogEntry> out) {
        if (!file.isFile()) return;
        long fallback = file.lastModified();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            LogEntry last = null;
            String line;
            while ((line = reader.readLine()) != null) {
                LogEntry parsed = LogEntry.parse(line, fallback);
                if (parsed != null) {
                    if (last != null) out.add(last);
                    last = parsed;
                } else if (last != null) {
                    last = last.appendLine(line);
                } else {
                    last = new LogEntry(fallback, 'I', "Log", line);
                }
            }
            if (last != null) out.add(last);
        } catch (IOException e) {
            Log.w(TAG, "Unable to read log file=" + file, e);
        }
    }

    private void sync() {
        while (true) {
            boolean clear;
            List<LogEntry> batch;
            synchronized (lock) {
                if (!pendingClear && pendingWrites.isEmpty()) {
                    syncScheduled = false;
                    return;
                }
                clear = pendingClear;
                pendingClear = false;
                batch = pendingWrites.isEmpty() ? new ArrayList<>() : new ArrayList<>(pendingWrites);
                pendingWrites.clear();
            }
            try {
                if (clear) deleteFiles();
                if (!batch.isEmpty()) appendToFiles(batch);
            } catch (IOException e) {
                Log.w(TAG, "Unable to update log files", e);
            }
        }
    }

    private void appendToFiles(List<LogEntry> batch) throws IOException {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("Unable to create " + dir);
        File active = new File(dir, ACTIVE_FILE);
        long size = active.length();
        FileOutputStream out = null;
        try {
            for (LogEntry entry : batch) {
                byte[] bytes = (entry.format() + "\n").getBytes(StandardCharsets.UTF_8);
                if (size > 0 && size + bytes.length > MAX_FILE_BYTES) {
                    if (out != null) {
                        out.close();
                        out = null;
                    }
                    rotate();
                    active = new File(dir, ACTIVE_FILE);
                    size = 0;
                }
                if (out == null) out = new FileOutputStream(active, true);
                out.write(bytes);
                size += bytes.length;
            }
            if (out != null) out.flush();
        } finally {
            if (out != null) out.close();
        }
    }

    private void rotate() throws IOException {
        for (int i = MAX_FILES - 1; i >= 1; i--) {
            File target = new File(dir, rotatedName(i));
            if (target.exists() && !target.delete()) throw new IOException("Unable to delete " + target);
            File source = i == 1 ? new File(dir, ACTIVE_FILE) : new File(dir, rotatedName(i - 1));
            if (source.exists() && !source.renameTo(target)) throw new IOException("Unable to move " + source + " to " + target);
        }
    }

    private void deleteFiles() throws IOException {
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (!name.matches("app(?:-\\d+)?\\.log")) continue;
            if (!file.delete()) throw new IOException("Unable to delete " + file);
        }
    }

    private static String rotatedName(int index) {
        return "app-" + index + ".log";
    }

    private void trimMemoryLocked() {
        while (!entries.isEmpty() && (entries.size() > MAX_ENTRIES || memoryChars > MAX_MEMORY_CHARS)) {
            memoryChars -= size(entries.removeFirst());
            trimmed = true;
        }
    }

    private static int size(LogEntry entry) {
        return entry.tag().length() + entry.message().length() + 64;
    }

    private void notifyListeners() {
        for (Listener listener : listeners) {
            try {
                listener.onLogChanged();
            } catch (RuntimeException e) {
                // 通知失败不影响日志入队，也不回写 LogStore 以免递归。
                Log.w(TAG, "Log listener failed", e);
            }
        }
    }
}
