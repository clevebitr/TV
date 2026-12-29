package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ItemLogLineBinding;
import com.fongmi.android.tv.log.LogEntry;

import java.util.ArrayList;
import java.util.List;

public class LogEntryAdapter extends RecyclerView.Adapter<LogEntryAdapter.Holder> {

    private final List<LogEntry> items = new ArrayList<>();
    private boolean nowrap;

    public void setItems(List<LogEntry> entries) {
        items.clear();
        items.addAll(entries);
        notifyDataSetChanged();
    }

    public void setNowrap(boolean nowrap) {
        if (this.nowrap == nowrap) return;
        this.nowrap = nowrap;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemLogLineBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(items.get(position), nowrap, position + 1);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        private final ItemLogLineBinding binding;
        private LogEntry boundEntry;
        private boolean boundNowrap;
        private int boundNumber = -1;

        Holder(ItemLogLineBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(LogEntry entry, boolean nowrap, int number) {
            if (boundNumber != number) {
                boundNumber = number;
                binding.number.setText(String.valueOf(number));
            }
            if (boundEntry == entry && boundNowrap == nowrap) return;
            boundEntry = entry;
            boundNowrap = nowrap;
            String text = entry.format();
            int color = ContextCompat.getColor(App.get(), colorOf(entry.level()));
            if (nowrap) {
                binding.line.setVisibility(View.GONE);
                binding.scroll.setVisibility(View.VISIBLE);
                binding.lineSingle.setText(text);
                binding.lineSingle.setTextColor(color);
            } else {
                binding.scroll.setVisibility(View.GONE);
                binding.line.setVisibility(View.VISIBLE);
                binding.line.setText(text);
                binding.line.setTextColor(color);
            }
            binding.scroll.scrollTo(0, 0);
        }

        private static int colorOf(char level) {
            return switch (level) {
                case 'E', 'F' -> R.color.log_error;
                case 'W' -> R.color.log_warn;
                case 'D' -> R.color.white_70;
                case 'V' -> R.color.white_50;
                default -> R.color.white;
            };
        }
    }
}
