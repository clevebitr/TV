package com.fongmi.android.tv.ui.activity;

import android.os.Bundle;
import android.text.TextUtils;

import androidx.appcompat.app.AlertDialog;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityCrashBinding;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Formatters;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Task;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Objects;

import cat.ereza.customactivityoncrash.CustomActivityOnCrash;

public class CrashActivity extends BaseActivity {

    private ActivityCrashBinding mBinding;

    @Override
    protected boolean customWall() {
        return false;
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityCrashBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCrash();
    }

    @Override
    protected void initEvent() {
        mBinding.details.setOnClickListener(v -> showError());
        mBinding.restart.setOnClickListener(v -> CustomActivityOnCrash.restartApplication(this, Objects.requireNonNull(CustomActivityOnCrash.getConfigFromIntent(getIntent()))));
        mBinding.export.setOnClickListener(v -> exportLog());
    }

    private void setCrash() {
        String log = CustomActivityOnCrash.getActivityLogFromIntent(getIntent());
        if (TextUtils.isEmpty(log)) return;
        String[] lines = log.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].isEmpty()) continue;
            if (lines[i].contains(HomeActivity.class.getSimpleName())) {
                Prefers.put("crash", true);
                break;
            }
        }
    }

    private void showError() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.crash_details_title)
                .setMessage(CustomActivityOnCrash.getAllErrorDetailsFromIntent(this, getIntent()))
                .setNeutralButton(R.string.crash_export, (dialog, which) -> exportLog())
                .setPositiveButton(R.string.crash_details_close, null)
                .show();
    }

    private void exportLog() {
        String log = CustomActivityOnCrash.getAllErrorDetailsFromIntent(this, getIntent());
        if (TextUtils.isEmpty(log)) log = CustomActivityOnCrash.getActivityLogFromIntent(getIntent());
        if (TextUtils.isEmpty(log)) {
            Notify.show(R.string.crash_export_empty);
            return;
        }
        String content = log;
        Task.execute(() -> {
            try {
                String path = FileUtil.saveTextToDownloads(getFileName(), content);
                App.post(() -> Notify.show(ResUtil.getString(R.string.crash_export_success, path)));
            } catch (IOException e) {
                String reason = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
                App.post(() -> Notify.show(ResUtil.getString(R.string.crash_export_failed, reason)));
            }
        });
    }

    private String getFileName() {
        return "tv-crash-" + Formatters.FILE_TIME.format(LocalDateTime.now()) + ".txt";
    }
}
