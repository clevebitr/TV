package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentLibraryBinding;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.library.LibraryItem;
import com.fongmi.android.tv.library.LibraryRepository;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.ui.activity.LibraryDetailActivity;
import com.fongmi.android.tv.ui.adaptive.AdaptiveWindow;
import com.fongmi.android.tv.ui.adapter.LibraryAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.github.catvod.utils.Task;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 影视库海报墙：以观看历史为数据源，按窗口宽度适配列数并懒加载资料封面。 */
public class LibraryFragment extends BaseFragment implements LibraryAdapter.OnClickListener {

    private final Set<String> mRequestedMetadata = new HashSet<>();
    private final Set<String> mPrefetching = new HashSet<>();
    private final Object mMetadataTag = new Object();
    private FragmentLibraryBinding mBinding;
    private LibraryAdapter mAdapter;
    private int mColumn;
    private int mGeneration;
    private boolean mResumedOnce;

    public static LibraryFragment newInstance() {
        return new LibraryFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentLibraryBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        mResumedOnce = false;
        setupEmptyView();
        mBinding.progressLayout.showProgress();
        setRecyclerView();
        loadLibrary();
    }

    private void setupEmptyView() {
        TextView empty = mBinding.progressLayout.findViewById(R.id.text);
        if (empty != null) empty.setText(R.string.library_empty);
    }

    private void setRecyclerView() {
        mColumn = getColumn();
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setItemAnimator(null);
        mBinding.recycler.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) updateAdaptiveGrid();
        });
        mBinding.recycler.setLayoutManager(new GridLayoutManager(requireContext(), mColumn));
        mBinding.recycler.setAdapter(mAdapter = new LibraryAdapter(this));
    }

    private int getContentWidthDp() {
        if (mBinding != null && mBinding.recycler.getWidth() > 0) {
            return Math.round(mBinding.recycler.getWidth() / getResources().getDisplayMetrics().density);
        }
        int width = getResources().getConfiguration().screenWidthDp;
        if (getActivity() != null && AdaptiveWindow.isAtLeastMedium(requireActivity())) width -= 80;
        return Math.max(240, width);
    }

    private int getColumn() {
        return AdaptiveWindow.itemColumns(getContentWidthDp(), PlayerSetting.getSize());
    }

    private void updateAdaptiveGrid() {
        if (mBinding == null || mAdapter == null) return;
        int column = getColumn();
        if (column == mColumn) return;
        mColumn = column;
        RecyclerView recycler = mBinding.recycler;
        if (!(recycler.getLayoutManager() instanceof GridLayoutManager manager)) return;
        int position = manager.findFirstVisibleItemPosition();
        View first = position == RecyclerView.NO_POSITION ? null : manager.findViewByPosition(position);
        int offset = first == null ? 0 : first.getTop() - recycler.getPaddingTop();
        manager.setSpanCount(column);
        mAdapter.notifyItemRangeChanged(0, mAdapter.getItemCount());
        if (position != RecyclerView.NO_POSITION) manager.scrollToPositionWithOffset(position, offset);
    }

    private void loadLibrary() {
        int generation = ++mGeneration;
        Task.execute(() -> {
            List<LibraryItem> items = LibraryRepository.load();
            for (LibraryItem item : items) item.setMetadata(LibraryRepository.cachedMetadata(item));
            App.post(() -> {
                if (generation != mGeneration || mBinding == null || mAdapter == null) return;
                // 后台加载期间可能已有预取结果到达，提交前合并最新内存资料。
                for (LibraryItem item : items) {
                    MediaMetadata remembered = LibraryRepository.rememberedMetadata(item.getKey());
                    if (remembered != null) item.setMetadata(remembered);
                }
                mAdapter.setItems(items);
                mBinding.summary.setText(getString(R.string.library_summary, items.size()));
                mBinding.summary.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
                mBinding.progressLayout.showContent(true, items.size());
                updateScrapeStatus();
            });
        });
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (event.getType() == RefreshEvent.Type.HISTORY && mBinding != null) loadLibrary();
    }

    @Override
    public void onStart() {
        super.onStart();
        EventBus.getDefault().register(this);
    }

    @Override
    public void onStop() {
        EventBus.getDefault().unregister(this);
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mBinding == null || isHidden()) return;
        if (mResumedOnce) loadLibrary();
        else mResumedOnce = true;
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && mBinding != null) loadLibrary();
    }

    @Override
    public void onItemClick(LibraryItem item) {
        LibraryDetailActivity.start(requireActivity(), item);
    }

    @Override
    public void onItemLongClick(LibraryItem item) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.library_remove_title)
                .setMessage(R.string.library_remove_message)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    item.getHistory().delete();
                    LibraryRepository.forgetMetadata(item.getKey());
                    RefreshEvent.history();
                })
                .show();
    }

    @Override
    public void onItemBound(LibraryItem item) {
        if (!MediaMetadataSetting.isEnrichEnabled() || item.getMetadata() != null || !mRequestedMetadata.add(item.getKey())) return;
        Vod vod = item.toVod();
        if (MediaMetadataService.get().hasRecentPrefetch(vod)) return;
        MediaMetadataService.get().markPrefetchAttempt(vod);
        mPrefetching.add(item.getKey());
        updateScrapeStatus();
        MediaMetadataService.get().prefetch(vod, new MediaMetadataService.Callback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata) {
                if (metadata == null) return;
                // 详情页手动改选会向仓库写入新资料，晚到的旧预取不得覆盖它
                MediaMetadata remembered = LibraryRepository.rememberedMetadata(item.getKey());
                if (remembered != null && (!sameMetadataIdentity(remembered, metadata) || remembered.getFetchedAt() >= metadata.getFetchedAt())) return;
                LibraryRepository.rememberMetadata(item.getKey(), metadata);
                if (mBinding == null || mAdapter == null) return;
                mAdapter.updateMetadata(item.getKey(), metadata);
            }

            @Override
            public void onComplete() {
                // 条目级尝试标记已在发起时写入，避免未命中或失败条目在重绑/返回时持续重试浪费接口
                finishPrefetch(item);
            }
        }, mMetadataTag);
    }

    private void finishPrefetch(LibraryItem item) {
        if (!mPrefetching.remove(item.getKey())) return;
        if (mBinding != null) updateScrapeStatus();
    }

    private void updateScrapeStatus() {
        if (mBinding == null) return;
        mBinding.scrapeStatus.setVisibility(mPrefetching.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** 同一来源与季号的资料才算同一条目，用于避免不同候选的旧预取覆盖新选择。 */
    private static boolean sameMetadataIdentity(MediaMetadata first, MediaMetadata second) {
        return TextUtils.equals(first.getProvider(), second.getProvider())
                && TextUtils.equals(first.getExternalId(), second.getExternalId())
                && first.getSeason() == second.getSeason();
    }

    @Override
    public void onDestroyView() {
        mGeneration++;
        MediaMetadataService.get().cancel(mMetadataTag);
        mRequestedMetadata.clear();
        mPrefetching.clear();
        mBinding = null;
        mAdapter = null;
        super.onDestroyView();
    }
}
