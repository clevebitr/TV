package com.fongmi.android.tv.ui.fragment;

import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.view.DisplayCutout;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentTypeBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.ui.adaptive.AdaptiveWindow;
import com.fongmi.android.tv.ui.activity.SearchActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.adapter.VodAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

public class TypeFragment extends BaseFragment implements CustomScroller.Callback, VodAdapter.OnClickListener, SwipeRefreshLayout.OnRefreshListener {

    private HashMap<String, String> mExtends;
    private FragmentTypeBinding mBinding;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private VodAdapter mAdapter;
    private int mColumn;
    private int[] mSpec;

    public static TypeFragment newInstance(String key, String typeId, Style style, HashMap<String, String> extend, boolean folder, int y) {
        Bundle args = new Bundle();
        args.putInt("y", y);
        args.putString("key", key);
        args.putString("typeId", typeId);
        args.putBoolean("folder", folder);
        args.putParcelable("style", style);
        args.putSerializable("extend", extend);
        TypeFragment fragment = new TypeFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private String getKey() {
        return getArguments().getString("key");
    }

    private String getTypeId() {
        return getArguments().getString("typeId");
    }

    private Style getStyle() {
        return isFolder() ? Style.list() : getSite().getStyle(getArguments().getParcelable("style"));
    }

    private HashMap<String, String> getExtend() {
        return (HashMap<String, String>) getArguments().getSerializable("extend");
    }

    private int getY() {
        return getArguments().getInt("y");
    }

    private boolean isFolder() {
        return getArguments().getBoolean("folder");
    }

    private boolean isHome() {
        return "home".equals(getTypeId());
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private FolderFragment getParent() {
        return (FolderFragment) getParentFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentTypeBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        mBinding.progressLayout.showProgress();
        mScroller = new CustomScroller(this);
        mExtends = getExtend();
        setRecyclerView();
        setViewModel();
        getVideo();
    }

    @Override
    protected void initEvent() {
        mBinding.swipeLayout.setOnRefreshListener(this);
        mBinding.recycler.addOnScrollListener(mScroller);
    }

    private void setRecyclerView() {
        mBinding.recycler.setTranslationY(-ResUtil.dp2px(getY()));
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) updateAdaptiveGrid();
        });
        setStyle(getStyle());
    }

    private void setStyle(Style style) {
        mColumn = getColumn(style);
        mSpec = getSpec(style, mColumn);
        mBinding.recycler.setAdapter(mAdapter = new VodAdapter(this, style, mSpec));
        mBinding.recycler.setLayoutManager(style.isList() ? new LinearLayoutManager(requireActivity()) : new GridLayoutManager(requireActivity(), mColumn));
    }

    private int getWindowWidthDp() {
        int widthDp = AdaptiveWindow.widthDp(requireActivity());
        if (widthDp <= 0) widthDp = getResources().getConfiguration().screenWidthDp;
        return widthDp > 0 ? widthDp : 360;
    }

    private int getColumn(Style style) {
        int base = Math.round(getWindowWidthDp() / 120f) + 2 - PlayerSetting.getSize();
        int column = Math.max(1, base);
        return style.isLand() ? Math.max(1, column - 1) : column;
    }

    private int[] getSpec(Style style, int column) {
        int widthPx = getContentWidthPx();
        int space = ResUtil.dp2px(requireContext(), 32) + ResUtil.dp2px(requireContext(), 16 * (column - 1));
        if (style.isOval()) space += ResUtil.dp2px(requireContext(), column * 16);
        int width = Math.max(1, (widthPx - space) / column);
        int height = Math.max(1, (int) (width / style.getRatio()));
        return new int[]{width, height};
    }

    private int getContentWidthPx() {
        int measured = mBinding == null ? 0 : mBinding.recycler.getWidth();
        if (measured > 0) return measured;
        int widthPx = Math.round(getWindowWidthDp() * getResources().getDisplayMetrics().density) - getCutout();
        View rail = requireActivity().findViewById(R.id.rail);
        if (rail != null && rail.getVisibility() == View.VISIBLE) {
            int railWidth = rail.getWidth() > 0 ? rail.getWidth() : ResUtil.dp2px(requireContext(), 80);
            widthPx -= railWidth;
        }
        return Math.max(1, widthPx);
    }

    private int getCutout() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0;
        DisplayCutout cutout = ResUtil.getDisplay(requireContext()).getCutout();
        if (cutout == null) return 0;
        return cutout.getSafeInsetLeft() | cutout.getSafeInsetRight();
    }

    private void updateAdaptiveGrid() {
        if (mBinding == null || mAdapter == null) return;
        Style style = mAdapter.getStyle();
        if (style.isList()) return;
        int column = getColumn(style);
        int[] spec = getSpec(style, column);
        if (mColumn == column && Arrays.equals(mSpec, spec)) return;
        mColumn = column;
        mSpec = spec;
        RecyclerView recycler = mBinding.recycler;
        if (!(recycler.getLayoutManager() instanceof GridLayoutManager manager)) return;
        int position = manager.findFirstVisibleItemPosition();
        View first = position == RecyclerView.NO_POSITION ? null : manager.findViewByPosition(position);
        int offset = first == null ? 0 : first.getTop() - recycler.getPaddingTop();
        manager.setSpanCount(column);
        mAdapter.setSize(spec);
        mAdapter.notifyItemRangeChanged(0, mAdapter.getItemCount());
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

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(getViewLifecycleOwner(), this::setAdapter);
    }

    private void getHome() {
        mAdapter.clear(() -> mViewModel.homeContent());
    }

    private void getVideo() {
        mScroller.reset();
        mAdapter.clear(() -> {
            if (!mBinding.swipeLayout.isRefreshing()) mBinding.progressLayout.showProgress();
            if (isHome()) setAdapter(getParent().getResult());
            else getVideo(getTypeId(), "1");
        });
    }

    private void getVideo(String typeId, String page) {
        mViewModel.categoryContent(getKey(), typeId, page, true, mExtends);
    }

    private void setAdapter(Result result) {
        boolean first = mScroller.first();
        int size = result.getList().size();
        mBinding.progressLayout.showContent(first, size);
        mBinding.swipeLayout.setRefreshing(false);
        mScroller.endLoading(result);
        if (size > 0) addVideo(result);
    }

    private void addVideo(Result result) {
        Style style = result.getVod().getStyle(getStyle());
        if (!style.equals(mAdapter.getStyle())) setStyle(style);
        mAdapter.addAll(result.getList(), this::checkMore);
    }

    private void checkMore() {
        mBinding.recycler.post(() -> {
            if (isHome()) return;
            mScroller.checkMore(mBinding.recycler);
        });
    }

    public void scrollToTop() {
        mBinding.recycler.smoothScrollToPosition(0);
    }

    public void setFilter(String key, Value value) {
        if (value.isSelected()) mExtends.put(key, value.getV());
        else mExtends.remove(key);
        onRefresh();
    }

    public List<Filter> getFilters() {
        return getParent().getType().getFilters().stream().map(this::copyFilter).toList();
    }

    private Filter copyFilter(Filter filter) {
        Filter copy = filter.copy();
        Value selected = mExtends.containsKey(copy.getKey()) ? Value.create(mExtends.get(copy.getKey())) : null;
        copy.getValue().forEach(value -> value.setSelected(value.equals(selected)));
        return copy;
    }

    @Override
    public void onRefresh() {
        if (isHome()) getHome();
        else getVideo();
    }

    @Override
    public boolean onLoadMore(String page) {
        if (isHome()) return false;
        getVideo(getTypeId(), page);
        return true;
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isAction()) {
            new ViewModelProvider(requireActivity()).get(SiteViewModel.class).action(getKey(), item.getAction());
        } else if (item.isFolder()) {
            getParent().openFolder(item.getId(), mExtends);
        } else {
            if (getSite().isIndex()) SearchActivity.start(requireActivity(), item.getName());
            else VideoActivity.start(requireActivity(), getKey(), item, isFolder() ? item.getName() : null);
        }
    }

    @Override
    public boolean onLongClick(Vod item) {
        if (item.isAction() || item.isFolder()) return false;
        SearchActivity.start(requireActivity(), item.getName());
        return true;
    }
}
