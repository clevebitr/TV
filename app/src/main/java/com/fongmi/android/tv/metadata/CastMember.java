package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

/** 演职员条目，角色与头像可为空。 */
public final class CastMember {

    private final String name;
    private final String originalName;
    private final String role;
    @Nullable
    private final String avatarUrl;

    public CastMember(@Nullable String name, @Nullable String role, @Nullable String avatarUrl) {
        this(name, "", role, avatarUrl);
    }

    public CastMember(@Nullable String name, @Nullable String originalName, @Nullable String role, @Nullable String avatarUrl) {
        this.name = name == null ? "" : name.trim();
        this.originalName = originalName == null ? "" : originalName.trim();
        this.role = role == null ? "" : role.trim();
        this.avatarUrl = avatarUrl == null || avatarUrl.trim().isEmpty() ? null : avatarUrl.trim();
    }

    public String getName() {
        return name;
    }

    /** 外文原名，中文译名条目才有；原生英文或未提供时为空串。 */
    public String getOriginalName() {
        return originalName;
    }

    public String getRole() {
        return role;
    }

    @Nullable
    public String getAvatarUrl() {
        return avatarUrl;
    }
}
