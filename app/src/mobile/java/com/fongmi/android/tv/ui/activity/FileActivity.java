package com.fongmi.android.tv.ui.activity;

import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;
import androidx.window.core.layout.WindowWidthSizeClass;

import com.fongmi.android.tv.databinding.ActivityFileBinding;
import com.fongmi.android.tv.ui.adapter.FileAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.github.catvod.utils.Path;

import java.io.File;

public class FileActivity extends BaseActivity implements FileAdapter.OnClickListener {

    private ActivityFileBinding mBinding;
    private FileAdapter mAdapter;
    private File dir;
    private int mColumn;

    private boolean isRoot() {
        return Path.root().equals(dir);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityFileBinding.inflate(getLayoutInflater());
    }

    @Override
    public void setSupportActionBar(@Nullable Toolbar toolbar) {
        super.setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("");
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setSupportActionBar(mBinding.toolbar);
        setRecyclerView();
        checkPermission();
    }

    private void setRecyclerView() {
        mColumn = getColumn();
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setLayoutManager(new GridLayoutManager(this, mColumn));
        mBinding.recycler.setAdapter(mAdapter = new FileAdapter(this));
    }

    private int getAdaptiveWidthDp() {
        int widthDp = getWindowWidthDp();
        if (widthDp <= 0) widthDp = getResources().getConfiguration().screenWidthDp;
        return widthDp > 0 ? widthDp : 360;
    }

    private int getColumn() {
        return Math.max(1, Math.round(getAdaptiveWidthDp() / 360f));
    }

    private void updateAdaptiveGrid() {
        if (mBinding == null || mAdapter == null) return;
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
    protected void onAdaptiveLayoutChanged(@NonNull WindowWidthSizeClass widthSizeClass) {
        updateAdaptiveGrid();
    }

    private void checkPermission() {
        PermissionUtil.requestFile(this, allGranted -> update(Path.root()));
    }

    private void update(File dir) {
        mBinding.recycler.scrollToPosition(0);
        mAdapter.addAll(Path.list(this.dir = dir));
        mBinding.title.setText(dir.getAbsolutePath());
        mBinding.progressLayout.showContent(true, mAdapter.getItemCount());
    }

    @Override
    public void onItemClick(File file) {
        if (file.isDirectory()) {
            update(file);
        } else {
            setResult(RESULT_OK, new Intent().setData(Uri.fromFile(file)));
            finish();
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) onBackInvoked();
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onBackInvoked() {
        if (isRoot()) {
            super.onBackInvoked();
        } else {
            update(dir.getParentFile());
        }
    }
}
