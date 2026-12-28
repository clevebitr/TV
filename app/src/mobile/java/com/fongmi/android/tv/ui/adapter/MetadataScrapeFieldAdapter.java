package com.fongmi.android.tv.ui.adapter;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterMetadataScrapeFieldBinding;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.metadata.ScrapeSourceInfo;
import com.fongmi.android.tv.metadata.ScrapeState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 补全页字段缺口与来源列表：每个关键字段显示当前来源名或「缺失」。 */
public class MetadataScrapeFieldAdapter extends RecyclerView.Adapter<MetadataScrapeFieldAdapter.ViewHolder> {

    private final List<FieldRow> mItems = new ArrayList<>();

    public void setState(@Nullable Context context, @Nullable ScrapeState state) {
        mItems.clear();
        if (context != null && state != null) {
            Map<String, String> sourceNames = new HashMap<>();
            for (ScrapeSourceInfo source : state.getSources()) sourceNames.put(source.getProviderId(), source.getSourceName());
            Set<String> missingFields = new HashSet<>(state.getMissingFields());
            MediaMetadata metadata = state.getMetadata();
            for (String key : MetadataFieldLabels.keyFields(state)) {
                boolean missing = metadata == null || missingFields.contains(key);
                String source = "";
                if (!missing) {
                    String providerId = state.getFieldSources().get(key);
                    if (TextUtils.isEmpty(providerId) && metadata != null) providerId = metadata.getProvider();
                    source = providerId == null ? "" : sourceNames.get(providerId);
                    if (TextUtils.isEmpty(source) && providerId != null) source = MediaMetadataService.get().sourceName(providerId);
                    if (TextUtils.isEmpty(source)) source = providerId == null ? "" : providerId;
                    if (TextUtils.isEmpty(source)) missing = true;
                }
                String text = missing ? context.getString(R.string.metadata_scrape_field_missing) : source;
                mItems.add(new FieldRow(MetadataFieldLabels.name(context, key), text, missing));
            }
        }
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterMetadataScrapeFieldBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        FieldRow item = mItems.get(position);
        holder.binding.name.setText(item.name);
        holder.binding.source.setText(item.source);
        holder.itemView.setAlpha(item.missing ? 0.7f : 1f);
    }

    private static final class FieldRow {

        final String name;
        final String source;
        final boolean missing;

        FieldRow(String name, String source, boolean missing) {
            this.name = name;
            this.source = source;
            this.missing = missing;
        }
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterMetadataScrapeFieldBinding binding;

        ViewHolder(AdapterMetadataScrapeFieldBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
