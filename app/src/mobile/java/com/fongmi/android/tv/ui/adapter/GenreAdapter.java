package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.AdapterDetailGenreBinding;

import java.util.ArrayList;
import java.util.List;

public class GenreAdapter extends RecyclerView.Adapter<GenreAdapter.ViewHolder> {

    private final List<String> mItems = new ArrayList<>();

    public void addAll(List<String> items) {
        mItems.clear();
        if (items != null) for (String item : items) if (item != null && !item.trim().isEmpty()) mItems.add(item.trim());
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
        return new ViewHolder(AdapterDetailGenreBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.binding.text.setText(mItems.get(position));
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterDetailGenreBinding binding;

        ViewHolder(@NonNull AdapterDetailGenreBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
