package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterMetadataCandidateBinding;
import com.fongmi.android.tv.metadata.MatchConfidence;
import com.fongmi.android.tv.metadata.MediaCandidate;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

public class MetadataCandidateAdapter extends RecyclerView.Adapter<MetadataCandidateAdapter.ViewHolder> {

    public interface OnClickListener {
        void onItemClick(MediaCandidate item);
    }

    private final List<MediaCandidate> mItems = new ArrayList<>();
    private final OnClickListener mListener;
    private String mActiveProvider = "";
    private String mActiveExternalId = "";
    private String mActiveTitle = "";
    private int mActiveSeason;
    private boolean mHasActive;

    public MetadataCandidateAdapter(OnClickListener listener) {
        mListener = listener;
    }

    public void addAll(List<MediaCandidate> items) {
        List<MediaCandidate> next = new ArrayList<>();
        java.util.Set<String> keys = new java.util.HashSet<>();
        if (items != null) {
            for (MediaCandidate item : items) {
                if (item == null) continue;
                if (keys.add(keyOf(item))) next.add(item);
            }
        }
        int oldSize = mItems.size();
        if (next.size() >= oldSize && samePrefix(next)) {
            if (next.size() == oldSize) return;
            for (int i = oldSize; i < next.size(); i++) mItems.add(next.get(i));
            notifyItemRangeInserted(oldSize, next.size() - oldSize);
            return;
        }
        mItems.clear();
        mItems.addAll(next);
        notifyDataSetChanged();
    }

    public void clear() {
        if (mItems.isEmpty()) return;
        mItems.clear();
        notifyDataSetChanged();
    }

    /** 记录当前已生效的资料来源，候选列表中匹配的条目高亮；筛选与重载列表时保持该状态。 */
    public void setActiveCandidate(@Nullable MediaMetadata metadata) {
        String provider = metadata == null ? "" : trim(metadata.getProvider());
        String externalId = metadata == null ? "" : trim(metadata.getExternalId());
        String title = metadata == null ? "" : trim(metadata.getTitle());
        int season = metadata == null ? 0 : metadata.getSeason();
        boolean active = !provider.isEmpty() && (!externalId.isEmpty() || !title.isEmpty());
        if (mHasActive == active && mActiveProvider.equals(provider) && mActiveExternalId.equals(externalId)
                && mActiveTitle.equals(title) && mActiveSeason == season) return;
        mHasActive = active;
        mActiveProvider = provider;
        mActiveExternalId = externalId;
        mActiveTitle = title;
        mActiveSeason = season;
        notifyDataSetChanged();
    }

    /** 候选去重键：有外部 ID 时按来源与外部 ID，否则回退来源、片名与年份。 */
    public static String keyOf(MediaCandidate item) {
        if (item == null) return "";
        String id = item.getExternalId();
        if (!TextUtils.isEmpty(id)) return item.getProvider() + "|" + id;
        return item.getProvider() + "|" + item.getSource() + "|" + item.getTitle() + "|" + item.getYear();
    }

    /** 增量结果只会在尾部追加，前缀条目未变化时不整表重绑，避免闪烁。 */
    private boolean samePrefix(List<MediaCandidate> next) {
        for (int i = 0; i < mItems.size(); i++) if (mItems.get(i) != next.get(i)) return false;
        return true;
    }

    private boolean isActiveCandidate(MediaCandidate item) {
        if (!mHasActive || item == null) return false;
        if (!mActiveProvider.equals(trim(item.getProvider()))) return false;
        String itemExternalId = trim(item.getExternalId());
        // 外部 ID 为空时不能把同源候选全部当成当前条目，仅在双方都有 ID 时按 ID 比对
        if (!mActiveExternalId.isEmpty() || !itemExternalId.isEmpty()) {
            if (mActiveExternalId.isEmpty() || !mActiveExternalId.equals(itemExternalId)) return false;
            return mActiveSeason <= 0 || item.getSeason() <= 0 || mActiveSeason == item.getSeason();
        }
        if (mActiveTitle.isEmpty() || !mActiveTitle.equalsIgnoreCase(trim(item.getTitle()))) return false;
        return mActiveSeason <= 0 || item.getSeason() <= 0 || mActiveSeason == item.getSeason();
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterMetadataCandidateBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        MediaCandidate item = mItems.get(position);
        boolean active = isActiveCandidate(item);
        holder.binding.rank.setText(String.valueOf(position + 1));
        holder.binding.title.setText(item.getTitle());
        holder.binding.currentBadge.setVisibility(active ? View.VISIBLE : View.GONE);
        String original = item.getOriginalTitle();
        boolean showOriginal = !TextUtils.isEmpty(original) && !original.equals(item.getTitle());
        holder.binding.original.setText(original);
        holder.binding.original.setVisibility(showOriginal ? View.VISIBLE : View.GONE);
        String subtitle = subtitle(item);
        holder.binding.subtitle.setText(subtitle);
        holder.binding.subtitle.setVisibility(TextUtils.isEmpty(subtitle) ? View.GONE : View.VISIBLE);
        String source = trim(item.getSource());
        if (source.isEmpty()) source = trim(item.getProvider());
        holder.binding.source.setText(source);
        holder.binding.source.setVisibility(source.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        holder.binding.check.setVisibility(item.getConfidence() != MatchConfidence.HIGH ? View.VISIBLE : View.GONE);
        holder.binding.score.setText(ResUtil.getString(R.string.metadata_candidate_score, Math.round(item.getScore())));

        MaterialCardView card = holder.binding.getRoot();
        card.setCardBackgroundColor(MaterialColors.getColor(card, active
                ? com.google.android.material.R.attr.colorSecondaryContainer
                : com.google.android.material.R.attr.colorSurfaceContainerHigh));
        card.setStrokeColor(MaterialColors.getColor(card, active
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOutlineVariant));
        holder.binding.title.setTextColor(MaterialColors.getColor(holder.binding.title, active
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOnSurface));
        holder.itemView.setOnClickListener(view -> {
            if (mListener != null) mListener.onItemClick(item);
        });
    }

    /** 组装「类型 · 年份 · 地区」副标题，来源与匹配分由独立标签展示。 */
    private static String subtitle(MediaCandidate item) {
        List<String> parts = new ArrayList<>();
        if ("tv".equals(item.getMediaType())) parts.add(ResUtil.getString(R.string.metadata_scrape_tv));
        else if ("movie".equals(item.getMediaType())) parts.add(ResUtil.getString(R.string.metadata_scrape_movie));
        if (item.getYear() > 0) parts.add(String.valueOf(item.getYear()));
        if (!TextUtils.isEmpty(item.getArea())) parts.add(item.getArea());
        return TextUtils.join(ResUtil.getString(R.string.metadata_candidate_separator), parts);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterMetadataCandidateBinding binding;

        ViewHolder(@NonNull AdapterMetadataCandidateBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
