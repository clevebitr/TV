package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 缓存绑定解析助手：把锁定、条目映射、来源映射与详情缓存的读取顺序收敛在一处，
 * 编排器、阶段链与状态快照都只通过这里解析当前条目绑定。
 */
final class MetadataCacheLookup {

    /** 条目当前缓存解析结果：来源、映射、详情、是否新鲜与当前主来源。 */
    static final class Resolved {

        final MetadataProvider provider;
        final MetadataCandidate mapping;
        final MediaMetadata metadata;
        final boolean fresh;
        final String primaryProviderId;

        Resolved(MetadataProvider provider, MetadataCandidate mapping, MediaMetadata metadata, boolean fresh, String primaryProviderId) {
            this.provider = provider;
            this.mapping = mapping;
            this.metadata = metadata;
            this.fresh = fresh;
            this.primaryProviderId = primaryProviderId == null ? "" : primaryProviderId;
        }
    }

    private final List<MetadataProvider> allProviders;

    MetadataCacheLookup(List<MetadataProvider> allProviders) {
        this.allProviders = allProviders;
    }

    List<MetadataProvider> primaryOrder(VodQuery query) {
        return MetadataEnrichmentPolicy.primaryOrder(query, allProviders);
    }

    @Nullable
    MetadataProvider providerById(@Nullable String providerId) {
        if (providerId == null || providerId.isEmpty()) return null;
        for (MetadataProvider provider : allProviders) if (provider.id().equals(providerId)) return provider;
        return null;
    }

    /** 只读缓存：锁定详情 → 条目映射详情 → 按主源顺序的映射详情，不发起网络请求。 */
    @Nullable
    MediaMetadata peekCached(VodQuery query, List<MetadataProvider> ordered) {
        CacheHit lockHit = findLockHitDetail(query);
        if (lockHit != null) return lockHit.metadata;
        CacheHit itemHit = findItemMapHit(query, ordered);
        if (itemHit != null) return itemHit.metadata;
        CacheHit hit = findMappingDetail(query, ordered);
        if (hit == null) return null;
        // 旧缓存可能只有 query 级映射而缺条目映射，命中时补写以便后续直接按条目命中。
        if (!isBlank(query.itemKey)) MetadataCache.putItemMap(query.itemKey, hit.mapping, MediaMetadataSetting.getCacheTtlMillis());
        return hit.metadata;
    }

    /** 手动锁定条目及其详情缓存；锁定来源只看 provider 是否存在，不受当前可用顺序限制。 */
    @Nullable
    CacheHit findLockHitDetail(VodQuery query) {
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        if (lock == null || isBlank(lock.provider) || isBlank(lock.externalId)) return null;
        MetadataProvider provider = providerById(lock.provider.trim());
        if (provider == null) return null;
        return detailHit(provider, lock, System.currentTimeMillis(), query);
    }

    /** 按主源顺序查找具备有效映射与已缓存详情的来源。 */
    @Nullable
    CacheHit findMappingDetail(VodQuery query, List<MetadataProvider> ordered) {
        long now = System.currentTimeMillis();
        for (MetadataProvider provider : ordered) {
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping == null || !MetadataCandidateEvaluator.isCandidateAdmissible(query, mapping)) continue;
            CacheHit hit = detailHit(provider, mapping, now, query);
            if (hit != null) return hit;
        }
        return null;
    }

    /** 按条目映射查找已缓存详情；绑定来源必须可用且详情存在。 */
    @Nullable
    CacheHit findItemMapHit(VodQuery query, List<MetadataProvider> ordered) {
        MetadataCandidate binding = MetadataCache.getItemMapBinding(query);
        if (binding == null) return null;
        MetadataProvider provider = null;
        for (MetadataProvider item : ordered) {
            if (item.id().equals(binding.provider)) {
                provider = item;
                break;
            }
        }
        if (provider == null) return null;
        return detailHit(provider, binding, System.currentTimeMillis(), query);
    }

    @Nullable
    private CacheHit detailHit(MetadataProvider provider, MetadataCandidate mapping, long now, VodQuery query) {
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), mapping.externalId, effectiveSeason(query, mapping)));
        MediaMetadata metadata = MetadataCache.parseDetail(detailEntry);
        if (metadata == null) return null;
        CacheHit hit = new CacheHit();
        hit.provider = provider;
        hit.mapping = mapping;
        hit.metadata = metadata;
        hit.fresh = detailEntry.isFresh(now);
        return hit;
    }

    /** 解析当前条目缓存：锁定详情 → 条目映射 → queryKey 映射，并给出当前主来源。 */
    Resolved resolveCurrent(VodQuery query, List<MetadataProvider> ordered) {
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        String lockId = lock != null && lock.provider != null && !lock.provider.trim().isEmpty() ? lock.provider : "";
        CacheHit lockHit = findLockHitDetail(query);
        if (lockHit != null) return new Resolved(lockHit.provider, lockHit.mapping, lockHit.metadata, lockHit.fresh, lockId);
        CacheHit itemHit = findItemMapHit(query, ordered);
        if (itemHit != null) return new Resolved(itemHit.provider, itemHit.mapping, itemHit.metadata, itemHit.fresh, lockId.isEmpty() ? itemHit.provider.id() : lockId);
        CacheHit hit = findMappingDetail(query, ordered);
        if (hit != null) return new Resolved(hit.provider, hit.mapping, hit.metadata, hit.fresh, lockId.isEmpty() ? hit.provider.id() : lockId);
        String primaryId = lockId;
        if (primaryId.isEmpty()) primaryId = !ordered.isEmpty() ? ordered.get(0).id() : "";
        return new Resolved(providerById(primaryId), lock, null, false, primaryId);
    }

    /** 指定来源当前可用映射：锁定 → 条目映射 → 新鲜映射 → 已保存的合格映射 → 当前解析结果。 */
    @Nullable
    MetadataCandidate resolveProviderMapping(VodQuery query, @Nullable MetadataProvider provider, @Nullable Resolved current) {
        if (provider == null) return null;
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        if (matchesProvider(lock, provider.id()) && !isBlank(lock.externalId)) return lock;
        MetadataCandidate itemMap = MetadataCache.getItemMapBinding(query);
        if (matchesProvider(itemMap, provider.id()) && !isBlank(itemMap.externalId)) return itemMap;
        MetadataCandidate fresh = MetadataCache.getFreshMapping(query, provider.id());
        if (fresh != null) return fresh;
        MetadataCandidate stored = MetadataCache.getMappingCandidate(query, provider.id());
        if (stored != null && MetadataCandidateEvaluator.isCandidateAdmissible(query, stored)) return stored;
        if (current != null && current.mapping != null && matchesProvider(current.mapping, provider.id())) return current.mapping;
        return null;
    }

    /** 剧照回退可复用的映射：新鲜映射或通过准入校验的新鲜搜索缓存。 */
    @Nullable
    MetadataCandidate freshCachedMapping(VodQuery query, MetadataProvider provider) {
        MetadataCandidate mapping = MetadataCache.getFreshMapping(query, provider.id());
        if (mapping != null) return mapping;
        long now = System.currentTimeMillis();
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword()));
        MetadataCandidate candidate = MetadataCache.parseCandidate(searchEntry);
        return candidate != null && searchEntry.isFresh(now) && MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate) ? candidate : null;
    }

    @Nullable
    MediaMetadata freshCachedDetail(MetadataProvider provider, VodQuery detailQuery, MetadataCandidate candidate) {
        MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(provider.id(), candidate.externalId, detailQuery.season));
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return MetadataCache.parseDetail(entry);
    }

    /** 清除条目锁定、配置、映射、搜索未命中与这些映射/锁定指向的详情缓存。 */
    void clearEntryCaches(VodQuery query) {
        List<String> ids = new ArrayList<>(allProviders.size());
        for (MetadataProvider provider : allProviders) ids.add(provider.id());
        Set<String> detailKeys = new HashSet<>();
        addDetailKeysFor(detailKeys, query, MetadataCache.getLockCandidate(query));
        addDetailKeysFor(detailKeys, query, MetadataCache.getLock(query.key));
        if (!isBlank(query.itemKey)) {
            addDetailKeysFor(detailKeys, query, MetadataCache.getItemLock(query.itemKey));
            addDetailKeysFor(detailKeys, query, MetadataCache.getItemMap(query.itemKey));
        }
        for (String id : ids) addDetailKeysFor(detailKeys, query, MetadataCache.getMappingCandidate(query, id));
        Resolved current = resolveCurrent(query, primaryOrder(query));
        MediaMetadata currentMetadata = current.metadata;
        if (currentMetadata != null && !isBlank(currentMetadata.getProvider()) && !isBlank(currentMetadata.getExternalId())) {
            MetadataCandidate direct = new MetadataCandidate();
            direct.provider = currentMetadata.getProvider();
            direct.externalId = currentMetadata.getExternalId();
            direct.season = currentMetadata.getSeason();
            addDetailKeysFor(detailKeys, query, direct);
        }
        MetadataCache.deleteItemConfig(query);
        MetadataCache.deleteItemPrefetch(query);
        MetadataCache.clearLock(query.key);
        if (!isBlank(query.itemKey)) {
            MetadataCache.deleteItemLock(query.itemKey);
            MetadataCache.deleteItemMap(query.itemKey);
        }
        MetadataCache.clearQuery(query.key, ids);
        for (String key : detailKeys) MetadataCache.delete(key);
    }

    /** 重试指定来源前清掉它对应季号的详情缓存。 */
    void deleteProviderDetailCaches(VodQuery query, MetadataProvider provider, @Nullable MetadataCandidate mapping, @Nullable String externalIdOverride) {
        String externalId = mapping != null && !isBlank(mapping.externalId) ? mapping.externalId : externalIdOverride;
        if (isBlank(externalId)) return;
        Set<Integer> seasons = new HashSet<>();
        seasons.add(Math.max(0, effectiveSeason(query, mapping)));
        if (mapping != null && mapping.season > 0) seasons.add(mapping.season);
        if (query != null && query.season > 0) seasons.add(query.season);
        for (int season : seasons) MetadataCache.delete(MetadataCache.detailKey(provider.id(), externalId, season));
    }

    private static void addDetailKeysFor(Set<String> keys, VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || isBlank(candidate.provider) || isBlank(candidate.externalId)) return;
        String providerId = candidate.provider.trim();
        String externalId = candidate.externalId.trim();
        int season = candidate.season > 0 ? candidate.season : (query == null ? 0 : query.season);
        keys.add(MetadataCache.detailKey(providerId, externalId, season));
        if (query != null && query.season > 0) keys.add(MetadataCache.detailKey(providerId, externalId, query.season));
        if (candidate.season > 0) keys.add(MetadataCache.detailKey(providerId, externalId, candidate.season));
    }

    private static int effectiveSeason(@Nullable VodQuery query, MetadataCandidate mapping) {
        if (mapping != null && mapping.season > 0) return mapping.season;
        return query == null ? 0 : query.season;
    }

    private static boolean matchesProvider(@Nullable MetadataCandidate candidate, String providerId) {
        return candidate != null && providerId != null && providerId.equals(candidate.provider);
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }
}
