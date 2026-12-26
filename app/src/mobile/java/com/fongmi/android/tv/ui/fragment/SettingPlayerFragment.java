package com.fongmi.android.tv.ui.fragment;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.FragmentSettingPlayerBinding;
import com.fongmi.android.tv.impl.BufferListener;
import com.fongmi.android.tv.impl.UaListener;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.BufferDialog;
import com.fongmi.android.tv.ui.dialog.UaDialog;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class SettingPlayerFragment extends BaseFragment implements UaListener, BufferListener {

    private FragmentSettingPlayerBinding mBinding;
    private String[] background;

    public static SettingPlayerFragment newInstance() {
        return new SettingPlayerFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingPlayerBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        mBinding.adblock.setChecked(Setting.isAdblock());
        mBinding.gestureSwitch.setChecked(PlayerSetting.isGestureSwitch());
        mBinding.seekTapSwitch.setChecked(PlayerSetting.isSeekTapSwitch());
        mBinding.autoNext.setChecked(PlayerSetting.isAutoNext());
        mBinding.rememberQuality.setChecked(PlayerSetting.isRememberQuality());
        mBinding.buffer.setValue(String.valueOf(PlayerSetting.getBuffer()));
        mBinding.background.setValue((background = ResUtil.getStringArray(R.array.select_background))[PlayerSetting.getBackground()]);
    }

    @Override
    protected void initEvent() {
        mBinding.output.setOnClickListener(this::onOutput);
        mBinding.preload.setOnClickListener(this::onPreload);
        mBinding.background.setOnClickListener(this::onBackground);
        mBinding.buffer.setOnClickListener(this::onBuffer);
        mBinding.adblock.setOnSwitchChangedListener(this::setAdblock);
        mBinding.gestureSwitch.setOnSwitchChangedListener(this::setGestureSwitch);
        mBinding.seekTapSwitch.setOnSwitchChangedListener(this::setSeekTapSwitch);
        mBinding.autoNext.setOnSwitchChangedListener(checked -> PlayerSetting.putAutoNext(checked));
        mBinding.rememberQuality.setOnSwitchChangedListener(checked -> PlayerSetting.putRememberQuality(checked));
        mBinding.ua.setOnClickListener(this::onUa);
        mBinding.metadata.setOnClickListener(this::onMetadata);
    }

    private void onBuffer(View view) {
        BufferDialog.show(this);
    }

    @Override
    public void setBuffer(int times) {
        mBinding.buffer.setValue(String.valueOf(times));
        PlayerSetting.putBuffer(times);
    }

    private void onBackground(View view) {
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.player_background).setNegativeButton(R.string.dialog_negative, null).setSingleChoiceItems(background, PlayerSetting.getBackground(), (dialog, which) -> {
            mBinding.background.setValue(background[which]);
            PlayerSetting.putBackground(which);
            dialog.dismiss();
        }).show();
    }

    private void setAdblock(boolean checked) {
        Setting.putAdblock(checked);
    }

    private void setGestureSwitch(boolean checked) {
        PlayerSetting.putGestureSwitch(checked);
    }

    private void setSeekTapSwitch(boolean checked) {
        PlayerSetting.putSeekTapSwitch(checked);
    }

    private void onPreload(View view) {
        ((HomeActivity) requireActivity()).change(4);
    }

    private void onOutput(View view) {
        ((HomeActivity) requireActivity()).change(5);
    }

    private void onUa(View view) {
        UaDialog.show(this);
    }

    private void onMetadata(View view) {
        ((HomeActivity) requireActivity()).change(7);
    }

    @Override
    public void setUa(String ua) {
        Setting.putUa(ua);
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) initView();
    }
}
