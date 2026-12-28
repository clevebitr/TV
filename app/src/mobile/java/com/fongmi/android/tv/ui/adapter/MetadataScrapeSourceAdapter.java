package com.fongmi.android.tv.ui.adapter;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterMetadataScrapeSourceBinding;
import com.fongmi.android.tv.metadata.MetadataCapability;
import com.fongmi.android.tv.metadata.MetadataProviderState;
import com.fongmi.android.tv.metadata.ScrapeSourceInfo;
import com.fongmi.android.tv.metadata.ScrapeStep;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 刮削来源页卡片：展示来源状态、角色、最近诊断、能力与字段贡献，并提供主源/候补/重试操作。 */
public class MetadataScrapeSourceAdapter extends RecyclerView.Adapter<MetadataScrapeSourceAdapter.ViewHolder> {

    public interface OnClickListener {
        void onSetPrimary(ScrapeSourceInfo item);

        void onViewCandidates(ScrapeSourceInfo item);

        void onSecondaryToggle(ScrapeSourceInfo item, boolean enabled);

        void onMoveSecondary(ScrapeSourceInfo item, int direction);

        void onRetry(ScrapeSourceInfo item, ScrapeStep step);
    }

    private final List<ScrapeSourceInfo> mItems = new ArrayList<>();
    private final OnClickListener mListener;
    private boolean mBusy;
    private String mBusyProviderId = "";

    public MetadataScrapeSourceAdapter(OnClickListener listener) {
        mListener = listener;
    }

    public void setItems(List<ScrapeSourceInfo> items) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        notifyDataSetChanged();
    }

    public void setBusy(boolean busy, @Nullable String providerId) {
        String id = providerId == null ? "" : providerId;
        if (mBusy == busy && mBusyProviderId.equals(id)) return;
        String previousId = mBusyProviderId;
        boolean previousBusy = mBusy;
        mBusy = busy;
        mBusyProviderId = id;
        // 全局忙碌（无特定来源）时整表可用态都变化，否则只刷新前后两个来源行，避免整表重绑丢焦点
        if ((busy && id.isEmpty()) || (previousBusy && previousId.isEmpty())) {
            notifyDataSetChanged();
            return;
        }
        int previousPosition = indexOf(previousId);
        if (previousPosition >= 0) notifyItemChanged(previousPosition);
        int position = indexOf(id);
        if (position >= 0) notifyItemChanged(position);
    }

    private int indexOf(@Nullable String providerId) {
        if (providerId == null || providerId.isEmpty()) return -1;
        for (int i = 0; i < mItems.size(); i++) {
            if (providerId.equals(mItems.get(i).getProviderId())) return i;
        }
        return -1;
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterMetadataScrapeSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        ScrapeSourceInfo item = mItems.get(position);
        Context context = holder.itemView.getContext();
        boolean available = item.getState() == MetadataProviderState.AVAILABLE;
        boolean primary = item.getRole() == ScrapeSourceInfo.Role.PRIMARY;
        boolean secondary = item.getRole() == ScrapeSourceInfo.Role.SECONDARY;
        boolean busyThis = mBusy && item.getProviderId().equals(mBusyProviderId);

        holder.binding.name.setText(item.getSourceName());
        holder.binding.role.setText(roleText(context, item));
        holder.binding.role.setTextColor(MaterialColors.getColor(holder.binding.role, primary
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        holder.binding.rowProgress.setVisibility(busyThis ? View.VISIBLE : View.GONE);
        holder.itemView.setAlpha(mBusy && !busyThis && !TextUtils.isEmpty(mBusyProviderId) ? 0.6f : 1f);

        holder.binding.state.setText(stateText(context, item));
        setText(holder.binding.status, statusText(context, item));
        String capabilities = capabilityText(context, item.getCapabilities());
        if (capabilities.isEmpty()) {
            holder.binding.capabilities.setVisibility(View.GONE);
        } else {
            holder.binding.capabilities.setText(context.getString(R.string.metadata_scrape_capabilities, capabilities));
            holder.binding.capabilities.setVisibility(View.VISIBLE);
        }
        String fields = fieldText(context, item);
        if (fields.isEmpty()) {
            holder.binding.fields.setVisibility(View.GONE);
        } else {
            holder.binding.fields.setText(context.getString(R.string.metadata_scrape_fields, fields));
            holder.binding.fields.setVisibility(View.VISIBLE);
        }

        bindSecondary(holder, item, primary, secondary, available);
        bindActions(holder, item, available, primary);
    }

    private void bindSecondary(ViewHolder holder, ScrapeSourceInfo item, boolean primary, boolean secondary, boolean available) {
        Context context = holder.itemView.getContext();
        boolean canSecondary = available && !primary;
        boolean isFirst = item.getSecondaryOrder() <= 0;
        boolean isLast = item.getSecondaryOrder() >= maxSecondaryOrder();
        holder.binding.secondaryRow.setVisibility(primary ? View.GONE : View.VISIBLE);
        holder.binding.secondarySwitch.setOnCheckedChangeListener(null);
        holder.binding.secondarySwitch.setChecked(secondary);
        holder.binding.secondarySwitch.setContentDescription(context.getString(R.string.metadata_scrape_secondary_toggle, item.getSourceName()));
        holder.binding.secondarySwitch.setEnabled(!mBusy && canSecondary);
        holder.binding.secondarySwitch.setAlpha(canSecondary ? 1f : 0.45f);
        holder.binding.secondarySwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBusy || !canSecondary || mListener == null) return;
            mListener.onSecondaryToggle(item, isChecked);
        });
        boolean showMove = secondary && available;
        holder.binding.moveUp.setVisibility(showMove ? View.VISIBLE : View.GONE);
        holder.binding.moveDown.setVisibility(showMove ? View.VISIBLE : View.GONE);
        holder.binding.moveUp.setEnabled(!mBusy && !isFirst);
        holder.binding.moveDown.setEnabled(!mBusy && !isLast);
        holder.binding.moveUp.setOnClickListener(view -> {
            if (mBusy || isFirst || mListener == null) return;
            mListener.onMoveSecondary(item, -1);
        });
        holder.binding.moveDown.setOnClickListener(view -> {
            if (mBusy || isLast || mListener == null) return;
            mListener.onMoveSecondary(item, 1);
        });
    }

    private void bindActions(ViewHolder holder, ScrapeSourceInfo item, boolean available, boolean primary) {
        boolean showPrimary = available && !primary;
        boolean showCandidates = available;
        boolean showRetry = available;
        boolean showEnhancement = available && item.getCapabilities().contains(MetadataCapability.ASYNC_ENHANCEMENT);

        holder.binding.primaryButton.setVisibility(showPrimary ? View.VISIBLE : View.GONE);
        holder.binding.candidatesButton.setVisibility(showCandidates ? View.VISIBLE : View.GONE);
        holder.binding.retryAll.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        holder.binding.retrySearch.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        holder.binding.retryDetail.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        holder.binding.retryEnhancement.setVisibility(showEnhancement ? View.VISIBLE : View.GONE);
        holder.binding.actionsScroll.setVisibility(showPrimary || showCandidates ? View.VISIBLE : View.GONE);

        boolean enabled = !mBusy;
        holder.binding.primaryButton.setEnabled(enabled);
        holder.binding.candidatesButton.setEnabled(enabled);
        holder.binding.retryAll.setEnabled(enabled);
        holder.binding.retrySearch.setEnabled(enabled);
        holder.binding.retryDetail.setEnabled(enabled);
        holder.binding.retryEnhancement.setEnabled(enabled);

        holder.binding.primaryButton.setOnClickListener(view -> {
            if (mBusy || mListener == null) return;
            mListener.onSetPrimary(item);
        });
        holder.binding.candidatesButton.setOnClickListener(view -> {
            if (mBusy || mListener == null) return;
            mListener.onViewCandidates(item);
        });
        holder.binding.retryAll.setOnClickListener(view -> retry(item, ScrapeStep.ALL));
        holder.binding.retrySearch.setOnClickListener(view -> retry(item, ScrapeStep.SEARCH));
        holder.binding.retryDetail.setOnClickListener(view -> retry(item, ScrapeStep.DETAIL));
        holder.binding.retryEnhancement.setOnClickListener(view -> retry(item, ScrapeStep.ENHANCEMENT));
    }

    private void retry(ScrapeSourceInfo item, ScrapeStep step) {
        if (mBusy || mListener == null) return;
        mListener.onRetry(item, step);
    }

    private int maxSecondaryOrder() {
        int max = 0;
        for (ScrapeSourceInfo item : mItems) {
            if (item.getRole() == ScrapeSourceInfo.Role.SECONDARY) max = Math.max(max, item.getSecondaryOrder());
        }
        return max;
    }

    private static void setText(android.widget.TextView view, @Nullable String text) {
        boolean visible = !TextUtils.isEmpty(text);
        view.setText(visible ? text : "");
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private static String roleText(Context context, ScrapeSourceInfo item) {
        switch (item.getRole()) {
            case PRIMARY:
                return context.getString(R.string.metadata_scrape_role_primary);
            case SECONDARY:
                return context.getString(R.string.metadata_scrape_role_secondary, item.getSecondaryOrder() + 1);
            case DISABLED:
                return context.getString(R.string.metadata_scrape_role_disabled);
            default:
                return context.getString(R.string.metadata_scrape_role_inactive);
        }
    }

    private static String stateText(Context context, ScrapeSourceInfo item) {
        int stateRes;
        switch (item.getState()) {
            case MISSING_KEY:
                stateRes = R.string.metadata_source_state_missing_key;
                break;
            case DISABLED:
                stateRes = R.string.metadata_source_state_disabled;
                break;
            default:
                stateRes = R.string.metadata_source_state_available;
                break;
        }
        String base = context.getString(stateRes);
        if (item.isLastFailed()) return context.getString(R.string.metadata_source_state_with_failed, base);
        return base;
    }

    private static String capabilityText(Context context, Set<MetadataCapability> capabilities) {
        List<String> names = new ArrayList<>();
        for (MetadataCapability capability : capabilities) {
            int res;
            switch (capability) {
                case REVIEWS:
                    res = R.string.metadata_scrape_cap_reviews;
                    break;
                case EPISODE_STILLS:
                    res = R.string.metadata_scrape_cap_stills;
                    break;
                case IMDB_ID:
                    res = R.string.metadata_scrape_cap_imdb;
                    break;
                case ASYNC_ENHANCEMENT:
                    res = R.string.metadata_scrape_cap_enhancement;
                    break;
                default:
                    continue;
            }
            names.add(context.getString(res));
        }
        return TextUtils.join(context.getString(R.string.metadata_list_separator), names);
    }

    /** 来源最近状态文案：由状态枚举本地化，数据层不再传递中文展示串。 */
    private static String statusText(Context context, ScrapeSourceInfo item) {
        switch (item.getStatus()) {
            case OK:
                return context.getString(R.string.metadata_scrape_status_ok);
            case NO_RESULT:
                return context.getString(R.string.metadata_scrape_status_no_result);
            case SEARCH_FAILED:
                return context.getString(R.string.metadata_scrape_status_search_failed);
            case DETAIL_FAILED:
                return context.getString(R.string.metadata_scrape_status_detail_failed);
            case DISABLED:
                return context.getString(R.string.metadata_source_state_disabled);
            case MISSING_KEY:
                return context.getString(R.string.metadata_source_state_missing_key);
            default:
                return context.getString(R.string.metadata_scrape_status_unknown);
        }
    }

    private static String fieldText(Context context, ScrapeSourceInfo item) {
        List<String> names = new ArrayList<>();
        for (String key : item.getFields()) {
            String name = MetadataFieldLabels.name(context, key);
            if (!TextUtils.isEmpty(name)) names.add(name);
        }
        return TextUtils.join(context.getString(R.string.metadata_list_separator), names);
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterMetadataScrapeSourceBinding binding;

        ViewHolder(AdapterMetadataScrapeSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
