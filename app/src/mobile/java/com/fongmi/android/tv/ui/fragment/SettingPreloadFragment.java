package com.fongmi.android.tv.ui.fragment;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.FragmentSettingPreloadBinding;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.PreloadDialog;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.ResUtil;

public class SettingPreloadFragment extends BaseFragment {

    private FragmentSettingPreloadBinding mBinding;

    public static SettingPreloadFragment newInstance() {
        return new SettingPreloadFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingPreloadBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        ResUtil.capContentWidth(mBinding.getRoot());
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.preload.setOnSwitchChangedListener(this::setPreload);
        mBinding.preloadNext.setOnSwitchChangedListener(this::setPreloadNext);
        mBinding.preloadDecoder.setOnSwitchChangedListener(this::setPreloadDecoder);
        mBinding.preloadSize.setOnClickListener(view -> PreloadDialog.show(this, PreloadDialog.SIZE));
        mBinding.preloadTime.setOnClickListener(view -> PreloadDialog.show(this, PreloadDialog.TIME));
        mBinding.preloadThread.setOnClickListener(view -> PreloadDialog.show(this, PreloadDialog.THREADS));
    }

    private void refresh() {
        mBinding.preload.setChecked(PreloadSetting.isEnabled());
        mBinding.preloadNext.setChecked(PreloadSetting.isNextEpisodeEnabled());
        mBinding.preloadDecoder.setChecked(PreloadSetting.isDecoderPrewarmingEnabled());
        setPreloadThreadsText();
        setPreloadSizeText();
        setPreloadTimeText();
        setVisible();
    }

    private void setVisible() {
        boolean preload = PreloadSetting.isEnabled();
        boolean exoPreload = preload && PlayerSetting.isExo();
        mBinding.preloadTime.setVisibility(preload ? View.VISIBLE : View.GONE);
        mBinding.preloadNext.setVisibility(preload ? View.VISIBLE : View.GONE);
        mBinding.preloadDecoder.setVisibility(exoPreload && PreloadSetting.isNextEpisodeEnabled() ? View.VISIBLE : View.GONE);
        mBinding.preloadSize.setVisibility(exoPreload ? View.VISIBLE : View.GONE);
        mBinding.preloadThread.setVisibility(exoPreload ? View.VISIBLE : View.GONE);
    }

    private void setPreload(boolean checked) {
        PreloadSetting.putEnabled(checked);
        setVisible();
    }

    private void setPreloadNext(boolean checked) {
        PreloadSetting.putNextEpisodeEnabled(checked);
        setVisible();
    }

    private void setPreloadDecoder(boolean checked) {
        PreloadSetting.putDecoderPrewarmingEnabled(checked);
    }

    public void setPreload(int type, int value) {
        if (type == PreloadDialog.THREADS) {
            PreloadSetting.putThreads(value);
            setPreloadThreadsText();
        } else if (type == PreloadDialog.SIZE) {
            PreloadSetting.putSizeMb(value);
            setPreloadSizeText();
        } else if (type == PreloadDialog.TIME) {
            PreloadSetting.putTimeSeconds(value);
            setPreloadTimeText();
        }
    }

    private void setPreloadSizeText() {
        mBinding.preloadSize.setValue(FileUtil.byteCountToDisplaySize(PreloadSetting.getSizeBytes()));
    }

    private void setPreloadTimeText() {
        mBinding.preloadTime.setValue(getString(R.string.player_preload_time_value, PreloadSetting.getTimeSeconds()));
    }

    private void setPreloadThreadsText() {
        mBinding.preloadThread.setValue(getString(R.string.player_preload_threads_value, PreloadSetting.getThreads()));
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) refresh();
    }
}
