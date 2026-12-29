package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityLogBinding;
import com.fongmi.android.tv.log.LogEntry;
import com.fongmi.android.tv.log.LogExporter;
import com.fongmi.android.tv.log.LogFilter;
import com.fongmi.android.tv.log.LogStore;
import com.fongmi.android.tv.setting.LogSetting;
import com.fongmi.android.tv.ui.adapter.LogEntryAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.utils.Task;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** 手机端应用日志查看器与管理导出页。 */
public class LogActivity extends BaseActivity {

    private static final char[] LEVEL_VALUES = {'V', 'D', 'I', 'W', 'E'};

    private ActivityLogBinding mBinding;
    private LogEntryAdapter mAdapter;
    private Chip[] mLevelChips;
    private boolean mPaused;
    private boolean mExporting;
    private boolean mUpdatingChips;
    private final AtomicBoolean mRefreshPending = new AtomicBoolean();
    private final Runnable mRefresh = () -> {
        mRefreshPending.set(false);
        if (!mPaused) render();
    };
    private final Runnable mSearch = () -> render();
    private final LogStore.Listener mListener = this::scheduleRefresh;

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LogActivity.class));
    }

    private void scheduleRefresh() {
        if (mPaused) return;
        if (mRefreshPending.compareAndSet(false, true)) App.post(mRefresh, 150);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityLogBinding.inflate(getLayoutInflater());
    }

    @Override
    public void setSupportActionBar(@Nullable Toolbar toolbar) {
        super.setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setSupportActionBar(mBinding.toolbar);
        mBinding.logList.setLayoutManager(new LinearLayoutManager(this));
        mBinding.logList.setItemAnimator(null);
        mBinding.logList.setAdapter(mAdapter = new LogEntryAdapter());
        mLevelChips = new Chip[]{mBinding.levelV, mBinding.levelD, mBinding.levelI, mBinding.levelW, mBinding.levelE};
        mBinding.levelAll.setChecked(true);
        mBinding.follow.setChecked(true);
        mBinding.record.setChecked(LogSetting.isRecordEnabled());
        LogStore.get().init();
        LogStore.get().addListener(mListener);
        updatePauseAction();
        render();
    }

    @Override
    protected void initEvent() {
        mBinding.search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                App.post(mSearch, 150);
            }
        });
        setupLevelChips();
        mBinding.toolbar.setOnMenuItemClickListener(this::onMenuItemClick);
        mBinding.follow.setOnCheckedChangeListener((button, checked) -> {
            if (checked) render();
        });
        mBinding.record.setOnCheckedChangeListener((button, checked) -> {
            LogSetting.putRecordEnabled(checked);
            if (checked) LogStore.get().init();
        });
        mBinding.nowrap.setOnCheckedChangeListener((button, checked) -> {
            mAdapter.setNowrap(checked);
            if (mBinding.follow.isChecked() && mAdapter.getItemCount() > 0) mBinding.logList.scrollToPosition(mAdapter.getItemCount() - 1);
        });
        mBinding.logList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) mBinding.follow.setChecked(false);
            }
        });
    }

    private String query() {
        CharSequence text = mBinding.search.getText();
        return text == null ? "" : text.toString();
    }

    private void setupLevelChips() {
        mBinding.levelAll.setOnCheckedChangeListener((button, checked) -> onAllLevelsChanged(checked));
        for (Chip chip : mLevelChips) chip.setOnCheckedChangeListener((button, checked) -> onLevelChanged());
    }

    private void onAllLevelsChanged(boolean checked) {
        if (mUpdatingChips) return;
        if (!checked) {
            mUpdatingChips = true;
            mBinding.levelAll.setChecked(true);
            mUpdatingChips = false;
            return;
        }
        mUpdatingChips = true;
        for (Chip chip : mLevelChips) chip.setChecked(false);
        mUpdatingChips = false;
        render();
    }

    private void onLevelChanged() {
        if (mUpdatingChips) return;
        mUpdatingChips = true;
        boolean any = false;
        for (Chip chip : mLevelChips) {
            if (chip.isChecked()) {
                any = true;
                break;
            }
        }
        mBinding.levelAll.setChecked(!any);
        mUpdatingChips = false;
        render();
    }

    private Set<Character> selectedLevels() {
        Set<Character> levels = new HashSet<>();
        for (int i = 0; i < mLevelChips.length; i++) if (mLevelChips[i].isChecked()) levels.add(LEVEL_VALUES[i]);
        return levels.isEmpty() ? Collections.emptySet() : levels;
    }

    private void render() {
        if (mBinding == null || mAdapter == null) return;
        Set<Character> levels = selectedLevels();
        List<LogEntry> all = LogStore.get().entries();
        List<LogEntry> visible = LogFilter.apply(all, query(), levels);
        mAdapter.setItems(visible);
        boolean filtered = !query().trim().isEmpty() || !levels.isEmpty();
        mBinding.empty.setText(filtered && !all.isEmpty() ? R.string.log_no_matches : R.string.log_empty);
        mBinding.empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        mBinding.summary.setText(getString(R.string.log_summary, visible.size(), all.size(), LogStore.MAX_FILES));
        if (mBinding.follow.isChecked() && !visible.isEmpty()) mBinding.logList.scrollToPosition(visible.size() - 1);
    }

    private boolean onMenuItemClick(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.pause) {
            togglePause();
            return true;
        }
        if (id == R.id.clear) {
            confirmClear();
            return true;
        }
        if (id == R.id.export) {
            export();
            return true;
        }
        if (id == R.id.share) {
            share();
            return true;
        }
        return false;
    }

    private void togglePause() {
        mPaused = !mPaused;
        updatePauseAction();
        if (!mPaused) render();
    }

    private void updatePauseAction() {
        if (mBinding == null) return;
        MenuItem item = mBinding.toolbar.getMenu().findItem(R.id.pause);
        if (item == null) return;
        item.setIcon(mPaused ? R.drawable.ic_action_play : R.drawable.ic_action_pause);
        item.setTitle(mPaused ? R.string.log_resume : R.string.log_pause);
    }

    private void confirmClear() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.log_clear_title)
                .setMessage(R.string.log_clear_message)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    LogStore.get().clear();
                    render();
                })
                .show();
    }

    private void updateActions() {
        if (mBinding == null) return;
        MenuItem export = mBinding.toolbar.getMenu().findItem(R.id.export);
        if (export != null) export.setEnabled(!mExporting);
        MenuItem share = mBinding.toolbar.getMenu().findItem(R.id.share);
        if (share != null) share.setEnabled(!mExporting);
    }

    private void export() {
        if (mExporting) return;
        mExporting = true;
        updateActions();
        Task.execute(() -> {
            try {
                String path = FileUtil.saveTextToDownloads(LogExporter.fileName(), LogExporter.report());
                App.post(() -> finishAction(ResUtil.getString(R.string.log_export_success, path)));
            } catch (IOException e) {
                String reason = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
                App.post(() -> finishAction(ResUtil.getString(R.string.log_export_failed, reason)));
            }
        });
    }

    private void share() {
        if (mExporting) return;
        mExporting = true;
        updateActions();
        Task.execute(() -> {
            try {
                File file = LogExporter.writeShareFile();
                App.post(() -> shareFile(file));
            } catch (IOException e) {
                String reason = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
                App.post(() -> finishAction(ResUtil.getString(R.string.log_export_failed, reason)));
            }
        });
    }

    private void shareFile(File file) {
        mExporting = false;
        updateActions();
        if (isFinishing() || isDestroyed()) return;
        Uri uri;
        try {
            uri = FileUtil.getShareUri(file);
        } catch (IllegalArgumentException e) {
            Notify.show(R.string.log_share_failed);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.setting_log));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.log_share)));
        } catch (ActivityNotFoundException e) {
            Notify.show(R.string.log_share_failed);
        }
    }

    private void finishAction(String message) {
        mExporting = false;
        updateActions();
        Notify.show(message);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackInvoked();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        App.removeCallbacks(mRefresh, mSearch);
        LogStore.get().removeListener(mListener);
        mBinding = null;
        mAdapter = null;
        super.onDestroy();
    }
}
