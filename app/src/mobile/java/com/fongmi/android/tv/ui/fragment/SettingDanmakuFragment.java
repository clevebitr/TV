package com.fongmi.android.tv.ui.fragment;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.FragmentSettingDanmakuBinding;
import com.fongmi.android.tv.impl.DanmakuListener;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.DanmakuApiDialog;
import com.fongmi.android.tv.ui.dialog.DanmakuSettingDialog;
import com.fongmi.android.tv.utils.ResUtil;

/** 移动端弹幕设置页。 */
public class SettingDanmakuFragment extends BaseFragment implements DanmakuListener {

    private FragmentSettingDanmakuBinding mBinding;

    public static SettingDanmakuFragment newInstance() {
        return new SettingDanmakuFragment();
    }

    private String getApiStatus() {
        return getString(TextUtils.isEmpty(DanmakuSetting.getEffectiveApiUrl()) ? R.string.none : R.string.yes);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingDanmakuBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        ResUtil.capContentWidth(mBinding.getRoot());
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.danmakuLoad.setOnSwitchChangedListener(this::setDanmakuLoad);
        mBinding.danmakuApi.setOnClickListener(view -> DanmakuApiDialog.show(this));
        mBinding.danmakuAuto.setOnSwitchChangedListener(this::setDanmakuAuto);
        mBinding.danmakuSpider.setOnSwitchChangedListener(this::setDanmakuSpider);
        mBinding.danmakuStyle.setOnClickListener(view -> DanmakuSettingDialog.create().show(requireActivity()));
    }

    private void refresh() {
        mBinding.danmakuLoad.setChecked(DanmakuSetting.isLoad());
        mBinding.danmakuApi.setValue(getApiStatus());
        mBinding.danmakuAuto.setChecked(DanmakuSetting.isAuto());
        mBinding.danmakuSpider.setChecked(DanmakuSetting.isSpiderFirst());
        updateVisibility();
    }

    private void updateVisibility() {
        boolean load = DanmakuSetting.isLoad();
        boolean hasApi = !TextUtils.isEmpty(DanmakuSetting.getEffectiveApiUrl());
        mBinding.danmakuApi.setVisibility(load ? View.VISIBLE : View.GONE);
        mBinding.danmakuAuto.setVisibility(load && hasApi ? View.VISIBLE : View.GONE);
        mBinding.danmakuSpider.setVisibility(load && hasApi && DanmakuSetting.isAuto() ? View.VISIBLE : View.GONE);
        mBinding.danmakuStyle.setVisibility(load ? View.VISIBLE : View.GONE);
    }

    private void setDanmakuLoad(boolean checked) {
        DanmakuSetting.putLoad(checked);
        updateVisibility();
    }

    private void setDanmakuAuto(boolean checked) {
        DanmakuSetting.putAuto(checked);
        updateVisibility();
    }

    private void setDanmakuSpider(boolean checked) {
        DanmakuSetting.putSpiderFirst(checked);
    }

    @Override
    public void setDanmakuApi(String url) {
        DanmakuSetting.putApiUrl(url);
        mBinding.danmakuApi.setValue(getApiStatus());
        updateVisibility();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && mBinding != null) refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mBinding != null) refresh();
    }
}
