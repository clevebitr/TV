package com.fongmi.android.tv.player.subtitle;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Sub;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Task;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 外挂字幕记忆：按播放 key（站点+影片+集）记住上次使用的字幕，
 * 字幕文件复制到应用私有目录持久保存，再次进入同一播放项时自动应用。
 */
public final class SubtitleCache {

    private static final String PREF_PREFIX = "subtitle_memory_";
    private static final String DIR_NAME = "subtitle_cache";
    private static final int MEMORY_LIMIT = 16;
    private static final int FILE_LIMIT = 300;
    private static final long EXPIRE_MS = 30L * 24L * 60L * 60L * 1000L;
    private static final Object LOCK = new Object();
    private static final Object IO_LOCK = new Object();
    private static final Map<String, AtomicLong> SEQUENCE = new ConcurrentHashMap<>();
    private static final Map<String, Sub> MEMORY = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Sub> eldest) {
            return size() > MEMORY_LIMIT;
        }
    });

    private SubtitleCache() {
    }

    /** 记住本次使用的字幕，主线程只更新内存缓存，文件复制与落盘在后台按序号串行执行。 */
    public static void remember(String key, Sub sub) {
        if (key == null || key.isEmpty() || sub == null || sub.isEmpty()) return;
        long sequence = bump(key);
        MEMORY.put(key, sub);
        Task.execute(() -> {
            try {
                if (current(key) != sequence) return;
                Sub stored;
                synchronized (IO_LOCK) {
                    if (current(key) != sequence) return;
                    stored = persist(key, sub);
                    if (stored == null) return;
                    prune();
                }
                synchronized (LOCK) {
                    if (current(key) != sequence) return;
                    Sub current = MEMORY.get(key);
                    if (current == sub) MEMORY.put(key, stored);
                    Prefers.put(prefKey(key), App.gson().toJson(stored));
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /** 取出上次使用的字幕（带默认选中标记）；无记录或文件已丢失时返回 null。 */
    @Nullable
    public static Sub recall(String key) {
        if (key == null || key.isEmpty()) return null;
        long sequence = current(key);
        Sub sub = MEMORY.get(key);
        if (sub != null) {
            if (available(sub)) return mark(sub);
            synchronized (LOCK) {
                if (MEMORY.get(key) == sub) MEMORY.remove(key);
            }
        }
        String json = Prefers.getString(prefKey(key), "");
        if (json.isEmpty()) return null;
        Sub stored;
        try {
            stored = App.gson().fromJson(json, Sub.class);
        } catch (Throwable ignored) {
            return null;
        }
        if (stored == null || stored.isEmpty() || !available(stored)) {
            synchronized (LOCK) {
                if (current(key) == sequence && json.equals(Prefers.getString(prefKey(key), ""))) forgetLocked(key);
            }
            return null;
        }
        synchronized (LOCK) {
            if (current(key) == sequence) MEMORY.put(key, stored);
        }
        return mark(stored);
    }

    public static void forget(String key) {
        if (key == null || key.isEmpty()) return;
        bump(key);
        synchronized (LOCK) {
            forgetLocked(key);
        }
    }

    private static void forgetLocked(String key) {
        MEMORY.remove(key);
        Prefers.put(prefKey(key), "");
        Task.execute(() -> {
            synchronized (IO_LOCK) {
                try {
                    deleteFiles(key);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static long bump(String key) {
        return SEQUENCE.computeIfAbsent(key, ignored -> new AtomicLong()).incrementAndGet();
    }

    private static long current(String key) {
        AtomicLong value = SEQUENCE.get(key);
        return value == null ? -1 : value.get();
    }

    private static Sub mark(Sub sub) {
        Sub copy = Sub.from(sub.getName(), sub.getUrl(), sub.getLang(), sub.getFormat());
        copy.setFlag(C.SELECTION_FLAG_DEFAULT);
        return copy;
    }

    private static boolean available(Sub sub) {
        if (sub == null || sub.isEmpty()) return false;
        Uri uri = sub.getUri();
        if (uri == null) return false;
        String scheme = uri.getScheme();
        if ("http".equals(scheme) || "https".equals(scheme)) return true;
        String path = uri.getScheme() == null ? uri.toString() : uri.getPath();
        return path != null && new File(path).isFile();
    }

    @Nullable
    private static Sub persist(String key, Sub sub) throws Exception {
        Uri uri = sub.getUri();
        if (uri == null) return null;
        String scheme = uri.getScheme();
        if ("http".equals(scheme) || "https".equals(scheme)) return sub;
        byte[] data = readBytes(uri);
        if (data == null || data.length == 0) return null;
        File dir = directory();
        String hash = Crypto.md5(key);
        String extension = extensionOf(sub, uri);
        cleanOld(dir, hash, extension);
        File target = new File(dir, hash + extension);
        File temp = new File(dir, hash + extension + ".tmp");
        try (OutputStream output = new FileOutputStream(temp)) {
            output.write(data);
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            return null;
        }
        return Sub.from(sub.getName(), target.getAbsolutePath(), sub.getLang(), sub.getFormat());
    }

    private static void cleanOld(File dir, String hash, String extension) {
        File[] files = dir.listFiles();
        if (files == null) return;
        String keep = hash + extension;
        for (File file : files) {
            String name = file.getName();
            if (name.startsWith(hash + ".") && !name.equals(keep) && !name.endsWith(".tmp")) file.delete();
        }
    }

    private static void deleteFiles(String key) {
        File dir = directory();
        String hash = Crypto.md5(key);
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().startsWith(hash + ".")) file.delete();
        }
    }

    /** 限制磁盘占用：超过条数上限或过期过久的缓存文件定期清理。 */
    private static void prune() {
        File dir = directory();
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        long now = System.currentTimeMillis();
        File oldest = null;
        int valid = 0;
        for (File file : files) {
            if (file.getName().endsWith(".tmp")) {
                if (now - file.lastModified() > 60_000L) file.delete();
                continue;
            }
            if (now - file.lastModified() > EXPIRE_MS) {
                file.delete();
                continue;
            }
            valid++;
            if (oldest == null || file.lastModified() < oldest.lastModified()) oldest = file;
        }
        if (valid <= FILE_LIMIT || oldest == null) return;
        oldest.delete();
    }

    private static byte[] readBytes(Uri uri) {
        try {
            String scheme = uri.getScheme();
            InputStream input = "content".equals(scheme) || "android.resource".equals(scheme)
                    ? App.get().getContentResolver().openInputStream(uri)
                    : new FileInputStream(new File(scheme == null ? uri.toString() : uri.getPath()));
            if (input == null) return null;
            try (InputStream stream = input) {
                return readAll(stream);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
            if (output.size() > 4 * 1024 * 1024) return null;
        }
        return output.toByteArray();
    }

    private static String extensionOf(Sub sub, Uri uri) {
        String path = uri.getScheme() == null ? uri.toString() : uri.getPath();
        if (path == null) path = sub.getUrl();
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        for (String extension : new String[]{".srt", ".ass", ".ssa", ".vtt", ".xml", ".ttml", ".dfxp"}) {
            if (lower.endsWith(extension)) return extension;
        }
        return ".srt";
    }

    private static File directory() {
        File dir = new File(Path.files(), DIR_NAME);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static String prefKey(String key) {
        return PREF_PREFIX + Crypto.md5(key);
    }
}
