package com.fongmi.android.tv.library;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 影视库数据入口：首版以观看历史为数据源，并合并本地资料缓存。 */
public final class LibraryRepository {

    private static final int MEMORY_LIMIT = 256;
    /** 进程内封面资料缓存：在切换页签、旋转与分屏重建时保留已加载封面，避免依赖异步缓存回读。 */
    private static final Map<String, MediaMetadata> MEMORY = new LinkedHashMap<>(16, 0.75f, true);

    private LibraryRepository() {
    }

    public static List<LibraryItem> load() {
        List<LibraryItem> items = new ArrayList<>();
        for (History history : History.getLibrary()) items.add(new LibraryItem(history));
        return items;
    }

    /** 同步读取内存或本地资料缓存，供首屏无闪烁展示已有封面与背景图。 */
    @Nullable
    public static MediaMetadata cachedMetadata(LibraryItem item) {
        return peekMetadata(item.getKey(), item.toVod());
    }

    @Nullable
    public static MediaMetadata rememberedMetadata(String key) {
        if (key == null) return null;
        synchronized (MEMORY) {
            return MEMORY.get(key);
        }
    }

    @Nullable
    public static MediaMetadata peekMetadata(String key, Vod vod) {
        if (key == null || key.isEmpty()) return null;
        MediaMetadata remembered = rememberedMetadata(key);
        if (remembered != null) return remembered;
        MediaMetadata cached = MediaMetadataService.get().peekCached(vod);
        if (cached != null) rememberMetadata(key, cached);
        return cached;
    }

    public static void rememberMetadata(String key, @Nullable MediaMetadata metadata) {
        if (key == null || key.isEmpty() || metadata == null) return;
        synchronized (MEMORY) {
            MEMORY.put(key, metadata);
            Iterator<Map.Entry<String, MediaMetadata>> iterator = MEMORY.entrySet().iterator();
            while (MEMORY.size() > MEMORY_LIMIT && iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }

    public static void forgetMetadata(String key) {
        if (key == null) return;
        synchronized (MEMORY) {
            MEMORY.remove(key);
        }
    }

    /** 清空进程内资料缓存，配合资料库清空后刷新展示，避免继续使用旧资料。 */
    public static void clearMemoryMetadata() {
        synchronized (MEMORY) {
            MEMORY.clear();
        }
    }
}
