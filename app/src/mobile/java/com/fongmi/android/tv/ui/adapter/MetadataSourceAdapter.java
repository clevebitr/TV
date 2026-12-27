package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterMetadataSourceBinding;
import com.fongmi.android.tv.metadata.MetadataProviderInfo;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

/** 指定源重试面板的来源列表：展示名称与「可用/未配置 Key/已关闭/上次失败」状态。 */
public class MetadataSourceAdapter extends RecyclerView.Adapter<MetadataSourceAdapter.ViewHolder> {

    public interface OnClickListener {
        void onItemClick(MetadataProviderInfo item);
    }

    private final List<MetadataProviderInfo> mItems = new ArrayList<>();
    private final OnClickListener mListener;

    public MetadataSourceAdapter(OnClickListener listener) {
        mListener = listener;
    }

    public void setItems(List<MetadataProviderInfo> items) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterMetadataSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        MetadataProviderInfo item = mItems.get(position);
        boolean selectable = item.isSelectable();
        holder.binding.name.setText(item.getSourceName());
        holder.binding.state.setText(stateText(item));
        holder.itemView.setEnabled(selectable);
        holder.itemView.setAlpha(selectable ? 1f : 0.45f);
        holder.itemView.setOnClickListener(view -> {
            if (!selectable || mListener == null) return;
            mListener.onItemClick(item);
        });
    }

    /** 状态优先基于来源可用性与 Key 配置展示，失败过的来源追加标记。 */
    private String stateText(MetadataProviderInfo item) {
        int stateRes;
        switch (item.getState()) {
            case MISSING_KEY -> stateRes = R.string.metadata_source_state_missing_key;
            case DISABLED -> stateRes = R.string.metadata_source_state_disabled;
            default -> stateRes = R.string.metadata_source_state_available;
        }
        String base = ResUtil.getString(stateRes);
        if (item.isLastFailed()) return ResUtil.getString(R.string.metadata_source_state_with_failed, base);
        return base;
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {

        final AdapterMetadataSourceBinding binding;

        ViewHolder(AdapterMetadataSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
