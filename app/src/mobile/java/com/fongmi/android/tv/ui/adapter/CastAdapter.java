package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.AdapterDetailCastBinding;
import com.fongmi.android.tv.metadata.CastMember;
import com.fongmi.android.tv.utils.ImgUtil;

import java.util.ArrayList;
import java.util.List;

public class CastAdapter extends RecyclerView.Adapter<CastAdapter.ViewHolder> {

    private final List<CastMember> mItems = new ArrayList<>();

    public void addAll(List<CastMember> items) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        notifyDataSetChanged();
    }

    public boolean isEmpty() {
        return mItems.isEmpty();
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterDetailCastBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        CastMember item = mItems.get(position);
        String name = item.getName();
        String original = item.getOriginalName();
        boolean showOriginal = !TextUtils.isEmpty(original) && !original.equalsIgnoreCase(name);
        String role = item.getRole();
        holder.binding.name.setText(name);
        holder.binding.originalName.setText(original);
        holder.binding.originalName.setVisibility(showOriginal ? View.VISIBLE : View.GONE);
        holder.binding.role.setText(role);
        holder.binding.role.setVisibility(TextUtils.isEmpty(role) ? View.GONE : View.VISIBLE);
        holder.binding.avatar.setContentDescription(showOriginal ? name + " / " + original : name);
        ImgUtil.load(name, item.getAvatarUrl(), holder.binding.avatar);
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterDetailCastBinding binding;

        ViewHolder(@NonNull AdapterDetailCastBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
