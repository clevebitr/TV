package com.fongmi.android.tv.metadata;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** 指定源重试面板展示的来源信息：状态由 Provider 的开关、Key 与能力推导。 */
public final class MetadataProviderInfo {

    public enum State {
        /** 已启用且配置完整，可直接重试。 */
        AVAILABLE,
        /** 用户关闭了该来源。 */
        DISABLED,
        /** 来源需要 API Key 但尚未填写。 */
        MISSING_KEY
    }

    private final String providerId;
    private final String sourceName;
    private final State state;
    private final Set<MetadataCapability> capabilities;
    private final boolean lastFailed;

    MetadataProviderInfo(String providerId, String sourceName, State state, Set<MetadataCapability> capabilities, boolean lastFailed) {
        this.providerId = providerId == null ? "" : providerId;
        this.sourceName = sourceName == null ? "" : sourceName;
        this.state = state == null ? State.DISABLED : state;
        this.capabilities = capabilities == null || capabilities.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(EnumSet.copyOf(capabilities));
        this.lastFailed = lastFailed;
    }

    public String getProviderId() {
        return providerId;
    }

    public String getSourceName() {
        return sourceName;
    }

    public State getState() {
        return state;
    }

    /** 该来源声明过的能力，面板据此说明来源能补什么。 */
    public Set<MetadataCapability> getCapabilities() {
        return capabilities;
    }

    /** 最近一次针对当前条目的补全或重试中该来源失败。 */
    public boolean isLastFailed() {
        return lastFailed;
    }

    public boolean isSelectable() {
        return state == State.AVAILABLE;
    }
}
