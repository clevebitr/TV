package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterDetailCommentBinding;
import com.fongmi.android.tv.metadata.MediaComment;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

public class CommentAdapter extends RecyclerView.Adapter<CommentAdapter.ViewHolder> {

    private final List<MediaComment> mItems = new ArrayList<>();
    private int mLimit = Integer.MAX_VALUE;

    public void addAll(List<MediaComment> items) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        notifyDataSetChanged();
    }

    /** 折叠展示时限制可见条数，传 0 表示不限制。 */
    public void setLimit(int limit) {
        mLimit = limit <= 0 ? Integer.MAX_VALUE : limit;
        notifyDataSetChanged();
    }

    public boolean isEmpty() {
        return mItems.isEmpty();
    }

    public int total() {
        return mItems.size();
    }

    @Override
    public int getItemCount() {
        return Math.min(mItems.size(), mLimit);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterDetailCommentBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        MediaComment item = mItems.get(position);
        String stars = stars(item.getRating());
        holder.binding.rating.setText(stars);
        holder.binding.rating.setVisibility(TextUtils.isEmpty(stars) ? View.GONE : View.VISIBLE);
        holder.binding.author.setText(item.getAuthor());
        holder.binding.author.setVisibility(TextUtils.isEmpty(item.getAuthor()) ? View.GONE : View.VISIBLE);
        holder.binding.content.setText(item.getContent());
        // 短评来源格式为 "yyyy-MM-dd HH:mm:ss"，仅保留日期部分
        String time = item.getTime();
        if (time.length() > 10) time = time.substring(0, 10);
        holder.binding.time.setText(time);
        String votes = item.getVotes() > 0 ? ResUtil.getString(R.string.detail_comment_votes, item.getVotes()) : "";
        holder.binding.votes.setText(votes);
        holder.binding.votes.setVisibility(TextUtils.isEmpty(votes) ? View.GONE : View.VISIBLE);
    }

    /** 星级为 1~5 分制，半星以「½」表示。 */
    private static String stars(Double rating) {
        if (rating == null || rating <= 0) return "";
        double value = Math.min(5.0, rating);
        int full = (int) Math.floor(value);
        boolean half = value - full >= 0.5;
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < full; i++) builder.append('★');
        if (half) builder.append('½');
        int used = full + (half ? 1 : 0);
        for (int i = used; i < 5; i++) builder.append('☆');
        return builder.toString();
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterDetailCommentBinding binding;

        ViewHolder(@NonNull AdapterDetailCommentBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
