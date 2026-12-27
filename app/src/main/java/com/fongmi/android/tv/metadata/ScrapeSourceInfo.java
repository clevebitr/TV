package com.fongmi.android.tv.metadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** 刮削面板单个来源的展示快照：可用性、条目角色、最近状态与贡献字段。 */
public final class ScrapeSourceInfo {

    /** 来源在该条目中的角色。 */
    public enum Role {
        PRIMARY,
        SECONDARY,
        DISABLED,
        INACTIVE
    }

    /** 来源最近一次尝试的状态，与 MetadataSourceDiagnostics 状态一一对应。 */
    public enum Status {
        UNKNOWN,
        OK,
        NO_RESULT,
        SEARCH_FAILED,
        DETAIL_FAILED,
        DISABLED,
        MISSING_KEY
    }

    private final String providerId;
    private final String sourceName;
    private final MetadataProviderInfo.State state;
    private final Role role;
    private final int secondaryOrder;
    private final boolean enabled;
    private final Set<MetadataCapability> capabilities;
    private final boolean lastFailed;
    private final Status status;
    private final String statusText;
    private final List<String> fields;

    ScrapeSourceInfo(String providerId, String sourceName, MetadataProviderInfo.State state, Role role, int secondaryOrder, boolean enabled, Set<MetadataCapability> capabilities, boolean lastFailed, Status status, String statusText, List<String> fields) {
        this.providerId = providerId == null ? "" : providerId;
        this.sourceName = sourceName == null ? "" : sourceName;
        this.state = state == null ? MetadataProviderInfo.State.DISABLED : state;
        this.role = role == null ? Role.INACTIVE : role;
        this.secondaryOrder = secondaryOrder;
        this.enabled = enabled;
        this.capabilities = capabilities == null || capabilities.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(EnumSet.copyOf(capabilities));
        this.lastFailed = lastFailed;
        this.status = status == null ? Status.UNKNOWN : status;
        this.statusText = statusText == null ? "" : statusText;
        this.fields = fields == null || fields.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(fields));
    }

    public String getProviderId() {
        return providerId;
    }

    public String getSourceName() {
        return sourceName;
    }

    public MetadataProviderInfo.State getState() {
        return state;
    }

    public Role getRole() {
        return role;
    }

    /** 候补序号，从 0 开始；非候补为 -1。 */
    public int getSecondaryOrder() {
        return secondaryOrder;
    }

    /** 该来源是否参与该条目的主来源或候补聚合。 */
    public boolean isEnabled() {
        return enabled;
    }

    public Set<MetadataCapability> getCapabilities() {
        return capabilities;
    }

    public boolean isLastFailed() {
        return lastFailed;
    }

    public Status getStatus() {
        return status;
    }

    /** 最近状态的可读原因，无诊断原因时回退状态默认文案。 */
    public String getStatusText() {
        return statusText;
    }

    /** 该来源当前贡献的字段 key 列表（由字段来源反推）。 */
    public List<String> getFields() {
        return fields;
    }
}
