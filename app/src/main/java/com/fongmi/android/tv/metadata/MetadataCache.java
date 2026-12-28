package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.MediaMetadataCache;
import com.fongmi.android.tv.db.AppDatabase;
import com.github.catvod.utils.Crypto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 内存 L1 + Room L2 缓存。 */
final class MetadataCache {

    private static final String TAG = "MetadataCache";

    static final String KIND_DETAIL = "detail";
    static final String KIND_MAPPING = "mapping";
    static final String KIND_SEARCH = "search";
    static final String KIND_MISS = "miss";
    static final String KIND_LOCK = "lock";
    static final String KIND_ALIAS = "alias";
    static final String KIND_IMDB = "imdb";
    /** 分集剧照回退的短期未命中记录，不影响该来源在常规匹配中的缓存。 */
    static final String KIND_STILLS_MISS = "stills_miss";
    /** 条目级手动锁定与最近一次详情映射，跨 queryKey 复用，避免影视库与播放页重复匹配。 */
    static final String KIND_ITEM_LOCK = "item_lock";
    static final String KIND_ITEM_MAP = "item_map";
    /** 条目级刮削配置（候补顺序/启停与覆盖开关），不过期，随重置条目或清空缓存删除。 */
    static final String KIND_ITEM_CONFIG = "item_config";

    static final long SEARCH_TTL_MS = 24L * 60L * 60L * 1000L;
    static final long MISS_TTL_MS = 60L * 60L * 1000L;
    static final long MAX_DETAIL_TTL_MS = 180L * 24L * 60L * 60L * 1000L;
    static final long ALIAS_TTL_MS = 30L * 24L * 60L * 60L * 1000L;
    static final long ALIAS_MISS_TTL_MS = 6L * 60L * 60L * 1000L;
    static final long IMDB_TTL_MS = 30L * 24L * 60L * 60L * 1000L;
    static final long IMDB_MISS_TTL_MS = 6L * 60L * 60L * 1000L;
    static final long STILLS_MISS_TTL_MS = 60L * 60L * 1000L;

    private static final int L1_MAX = 128;
    /** 已升级版本遗留的旧键前缀：冷启动清理时一次性删除，避免缓存表永久膨胀。 */
    private static final String[] STALE_PREFIXES = {"detail:v9:", "search:v4:", "search:v5:", "miss:v5:", "map:v3:", "map:v4:", "itemmap:v1:", "itemmap:v2:", "alias:v3:", "alias:v4:", "preferred:"};
    private static volatile Map<String, CacheEntry> l1;

    private MetadataCache() {
    }

    /** 详情缓存版本：新增字段（如分集资料、多源短评）或聚合补位规则变化时递增，旧缓存自动失效重新拉取。 */
    static final String DETAIL_VERSION = "v10";
    /** 搜索、未命中与映射缓存版本：分类规则调整后递增，旧键随过期与清理淘汰。 */
    static final String SEARCH_VERSION = "v6";
    static final String MISS_VERSION = "v6";
    static final String MAPPING_VERSION = "v5";
    static final String ITEM_MAP_VERSION = "v3";
    /** 搜索方向：主语言搜索与别名回退搜索分开缓存，避免主语言未命中误伤别名结果。 */
    static final String SEARCH_DIRECTION_MAIN = "main";
    static final String SEARCH_DIRECTION_ALIAS = "alias";
    /** 别名缓存方向：正向中文→外文，反向非汉字→中文。 */
    static final String ALIAS_DIRECTION_OUT = "out";
    static final String ALIAS_DIRECTION_IN = "in";

    static String detailKey(String provider, String externalId, int season) {
        return "detail:" + DETAIL_VERSION + ":" + provider + ":" + externalId + (season > 0 ? ":s" + season : "");
    }

    static String mappingKey(String provider, String queryKey) {
        return "map:" + MAPPING_VERSION + ":" + provider + ":" + queryKey;
    }

    static String searchKey(String provider, String queryKey, String direction, String keyword) {
        return cacheSearchPrefix(provider, queryKey) + direction + ":" + keywordHash(keyword);
    }

    static String missKey(String provider, String queryKey, String direction, String keyword) {
        return cacheMissPrefix(provider, queryKey) + direction + ":" + keywordHash(keyword);
    }

    /** 调度器搜索请求键前缀：Provider 拼接调度键与编排器按条目取消搜索共用同一格式。 */
    static String searchPrefix(String queryKey) {
        return "search:" + queryKey + ":";
    }

    /** Wikidata 实体查询调度键前缀。 */
    static String searchEntitiesPrefix(String queryKey) {
        return "search-entities:" + queryKey + ":";
    }

    static String searchScheduleKey(String queryKey, String keyword) {
        return searchPrefix(queryKey) + TitleMatcher.normalize(keyword);
    }

    static String searchEntitiesScheduleKey(String queryKey, String keyword) {
        return searchEntitiesPrefix(queryKey) + TitleMatcher.normalize(keyword);
    }

    private static String cacheSearchPrefix(String provider, String queryKey) {
        return "search:" + SEARCH_VERSION + ":" + provider + ":" + queryKey + ":";
    }

    private static String cacheMissPrefix(String provider, String queryKey) {
        return "miss:" + MISS_VERSION + ":" + provider + ":" + queryKey + ":";
    }

    /** 取实际发送关键词归一化结果的短哈希，同一条目不同轮关键词互不覆盖。 */
    private static String keywordHash(String keyword) {
        String normalized = TitleMatcher.normalize(keyword);
        if (normalized.isEmpty()) return "0";
        String hash = Crypto.sha256(normalized);
        return hash.length() >= 16 ? hash.substring(0, 16) : hash;
    }

    static String stillsMissKey(String provider, String queryKey) {
        return "stills-miss:v1:" + provider + ":" + queryKey;
    }

    /** 别名缓存版本：别名键加入媒体类型后递增，旧缓存自动失效。 */
    static final String ALIAS_VERSION = "v5";

    /** 归一化后为空（如纯符号片名）时返回 null，别名键包含方向、年份与媒体类型，避免同名电影/剧集串用译名。 */
    static String aliasKey(String title, String direction, int year, @Nullable String mediaType) {
        String normalized = TitleMatcher.normalize(title);
        if (normalized.isEmpty()) return null;
        String type = mediaType == null ? "" : mediaType.trim().toLowerCase(java.util.Locale.ROOT);
        return "alias:" + ALIAS_VERSION + ":" + direction + ":" + normalized + ":" + Math.max(0, year) + ":" + type;
    }

    /** 已缓存的译名；未命中返回 null，命中但解析失败返回空串。 */
    static String getAlias(String title, String direction, int year, @Nullable String mediaType) {
        String key = aliasKey(title, direction, year, mediaType);
        if (key == null) return null;
        CacheEntry entry = get(key);
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return entry.payloadJson == null ? "" : entry.payloadJson;
    }

    static void putAlias(String title, String direction, int year, @Nullable String mediaType, String alias) {
        String key = aliasKey(title, direction, year, mediaType);
        if (key == null) return;
        String value = alias == null ? "" : alias.trim();
        long now = System.currentTimeMillis();
        long ttl = value.isEmpty() ? ALIAS_MISS_TTL_MS : ALIAS_TTL_MS;
        put(key, KIND_ALIAS, TitleMatcher.normalize(title), KIND_ALIAS, value, now, now + ttl);
    }

    /** IMDb 编号缓存键：片名归一化后加年份，避免同名不同年条目串号。 */
    static String imdbKey(String title, int year) {
        String normalized = TitleMatcher.normalize(title);
        return normalized.isEmpty() ? null : "imdb:v1:" + normalized + ":" + Math.max(0, year);
    }

    static String getImdbId(String title, int year) {
        String key = imdbKey(title, year);
        if (key == null) return null;
        CacheEntry entry = get(key);
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return entry.payloadJson == null ? "" : entry.payloadJson;
    }

    static void putImdbId(String title, int year, String imdbId) {
        String key = imdbKey(title, year);
        if (key == null) return;
        String value = imdbId == null ? "" : imdbId.trim().toLowerCase(java.util.Locale.ROOT);
        long now = System.currentTimeMillis();
        long ttl = value.isEmpty() ? IMDB_MISS_TTL_MS : IMDB_TTL_MS;
        put(key, KIND_IMDB, TitleMatcher.normalize(title), KIND_IMDB, value, now, now + ttl);
    }

    static String lockKey(String queryKey) {
        return "lock:" + queryKey;
    }

    /** 手动选定的条目，不过期，直到用户改选或清空缓存。 */
    static void putLock(String queryKey, MetadataCandidate candidate) {
        if (candidate == null) return;
        long now = System.currentTimeMillis();
        put(lockKey(queryKey), candidate.provider, candidate.externalId, KIND_LOCK, encodeCandidate(candidate), now, Long.MAX_VALUE);
    }

    static MetadataCandidate getLock(String queryKey) {
        return parseCandidate(get(lockKey(queryKey)));
    }

    /**
     * 读取锁定候选：条目级 itemlock 优先；有站点条目身份时不再回退 query 级 lock，
     * 避免同名不同站点条目借助同一 queryKey 串号；无条目身份（弱查询）才回退 lock。
     */
    @Nullable
    static MetadataCandidate getLockCandidate(VodQuery query) {
        if (query == null) return null;
        MetadataCandidate itemLock = getItemLock(query.itemKey);
        if (itemLock != null) return itemLock;
        return query.itemKey.isEmpty() ? getLock(query.key) : null;
    }

    /** 解析可用锁定来源：遵循 getLockCandidate 的优先级并在来源可用顺序内解析。 */
    @Nullable
    static LockHit findLockHit(VodQuery query, List<MetadataProvider> providers) {
        return lockHitFor(getLockCandidate(query), providers);
    }

    @Nullable
    private static LockHit lockHitFor(@Nullable MetadataCandidate candidate, List<MetadataProvider> providers) {
        if (candidate == null || candidate.provider == null || candidate.externalId == null) return null;
        for (MetadataProvider provider : providers) {
            if (!provider.id().equals(candidate.provider)) continue;
            LockHit hit = new LockHit();
            hit.provider = provider;
            hit.candidate = candidate;
            return hit;
        }
        return null;
    }

    /** 手动绑定：有站点条目身份时只写条目级锁定，否则写 query 级锁定，并同步写映射。 */
    static void putManualBinding(VodQuery query, MetadataCandidate candidate, long ttlMillis) {
        if (query == null || candidate == null) return;
        if (query.itemKey.isEmpty()) putLock(query.key, candidate);
        else {
            putItemLock(query.itemKey, candidate);
            // 清理同 queryKey 的历史 query 级锁，避免弱查询继续命中已变更的旧选择
            delete(lockKey(query.key));
        }
        putResolvedMapping(candidate.provider, query, candidate, ttlMillis);
    }

    /** 成功解析的映射：写来源映射与条目映射（有条目身份时），供详情写入与重试共用。 */
    static void putResolvedMapping(String provider, VodQuery query, MetadataCandidate mapping, long ttlMillis) {
        if (provider == null || provider.isEmpty() || query == null || mapping == null) return;
        putMapping(provider, query.key, mapping, ttlMillis);
        if (!query.itemKey.isEmpty()) putItemMap(query.itemKey, mapping, ttlMillis);
    }

    static String itemLockKey(String itemKey) {
        return itemKey == null || itemKey.isEmpty() ? "" : "itemlock:" + itemKey;
    }

    static String itemMapKey(String itemKey) {
        return itemKey == null || itemKey.isEmpty() ? "" : "itemmap:" + ITEM_MAP_VERSION + ":" + itemKey;
    }

    /** 条目级手动锁定：跨 queryKey 生效且永不过期，只在重新选择或清空缓存时变化。 */
    static void putItemLock(String itemKey, MetadataCandidate candidate) {
        String key = itemLockKey(itemKey);
        if (key.isEmpty() || candidate == null) return;
        long now = System.currentTimeMillis();
        put(key, candidate.provider, candidate.externalId, KIND_ITEM_LOCK, encodeCandidate(candidate), now, Long.MAX_VALUE);
    }

    static MetadataCandidate getItemLock(String itemKey) {
        String key = itemLockKey(itemKey);
        if (key.isEmpty()) return null;
        return parseCandidate(get(key));
    }

    static void deleteItemLock(String itemKey) {
        String key = itemLockKey(itemKey);
        if (!key.isEmpty()) delete(key);
    }

    /** 条目级最近一次成功详情映射：TTL 取资料缓存设置并受详情 TTL 上限约束。 */
    static void putItemMap(String itemKey, MetadataCandidate candidate, long ttlMillis) {
        String key = itemMapKey(itemKey);
        if (key.isEmpty() || candidate == null) return;
        long now = System.currentTimeMillis();
        long ttl = Math.max(0, Math.min(ttlMillis, MAX_DETAIL_TTL_MS));
        put(key, candidate.provider, candidate.externalId, KIND_ITEM_MAP, encodeCandidate(candidate), now, now + ttl);
    }

    static MetadataCandidate getItemMap(String itemKey) {
        String key = itemMapKey(itemKey);
        if (key.isEmpty()) return null;
        CacheEntry entry = get(key);
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return parseCandidate(entry);
    }

    /** 条目映射绑定：读取后统一做条目身份、媒体类型与准入校验，弱查询允许跨类型复用。 */
    @Nullable
    static MetadataCandidate getItemMapBinding(VodQuery query) {
        if (query == null || query.itemKey.isEmpty()) return null;
        MetadataCandidate binding = getItemMap(query.itemKey);
        return MetadataCandidateEvaluator.acceptItemBinding(query, binding) ? binding : null;
    }

    /** 新鲜映射候选：映射在 TTL 内且通过准入校验，供 Provider 回退与剧照回退复用。 */
    @Nullable
    static MetadataCandidate getFreshMapping(VodQuery query, String provider) {
        if (query == null || provider == null || provider.isEmpty()) return null;
        CacheEntry entry = get(mappingKey(provider, query.key));
        MetadataCandidate mapping = parseCandidate(entry);
        if (mapping == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return MetadataCandidateEvaluator.isCandidateAdmissible(query, mapping) ? mapping : null;
    }

    static void deleteItemMap(String itemKey) {
        String key = itemMapKey(itemKey);
        if (!key.isEmpty()) delete(key);
    }

    /** 条目配置键：优先条目身份 itemKey，缺失时退回 queryKey。 */
    static String itemConfigKey(VodQuery query) {
        if (query == null) return "";
        String identity = query.itemKey == null || query.itemKey.isEmpty() ? query.key : query.itemKey;
        return identity == null || identity.isEmpty() ? "" : "itemcfg:" + identity;
    }

    /** 条目刮削配置不过期；未保存时返回 null，由调用方回落默认策略。 */
    static void putItemConfig(VodQuery query, ScrapeConfig config) {
        String key = itemConfigKey(query);
        if (key.isEmpty() || config == null) return;
        long now = System.currentTimeMillis();
        put(key, "", "", KIND_ITEM_CONFIG, encodeScrapeConfig(config), now, Long.MAX_VALUE);
    }

    @Nullable
    static ScrapeConfig getItemConfig(VodQuery query) {
        String key = itemConfigKey(query);
        if (key.isEmpty()) return null;
        CacheEntry entry = get(key);
        if (entry == null || entry.payloadJson == null || entry.payloadJson.isEmpty()) return null;
        return parseScrapeConfig(entry);
    }

    static void deleteItemConfig(VodQuery query) {
        if (query == null) return;
        if (query.itemKey != null && !query.itemKey.isEmpty()) delete("itemcfg:" + query.itemKey);
        if (query.key != null && !query.key.isEmpty()) delete("itemcfg:" + query.key);
    }

    /** 只清单个来源的搜索与未命中缓存，供 SEARCH 步骤重搜，不影响映射与详情缓存。 */
    static void clearProviderSearch(String provider, String queryKey) {
        if (provider == null || provider.isEmpty() || queryKey == null || queryKey.isEmpty()) return;
        deletePrefixes(List.of(cacheSearchPrefix(provider, queryKey), cacheMissPrefix(provider, queryKey)));
    }

    /** 读取来源映射候选（不强制新鲜），供重试保留当前映射或比较候选变化使用。 */
    @Nullable
    static MetadataCandidate getMappingCandidate(VodQuery query, String provider) {
        if (query == null || provider == null || provider.isEmpty()) return null;
        return parseCandidate(get(mappingKey(provider, query.key)));
    }

    /** 清掉某个条目的搜索、映射与未命中结果，供重新匹配使用；详情与手动锁定不受影响。 */
    static void clearQuery(String queryKey, List<String> providers) {
        if (queryKey == null || queryKey.isEmpty() || providers == null) return;
        List<String> prefixes = new ArrayList<>();
        for (String provider : providers) {
            if (provider == null || provider.isEmpty()) continue;
            delete(mappingKey(provider, queryKey));
            delete(stillsMissKey(provider, queryKey));
            prefixes.add(cacheSearchPrefix(provider, queryKey));
            prefixes.add(cacheMissPrefix(provider, queryKey));
        }
        deletePrefixes(prefixes);
    }

    /** 只清单个来源的搜索、映射与未命中缓存，供指定源重试使用，不污染其它来源缓存。 */
    static void clearProviderQuery(String provider, String queryKey) {
        if (provider == null || provider.isEmpty() || queryKey == null || queryKey.isEmpty()) return;
        delete(mappingKey(provider, queryKey));
        delete(stillsMissKey(provider, queryKey));
        deletePrefixes(List.of(cacheSearchPrefix(provider, queryKey), cacheMissPrefix(provider, queryKey)));
    }

    /** 按前缀清理同一 queryKey 下主语言与别名两轮的 search/miss 键。 */
    private static void deletePrefixes(List<String> prefixes) {
        if (prefixes == null || prefixes.isEmpty()) return;
        Map<String, CacheEntry> map = l1();
        List<String> memoryKeys = new ArrayList<>();
        synchronized (map) {
            for (String key : map.keySet()) {
                if (matchesPrefix(key, prefixes)) memoryKeys.add(key);
            }
            for (String key : memoryKeys) map.remove(key);
        }
        for (String prefix : prefixes) {
            try {
                AppDatabase.get().getMediaMetadataDao().deleteByPrefix(likePrefix(prefix));
            } catch (Exception e) {
                Log.w(TAG, "清理缓存前缀失败: " + prefix, e);
            }
        }
    }

    /** 转义 LIKE 通配符，仅按字面前缀匹配，避免片名中下划线或百分号扩大清理范围。 */
    private static String likePrefix(String prefix) {
        StringBuilder builder = new StringBuilder(prefix.length() + 2);
        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if (c == '\\' || c == '%' || c == '_') builder.append('\\');
            builder.append(c);
        }
        return builder.append('%').toString();
    }

    private static boolean matchesPrefix(String key, List<String> prefixes) {
        if (key == null || key.isEmpty()) return false;
        for (String prefix : prefixes) {
            if (key.startsWith(prefix)) return true;
        }
        return false;
    }

    static void clearLock(String queryKey) {
        delete(lockKey(queryKey));
    }

    static void putStillsMiss(String provider, String queryKey) {
        if (provider == null || provider.isEmpty() || queryKey == null || queryKey.isEmpty()) return;
        long now = System.currentTimeMillis();
        put(stillsMissKey(provider, queryKey), provider, "", KIND_STILLS_MISS, "", now, now + STILLS_MISS_TTL_MS);
    }

    static boolean hasFreshStillsMiss(String provider, String queryKey) {
        CacheEntry entry = get(stillsMissKey(provider, queryKey));
        return entry != null && entry.isFresh(System.currentTimeMillis());
    }

    static void delete(String key) {
        if (key == null || key.isEmpty()) return;
        l1().remove(key);
        try {
            AppDatabase.get().getMediaMetadataDao().delete(key);
        } catch (Exception e) {
            Log.w(TAG, "删除缓存失败: " + key, e);
        }
    }

    static CacheEntry get(String key) {
        if (key == null || key.isEmpty()) return null;
        CacheEntry memory = l1().get(key);
        if (memory != null) return memory;
        try {
            MediaMetadataCache row = AppDatabase.get().getMediaMetadataDao().find(key);
            if (row == null) return null;
            CacheEntry entry = CacheEntry.from(row);
            l1().put(key, entry);
            return entry;
        } catch (Exception e) {
            Log.w(TAG, "读取缓存失败: " + key, e);
            return null;
        }
    }

    static void put(String key, String provider, String externalId, String kind, String payloadJson, long fetchedAt, long expiresAt) {
        if (key == null || key.isEmpty()) return;
        CacheEntry entry = new CacheEntry();
        entry.cacheKey = key;
        entry.provider = provider;
        entry.externalId = externalId == null ? "" : externalId;
        entry.kind = kind;
        entry.payloadJson = payloadJson == null ? "" : payloadJson;
        entry.fetchedAt = fetchedAt;
        entry.expiresAt = expiresAt;
        l1().put(key, entry);
        try {
            MediaMetadataCache row = new MediaMetadataCache();
            row.setCacheKey(key);
            row.setProvider(provider);
            row.setExternalId(externalId);
            row.setPayloadJson(entry.payloadJson);
            row.setFetchedAt(fetchedAt);
            row.setExpiresAt(expiresAt);
            row.setKind(kind);
            AppDatabase.get().getMediaMetadataDao().insert(row);
        } catch (Exception e) {
            Log.w(TAG, "写入缓存失败: " + key, e);
        }
    }

    static void clear() {
        l1().clear();
        ImdbDictionary.clearMemory();
        try {
            AppDatabase.get().getMediaMetadataDao().deleteAll();
        } catch (Exception e) {
            Log.w(TAG, "清空缓存失败", e);
        }
    }

    /** 清理过期缓存行与旧版本遗留键，供冷启动后台调用，防止缓存表单调增长。 */
    static void prune() {
        long now = System.currentTimeMillis();
        try {
            int expired = AppDatabase.get().getMediaMetadataDao().deleteExpired(now);
            int stale = 0;
            for (String prefix : STALE_PREFIXES) stale += AppDatabase.get().getMediaMetadataDao().deleteByPrefix(likePrefix(prefix));
            if (expired > 0 || stale > 0) Log.d(TAG, "清理过期与旧版本缓存: expired=" + expired + ", stale=" + stale);
        } catch (Exception e) {
            Log.w(TAG, "清理过期缓存失败", e);
        }
    }

    private static Map<String, CacheEntry> l1() {
        Map<String, CacheEntry> map = l1;
        if (map != null) return map;
        synchronized (MetadataCache.class) {
            if (l1 == null) {
                l1 = Collections.synchronizedMap(new LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                        return size() > L1_MAX;
                    }
                });
            }
            return l1;
        }
    }

    static void putDetail(MediaMetadata metadata, long ttlMillis) {
        if (metadata == null || metadata.getProvider().isEmpty() || metadata.getExternalId().isEmpty()) return;
        long now = System.currentTimeMillis();
        long ttl = Math.max(0, Math.min(ttlMillis, MAX_DETAIL_TTL_MS));
        String payload = encodeDetail(metadata);
        put(detailKey(metadata.getProvider(), metadata.getExternalId(), metadata.getSeason()), metadata.getProvider(), metadata.getExternalId(), KIND_DETAIL, payload, metadata.getFetchedAt() > 0 ? metadata.getFetchedAt() : now, now + ttl);
    }

    static MediaMetadata parseDetail(CacheEntry entry) {
        if (entry == null || entry.payloadJson == null || entry.payloadJson.isEmpty()) return null;
        try {
            DetailDto dto = App.gson().fromJson(entry.payloadJson, DetailDto.class);
            if (dto == null) return null;
            List<CastMember> cast = new ArrayList<>();
            if (dto.cast != null) {
                for (CastDto item : dto.cast) {
                    if (item == null) continue;
                    cast.add(new CastMember(item.name, item.originalName, item.role, item.avatarUrl));
                }
            }
            List<MediaComment> comments = new ArrayList<>();
            if (dto.comments != null) {
                for (CommentDto item : dto.comments) {
                    if (item == null) continue;
                    comments.add(new MediaComment(item.author, item.content, item.rating, item.time, item.votes));
                }
            }
            List<EpisodeInfo> episodes = new ArrayList<>();
            if (dto.episodes != null) {
                for (EpisodeDto item : dto.episodes) {
                    if (item == null || item.number <= 0) continue;
                    episodes.add(new EpisodeInfo(item.number, item.title, item.stillUrl, item.airDate));
                }
            }
            return MediaMetadata.builder()
                    .title(dto.title)
                    .originalTitle(dto.originalTitle)
                    .overview(dto.overview)
                    .posterUrl(dto.posterUrl)
                    .backdropUrl(dto.backdropUrl)
                    .year(dto.year)
                    .area(dto.area)
                    .genres(dto.genres)
                    .directors(dto.directors)
                    .writers(dto.writers)
                    .productionCompanies(dto.productionCompanies)
                    .cast(cast)
                    .comments(comments)
                    .episodes(episodes)
                    .season(dto.season)
                    .rating(dto.rating)
                    .ratingCount(dto.ratingCount)
                    .ratingSource(dto.ratingSource)
                    .contentRating(dto.contentRating)
                    .runtimeMinutes(dto.runtimeMinutes)
                    .provider(dto.provider)
                    .externalId(dto.externalId)
                    .imdbId(dto.imdbId)
                    .attribution(dto.attribution)
                    .fetchedAt(dto.fetchedAt)
                    .fieldSources(dto.fieldSources)
                    .matchConfidence(parseConfidence(dto.matchConfidence))
                    .build();
        } catch (Exception e) {
            Log.w(TAG, "解析详情缓存失败: " + entry.cacheKey, e);
            return null;
        }
    }

    static void putMapping(String provider, String queryKey, MetadataCandidate candidate, long ttlMillis) {
        if (candidate == null) return;
        long now = System.currentTimeMillis();
        long ttl = Math.max(0, Math.min(ttlMillis, MAX_DETAIL_TTL_MS));
        put(mappingKey(provider, queryKey), provider, candidate.externalId, KIND_MAPPING, encodeCandidate(candidate), now, now + ttl);
    }

    static void putSearch(String provider, String queryKey, String direction, String keyword, MetadataCandidate candidate) {
        if (candidate == null) return;
        long now = System.currentTimeMillis();
        put(searchKey(provider, queryKey, direction, keyword), provider, candidate.externalId, KIND_SEARCH, encodeCandidate(candidate), now, now + SEARCH_TTL_MS);
    }

    static MetadataCandidate parseCandidate(CacheEntry entry) {
        if (entry == null || entry.payloadJson == null || entry.payloadJson.isEmpty()) return null;
        try {
            CandidateDto dto = App.gson().fromJson(entry.payloadJson, CandidateDto.class);
            if (dto == null || dto.externalId == null || dto.externalId.isEmpty()) return null;
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = dto.provider;
            candidate.externalId = dto.externalId;
            candidate.imdbId = dto.imdbId;
            candidate.mediaType = dto.mediaType;
            candidate.title = dto.title;
            candidate.originalTitle = dto.originalTitle;
            candidate.year = dto.year;
            candidate.season = dto.season;
            candidate.titleSeason = dto.titleSeason;
            candidate.area = dto.area;
            candidate.score = dto.score;
            candidate.titleSimilarity = dto.titleSimilarity;
            candidate.indexHit = dto.indexHit;
            candidate.manual = dto.manual;
            candidate.searchDirection = dto.searchDirection == null ? "" : dto.searchDirection;
            candidate.searchKeyword = dto.searchKeyword == null ? "" : dto.searchKeyword;
            candidate.confidence = parseConfidence(dto.confidence);
            return candidate;
        } catch (Exception e) {
            Log.w(TAG, "解析候选缓存失败: " + entry.cacheKey, e);
            return null;
        }
    }

    static void putMiss(String provider, String queryKey, String direction, String keyword) {
        long now = System.currentTimeMillis();
        put(missKey(provider, queryKey, direction, keyword), provider, "", KIND_MISS, "", now, now + MISS_TTL_MS);
    }

    static boolean hasFreshMiss(String provider, String queryKey, String direction, String keyword) {
        CacheEntry entry = get(missKey(provider, queryKey, direction, keyword));
        return entry != null && entry.isFresh(System.currentTimeMillis());
    }

    private static MatchConfidence parseConfidence(@Nullable String value) {
        if (value == null || value.isEmpty()) return MatchConfidence.HIGH;
        try {
            return MatchConfidence.valueOf(value);
        } catch (Exception e) {
            return MatchConfidence.HIGH;
        }
    }

    private static String encodeCandidate(MetadataCandidate candidate) {
        CandidateDto dto = new CandidateDto();
        dto.provider = candidate.provider;
        dto.externalId = candidate.externalId;
        dto.imdbId = candidate.imdbId;
        dto.mediaType = candidate.mediaType;
        dto.title = candidate.title;
        dto.originalTitle = candidate.originalTitle;
        dto.year = candidate.year;
        dto.season = candidate.season;
        dto.titleSeason = candidate.titleSeason;
        dto.area = candidate.area;
        dto.score = candidate.score;
        dto.titleSimilarity = candidate.titleSimilarity;
        dto.indexHit = candidate.indexHit;
        dto.manual = candidate.manual;
        dto.searchDirection = candidate.searchDirection;
        dto.searchKeyword = candidate.searchKeyword;
        dto.confidence = (candidate.confidence == null ? MatchConfidence.HIGH : candidate.confidence).name();
        return App.gson().toJson(dto);
    }

    private static String encodeDetail(MediaMetadata metadata) {
        DetailDto dto = new DetailDto();
        dto.title = metadata.getTitle();
        dto.originalTitle = metadata.getOriginalTitle();
        dto.overview = metadata.getOverview();
        dto.posterUrl = metadata.getPosterUrl();
        dto.backdropUrl = metadata.getBackdropUrl();
        dto.year = metadata.getYear();
        dto.area = metadata.getArea();
        dto.genres = metadata.getGenres();
        dto.directors = metadata.getDirectors();
        dto.writers = metadata.getWriters();
        dto.productionCompanies = metadata.getProductionCompanies();
        dto.cast = new ArrayList<>();
        for (CastMember member : metadata.getCast()) {
            CastDto item = new CastDto();
            item.name = member.getName();
            item.originalName = member.getOriginalName();
            item.role = member.getRole();
            item.avatarUrl = member.getAvatarUrl();
            dto.cast.add(item);
        }
        dto.comments = new ArrayList<>();
        for (MediaComment comment : metadata.getComments()) {
            CommentDto item = new CommentDto();
            item.author = comment.getAuthor();
            item.content = comment.getContent();
            item.rating = comment.getRating();
            item.time = comment.getTime();
            item.votes = comment.getVotes();
            dto.comments.add(item);
        }
        dto.episodes = new ArrayList<>();
        for (EpisodeInfo info : metadata.getEpisodes()) {
            EpisodeDto item = new EpisodeDto();
            item.number = info.getNumber();
            item.title = info.getTitle();
            item.stillUrl = info.getStillUrl();
            item.airDate = info.getAirDate();
            dto.episodes.add(item);
        }
        dto.season = metadata.getSeason();
        dto.rating = metadata.getRating();
        dto.ratingCount = metadata.getRatingCount();
        dto.ratingSource = metadata.getRatingSource();
        dto.contentRating = metadata.getContentRating();
        dto.runtimeMinutes = metadata.getRuntimeMinutes();
        dto.provider = metadata.getProvider();
        dto.externalId = metadata.getExternalId();
        dto.imdbId = metadata.getImdbId();
        dto.attribution = metadata.getAttribution();
        dto.fetchedAt = metadata.getFetchedAt();
        dto.fieldSources = metadata.getFieldSources();
        dto.matchConfidence = metadata.getMatchConfidence().name();
        return App.gson().toJson(dto);
    }

    private static String encodeScrapeConfig(ScrapeConfig config) {
        ScrapeConfigDto dto = new ScrapeConfigDto();
        dto.secondaryOrder = new ArrayList<>(config.getSecondaryOrder());
        dto.overrideExisting = config.isOverrideExisting();
        return App.gson().toJson(dto);
    }

    @Nullable
    private static ScrapeConfig parseScrapeConfig(CacheEntry entry) {
        try {
            ScrapeConfigDto dto = App.gson().fromJson(entry.payloadJson, ScrapeConfigDto.class);
            if (dto == null) return null;
            return new ScrapeConfig(dto.secondaryOrder, dto.overrideExisting);
        } catch (Exception e) {
            Log.w(TAG, "解析条目配置缓存失败: " + entry.cacheKey, e);
            return null;
        }
    }

    static final class CacheEntry {

        String cacheKey;
        String provider;
        String externalId;
        String payloadJson;
        long fetchedAt;
        long expiresAt;
        String kind;

        static CacheEntry from(MediaMetadataCache row) {
            CacheEntry entry = new CacheEntry();
            entry.cacheKey = row.getCacheKey();
            entry.provider = row.getProvider();
            entry.externalId = row.getExternalId();
            entry.payloadJson = row.getPayloadJson();
            entry.fetchedAt = row.getFetchedAt();
            entry.expiresAt = row.getExpiresAt();
            entry.kind = row.getKind();
            return entry;
        }

        boolean isFresh(long now) {
            return expiresAt > now;
        }
    }

    private static final class CandidateDto {

        String provider;
        String externalId;
        String imdbId;
        String mediaType;
        String title;
        String originalTitle;
        int year;
        int season;
        int titleSeason;
        String area;
        double score;
        double titleSimilarity;
        boolean indexHit;
        boolean manual;
        String searchDirection;
        String searchKeyword;
        String confidence;
    }

    private static final class CastDto {

        String name;
        String originalName;
        String role;
        String avatarUrl;
    }

    private static final class EpisodeDto {

        int number;
        String title;
        String stillUrl;
        String airDate;
    }

    private static final class CommentDto {

        String author;
        String content;
        Double rating;
        String time;
        int votes;
    }

    private static final class DetailDto {

        String title;
        String originalTitle;
        String overview;
        String posterUrl;
        String backdropUrl;
        String year;
        String area;
        List<String> genres;
        List<String> directors;
        List<String> writers;
        List<String> productionCompanies;
        List<CastDto> cast;
        List<CommentDto> comments;
        List<EpisodeDto> episodes;
        int season;
        Double rating;
        int ratingCount;
        String ratingSource;
        String contentRating;
        int runtimeMinutes;
        String provider;
        String externalId;
        String imdbId;
        String attribution;
        long fetchedAt;
        Map<String, String> fieldSources;
        String matchConfidence;
    }

    private static final class ScrapeConfigDto {

        List<String> secondaryOrder;
        boolean overrideExisting;
    }
}
