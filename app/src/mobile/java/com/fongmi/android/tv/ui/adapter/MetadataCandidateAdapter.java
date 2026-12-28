package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterMetadataCandidateBinding;
import com.fongmi.android.tv.metadata.MatchConfidence;
import com.fongmi.android.tv.metadata.MediaCandidate;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

public class MetadataCandidateAdapter extends RecyclerView.Adapter<MetadataCandidateAdapter.ViewHolder> {

    public interface OnClickListener {
        void onItemClick(MediaCandidate item);
    }

    private final List<MediaCandidate> mItems = new ArrayList<>();
    private final OnClickListener mListener;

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
        holder.binding.title.setText(item.getTitle());
        String original = item.getOriginalTitle();
        boolean showOriginal = !TextUtils.isEmpty(original) && !original.equals(item.getTitle());
        holder.binding.original.setText(original);
        holder.binding.original.setVisibility(showOriginal ? View.VISIBLE : View.GONE);
        holder.binding.subtitle.setText(subtitle(item));
        holder.itemView.setOnClickListener(view -> {
            if (mListener != null) mListener.onItemClick(item);
        });
    }

    /** 组装「来源 · 类型 · 年份 · 地区」副标题，缺项依次跳过。 */
    private static String subtitle(MediaCandidate item) {
        List<String> parts = new ArrayList<>();
        if (!TextUtils.isEmpty(item.getSource())) parts.add(item.getSource());
        if ("tv".equals(item.getMediaType())) parts.add(ResUtil.getString(R.string.metadata_scrape_tv));
        else if ("movie".equals(item.getMediaType())) parts.add(ResUtil.getString(R.string.metadata_scrape_movie));
        if (item.getYear() > 0) parts.add(String.valueOf(item.getYear()));
        if (!TextUtils.isEmpty(item.getArea())) parts.add(item.getArea());
        parts.add(ResUtil.getString(R.string.metadata_candidate_score, Math.round((float) item.getScore())));
        if (item.getConfidence() != MatchConfidence.HIGH) parts.add(ResUtil.getString(R.string.metadata_candidate_check));
        return TextUtils.join(ResUtil.getString(R.string.metadata_candidate_separator), parts);
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterMetadataCandidateBinding binding;

        ViewHolder(@NonNull AdapterMetadataCandidateBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
