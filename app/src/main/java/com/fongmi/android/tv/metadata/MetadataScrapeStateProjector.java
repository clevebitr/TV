package com.fongmi.android.tv.metadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 刮削面板状态快照装配：把来源可用性、角色顺序、诊断与字段贡献拼成不可变 `ScrapeState`。 */
final class MetadataScrapeStateProjector {

    private MetadataScrapeStateProjector() {
    }

    static ScrapeState project(VodQuery query, List<MetadataProvider> providers, MetadataCacheLookup lookup, MetadataSourceDiagnostics diagnostics) {
        ScrapeConfig config = MetadataCache.getItemConfig(query);
        List<MetadataProvider> ordered = lookup.primaryOrder(query);
        MetadataCacheLookup.Resolved current = lookup.resolveCurrent(query, ordered);
        MediaMetadata metadata = current.metadata;
        String primaryId = current.primaryProviderId;
        if (primaryId.isEmpty() && metadata != null) primaryId = metadata.getProvider();
        MetadataProvider primaryProvider = lookup.providerById(primaryId);
        List<MetadataProvider> secondaries;
        if (config != null) {
            secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, ordered, providers, MetadataEnrichmentPolicy.supplementPriorities(query, metadata), config);
        } else if (primaryProvider != null) {
            secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, ordered, providers, MetadataEnrichmentPolicy.supplementPriorities(query, metadata), null);
        } else {
            secondaries = Collections.emptyList();
        }
        Map<String, Integer> orderIndex = new HashMap<>();
        for (int i = 0; i < secondaries.size(); i++) orderIndex.put(secondaries.get(i).id(), i);
        Map<String, List<String>> fieldsByProvider = fieldsByProvider(metadata);
        Map<String, MetadataSourceDiagnostics.Status> snapshot = diagnostics.snapshot(query.key);
        List<ScrapeSourceInfo> sources = new ArrayList<>();
        for (MetadataProvider provider : providers) {
            String id = provider.id();
            MetadataProviderState state = stateOf(provider);
            boolean primary = id.equals(primaryId);
            Integer index = orderIndex.get(id);
            ScrapeSourceInfo.Role role;
            if (primary) role = ScrapeSourceInfo.Role.PRIMARY;
            else if (state != MetadataProviderState.AVAILABLE) role = ScrapeSourceInfo.Role.DISABLED;
            else if (index != null) role = ScrapeSourceInfo.Role.SECONDARY;
            else role = ScrapeSourceInfo.Role.INACTIVE;
            int secondaryOrder = role == ScrapeSourceInfo.Role.SECONDARY && index != null ? index : -1;
            boolean enabled = state == MetadataProviderState.AVAILABLE && (primary || role == ScrapeSourceInfo.Role.SECONDARY);
            MetadataSourceDiagnostics.Status diagnostic = snapshot.get(id);
            ScrapeSourceInfo.Status status = statusOf(state, diagnostic);
            boolean lastFailed = diagnostic != null && diagnostic.isFailure();
            List<String> fields = fieldsByProvider.get(id);
            sources.add(new ScrapeSourceInfo(id, provider.sourceName(), state, role, secondaryOrder, enabled, provider.capabilities(), lastFailed, status, fields));
        }
        MetadataProvider primary = lookup.providerById(primaryId);
        return new ScrapeState(primaryId, primary == null ? "" : primary.sourceName(), config != null && config.isOverrideExisting(), sources, metadata, query.mediaType, config == null ? null : config.getSecondaryOrder());
    }

    private static Map<String, List<String>> fieldsByProvider(MediaMetadata metadata) {
        Map<String, List<String>> result = new HashMap<>();
        if (metadata == null) return result;
        Map<String, String> fieldSources = metadata.getFieldSources();
        for (String key : MediaMetadata.TRACKED_FIELDS) {
            String providerId = fieldSources.get(key);
            if (providerId == null || providerId.trim().isEmpty()) continue;
            String trimmed = providerId.trim();
            List<String> list = result.get(trimmed);
            if (list == null) {
                list = new ArrayList<>();
                result.put(trimmed, list);
            }
            list.add(key);
        }
        return result;
    }

    private static MetadataProviderState stateOf(MetadataProvider provider) {
        if (provider.requiresKey() && !provider.hasKey()) return MetadataProviderState.MISSING_KEY;
        if (!provider.isAvailable()) return MetadataProviderState.DISABLED;
        return MetadataProviderState.AVAILABLE;
    }

    private static ScrapeSourceInfo.Status statusOf(MetadataProviderState state, MetadataSourceDiagnostics.Status diagnostic) {
        if (diagnostic != null) {
            switch (diagnostic.getState()) {
                case OK:
                    return ScrapeSourceInfo.Status.OK;
                case NO_RESULT:
                    return ScrapeSourceInfo.Status.NO_RESULT;
                case SEARCH_FAILED:
                    return ScrapeSourceInfo.Status.SEARCH_FAILED;
                case DETAIL_FAILED:
                    return ScrapeSourceInfo.Status.DETAIL_FAILED;
                case DISABLED:
                    return ScrapeSourceInfo.Status.DISABLED;
                case MISSING_KEY:
                    return ScrapeSourceInfo.Status.MISSING_KEY;
                default:
                    return ScrapeSourceInfo.Status.UNKNOWN;
            }
        }
        if (state == MetadataProviderState.MISSING_KEY) return ScrapeSourceInfo.Status.MISSING_KEY;
        if (state == MetadataProviderState.DISABLED) return ScrapeSourceInfo.Status.DISABLED;
        return ScrapeSourceInfo.Status.UNKNOWN;
    }
}
