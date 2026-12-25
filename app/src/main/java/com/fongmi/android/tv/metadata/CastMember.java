package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

/** 演职员条目，角色与头像可为空。 */
public final class CastMember {

    private final String name;
    private final String role;
    @Nullable
    private final String avatarUrl;

    public CastMember(@Nullable String name, @Nullable String role, @Nullable String avatarUrl) {
        this.name = name == null ? "" : name.trim();
        this.role = role == null ? "" : role.trim();
        this.avatarUrl = avatarUrl == null || avatarUrl.trim().isEmpty() ? null : avatarUrl.trim();
    }

    public String getName() {
        return name;
    }

    public String getRole() {
        return role;
    }

    @Nullable
    public String getAvatarUrl() {
        return avatarUrl;
    }
}
