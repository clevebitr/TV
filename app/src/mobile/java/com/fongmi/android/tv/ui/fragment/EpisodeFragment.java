package com.fongmi.android.tv.ui.fragment;

import android.content.res.Configuration;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.databinding.FragmentEpisodeBinding;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.base.ViewType;

import java.util.ArrayList;
import java.util.List;

public class EpisodeFragment extends BaseFragment implements EpisodeAdapter.OnClickListener {

    private FragmentEpisodeBinding mBinding;
    private int mColumn;

    private int getSpanCount() {
        return getArguments().getInt("spanCount");
    }

    private ArrayList<Episode> getItems() {
        return getArguments().getParcelableArrayList("items");
    }

    public static EpisodeFragment newInstance(int spanCount, List<Episode> items) {
        Bundle args = new Bundle();
        args.putInt("spanCount", spanCount);
        args.putParcelableArrayList("items", new ArrayList<>(items));
        EpisodeFragment fragment = new EpisodeFragment();
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentEpisodeBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        setRecyclerView();
    }

    private void setRecyclerView() {
        EpisodeAdapter adapter;
        mColumn = getColumn();
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setItemAnimator(null);
        mBinding.recycler.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) updateAdaptiveGrid();
        });
        mBinding.recycler.setLayoutManager(new GridLayoutManager(requireActivity(), mColumn));
        mBinding.recycler.setAdapter(adapter = new EpisodeAdapter(this, ViewType.GRID, getItems()));
        mBinding.recycler.scrollToPosition(adapter.getPosition());
    }

    /** 弹窗宽度受限于底部面板而非整窗，按 RecyclerView 实测宽度换算列数。 */
    private int getAvailableWidthDp() {
        int widthPx = mBinding == null ? 0 : mBinding.recycler.getWidth();
        if (widthPx <= 0) return 0;
        return Math.max(1, Math.round(widthPx / getResources().getDisplayMetrics().density));
    }

    private int getColumn() {
        int base = Math.max(1, getSpanCount());
        int widthDp = getAvailableWidthDp();
        if (widthDp <= 0) return base;
        float cellWidth = (360f - 20f) / base;
        return Math.max(1, (int) Math.floor((widthDp - 20f) / cellWidth + 0.01f));
    }

    private void updateAdaptiveGrid() {
        if (mBinding == null) return;
        int column = getColumn();
        if (mColumn == column) return;
        mColumn = column;
        RecyclerView recycler = mBinding.recycler;
        if (!(recycler.getLayoutManager() instanceof GridLayoutManager manager)) return;
        int position = manager.findFirstVisibleItemPosition();
        View first = position == RecyclerView.NO_POSITION ? null : manager.findViewByPosition(position);
        int offset = first == null ? 0 : first.getTop() - recycler.getPaddingTop();
        manager.setSpanCount(column);
        if (position != RecyclerView.NO_POSITION) manager.scrollToPositionWithOffset(position, offset);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateAdaptiveGrid();
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode) {
        super.onMultiWindowModeChanged(isInMultiWindowMode);
        updateAdaptiveGrid();
    }

    @Override
    public void onItemClick(Episode item) {
        Bundle result = new Bundle();
        result.putParcelable("episode", item);
        getParentFragmentManager().setFragmentResult("result", result);
    }
}
