package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterLibraryItemBinding;
import com.fongmi.android.tv.library.LibraryItem;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.utils.ImgUtil;

import java.util.ArrayList;
import java.util.List;

/** Infuse 风格海报墙适配器：卡片显示海报、片名、当前集与观看进度。 */
public class LibraryAdapter extends RecyclerView.Adapter<LibraryAdapter.ViewHolder> {

    public interface OnClickListener {

        void onItemClick(LibraryItem item);

        void onItemLongClick(LibraryItem item);

        void onItemBound(LibraryItem item);
    }

    private final List<LibraryItem> mItems = new ArrayList<>();
    private final OnClickListener mListener;

    public LibraryAdapter(OnClickListener listener) {
        this.mListener = listener;
    }

    public void setItems(List<LibraryItem> items) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        notifyDataSetChanged();
    }

    public void updateMetadata(String key, MediaMetadata metadata) {
        for (int i = 0; i < mItems.size(); i++) {
            LibraryItem item = mItems.get(i);
            if (!TextUtils.equals(item.getKey(), key)) continue;
            item.setMetadata(metadata);
            notifyItemChanged(i);
            return;
        }
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterLibraryItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        LibraryItem item = mItems.get(position);
        float progress = item.getProgress();
        boolean finished = progress >= 0.95f;
        boolean showProgress = item.hasProgress() && !finished;
        holder.binding.title.setText(item.getTitle());
        String episode = item.getEpisode();
        String subtitle = "";
        if (finished) {
            String done = holder.itemView.getContext().getString(R.string.library_finished);
            subtitle = episode.isEmpty() ? done : episode + " · " + done;
        } else if (!episode.isEmpty()) {
            subtitle = episode;
        } else if (item.hasProgress()) {
            subtitle = holder.itemView.getContext().getString(R.string.library_watch_progress, Math.round(progress * 100));
        }
        holder.binding.episode.setText(subtitle);
        holder.binding.progressRow.setVisibility(subtitle.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        holder.binding.progress.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        if (showProgress) {
            holder.binding.progress.setMax(1000);
            holder.binding.progress.setProgress(Math.round(progress * 1000));
        }
        ImgUtil.loadCandidates(item.getTitle(), item.getPosterCandidates(), holder.binding.poster);
        holder.binding.getRoot().setOnClickListener(view -> mListener.onItemClick(item));
        holder.binding.getRoot().setOnLongClickListener(view -> {
            mListener.onItemLongClick(item);
            return true;
        });
        mListener.onItemBound(item);
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterLibraryItemBinding binding;

        ViewHolder(@NonNull AdapterLibraryItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
