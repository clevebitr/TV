package com.fongmi.android.tv.ui.fragment;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.databinding.FragmentSettingDecodeBinding;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.utils.ResUtil;

public class SettingDecodeFragment extends BaseFragment {

    private FragmentSettingDecodeBinding mBinding;

    public static SettingDecodeFragment newInstance() {
        return new SettingDecodeFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingDecodeBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        ResUtil.capContentWidth(mBinding.getRoot());
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.aac.setOnSwitchChangedListener(this::setAAC);
        mBinding.tunnel.setOnSwitchChangedListener(this::setTunnel);
        mBinding.audioPrefer.setOnSwitchChangedListener(this::setAudioPrefer);
        mBinding.videoPrefer.setOnSwitchChangedListener(this::setVideoPrefer);
        mBinding.dv7Fallback.setOnSwitchChangedListener(this::setDv7HevcFallback);
        mBinding.audioPassThrough.setOnSwitchChangedListener(this::setAudioPassThrough);
    }

    private void refresh() {
        mBinding.aac.setChecked(PlayerSetting.isPreferAAC());
        mBinding.tunnel.setChecked(PlayerSetting.isTunnel());
        mBinding.audioPrefer.setChecked(PlayerSetting.isAudioPrefer());
        mBinding.videoPrefer.setChecked(PlayerSetting.isVideoPrefer());
        mBinding.dv7Fallback.setChecked(PlayerSetting.isDv7HevcFallback());
        mBinding.audioPassThrough.setChecked(PlayerSetting.isAudioPassThrough());
    }

    private void setTunnel(boolean checked) {
        if (PlayerSetting.isMpv()) {
            mBinding.tunnel.setChecked(PlayerSetting.isTunnel());
            return;
        }
        PlayerSetting.putTunnel(checked);
    }

    private void setAudioPassThrough(boolean checked) {
        PlayerSetting.putAudioPassThrough(checked);
    }

    private void setAudioPrefer(boolean checked) {
        PlayerSetting.putAudioPrefer(checked);
    }

    private void setVideoPrefer(boolean checked) {
        PlayerSetting.putVideoPrefer(checked);
    }

    private void setDv7HevcFallback(boolean checked) {
        PlayerSetting.putDv7HevcFallback(checked);
    }

    private void setAAC(boolean checked) {
        PlayerSetting.putPreferAAC(checked);
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) refresh();
    }
}
