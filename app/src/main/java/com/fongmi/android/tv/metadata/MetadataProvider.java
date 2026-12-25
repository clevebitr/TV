package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

interface MetadataProvider {

    String id();

    String attribution();

    boolean isAvailable();

    void search(VodQuery query, RequestScheduler.Priority priority, SearchCallback callback);

    void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback);

    interface SearchCallback {
        void onResult(@Nullable MetadataCandidate candidate, boolean failed);
    }

    interface DetailCallback {
        void onResult(@Nullable MediaMetadata metadata, boolean failed);
    }
}
