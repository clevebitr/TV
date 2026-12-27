package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 条目级刮削配置：按顺序启用的候补来源与是否允许候补覆盖主来源已有字段。 */
public final class ScrapeConfig {

    private List<String> secondaryOrder = Collections.emptyList();
    private boolean overrideExisting;

    public ScrapeConfig() {
    }

    public ScrapeConfig(@Nullable List<String> secondaryOrder, boolean overrideExisting) {
        setSecondaryOrder(secondaryOrder);
        this.overrideExisting = overrideExisting;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 按顺序启用的候补来源 ID；未列入的来源视为不对该条目候补参与。 */
    public List<String> getSecondaryOrder() {
        return secondaryOrder;
    }

    public void setSecondaryOrder(@Nullable List<String> secondaryOrder) {
        this.secondaryOrder = sanitize(secondaryOrder);
    }

    public boolean isOverrideExisting() {
        return overrideExisting;
    }

    public void setOverrideExisting(boolean overrideExisting) {
        this.overrideExisting = overrideExisting;
    }

    ScrapeConfig copy() {
        return new ScrapeConfig(secondaryOrder, overrideExisting);
    }

    private static List<String> sanitize(@Nullable List<String> source) {
        if (source == null || source.isEmpty()) return Collections.emptyList();
        Set<String> unique = new LinkedHashSet<>();
        for (String id : source) {
            if (id == null) continue;
            String trimmed = id.trim();
            if (!trimmed.isEmpty()) unique.add(trimmed);
        }
        return unique.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(unique));
    }

    public static final class Builder {

        private final List<String> secondaryOrder = new ArrayList<>();
        private boolean overrideExisting;

        public Builder secondaryOrder(@Nullable List<String> order) {
            secondaryOrder.clear();
            secondaryOrder.addAll(sanitize(order));
            return this;
        }

        public Builder addSecondary(String providerId) {
            if (providerId != null && !providerId.trim().isEmpty()) secondaryOrder.add(providerId.trim());
            return this;
        }

        public Builder overrideExisting(boolean value) {
            this.overrideExisting = value;
            return this;
        }

        public ScrapeConfig build() {
            return new ScrapeConfig(secondaryOrder, overrideExisting);
        }
    }
}
