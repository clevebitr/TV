package com.fongmi.android.tv.ui.fragment;

import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSingleInputBinding;
import com.fongmi.android.tv.databinding.FragmentSettingMetadataBinding;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.function.Consumer;

public class SettingMetadataFragment extends BaseFragment {

    private FragmentSettingMetadataBinding mBinding;

    public static SettingMetadataFragment newInstance() {
        return new SettingMetadataFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingMetadataBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.enrich.setOnSwitchChangedListener(checked -> {
            MediaMetadataSetting.putEnrichEnabled(checked);
            refresh();
        });
        mBinding.override.setOnSwitchChangedListener(MediaMetadataSetting::putOverride);
        mBinding.translate.setOnSwitchChangedListener(checked -> {
            MediaMetadataSetting.putTranslateEnabled(checked);
            MediaMetadataService.get().clearCache();
        });
        mBinding.tmdb.setOnSwitchChangedListener(MediaMetadataSetting::putTmdbEnabled);
        mBinding.omdb.setOnSwitchChangedListener(MediaMetadataSetting::putOmdbEnabled);
        mBinding.bangumi.setOnSwitchChangedListener(MediaMetadataSetting::putBangumiEnabled);
        mBinding.anilist.setOnSwitchChangedListener(MediaMetadataSetting::putAniListEnabled);
        mBinding.tvmaze.setOnSwitchChangedListener(MediaMetadataSetting::putTvMazeEnabled);
        mBinding.wikidata.setOnSwitchChangedListener(MediaMetadataSetting::putWikidataEnabled);
        mBinding.douban.setOnSwitchChangedListener(MediaMetadataSetting::putDoubanEnabled);
        mBinding.tmdbKey.setOnClickListener(this::onTmdbKey);
        mBinding.omdbKey.setOnClickListener(this::onOmdbKey);
        mBinding.cacheDays.setOnClickListener(this::onCacheDays);
        mBinding.clearCache.setOnClickListener(this::onClearCache);
    }

    private void refresh() {
        mBinding.enrich.setChecked(MediaMetadataSetting.isEnrichEnabled());
        mBinding.override.setChecked(MediaMetadataSetting.isOverride());
        mBinding.translate.setChecked(MediaMetadataSetting.isTranslateEnabled());
        mBinding.tmdb.setChecked(MediaMetadataSetting.isTmdbEnabled());
        mBinding.omdb.setChecked(MediaMetadataSetting.isOmdbEnabled());
        mBinding.bangumi.setChecked(MediaMetadataSetting.isBangumiEnabled());
        mBinding.anilist.setChecked(MediaMetadataSetting.isAniListEnabled());
        mBinding.tvmaze.setChecked(MediaMetadataSetting.isTvMazeEnabled());
        mBinding.wikidata.setChecked(MediaMetadataSetting.isWikidataEnabled());
        mBinding.douban.setChecked(MediaMetadataSetting.isDoubanEnabled());
        mBinding.tmdbKey.setValue(MediaMetadataSetting.getTmdbKey().isEmpty() ? getString(R.string.metadata_tmdb_key_empty) : getString(R.string.metadata_tmdb_key_set));
        mBinding.omdbKey.setValue(MediaMetadataSetting.getOmdbKey().isEmpty() ? getString(R.string.metadata_omdb_key_empty) : getString(R.string.metadata_omdb_key_set));
        mBinding.cacheDays.setValue(getString(R.string.metadata_cache_days_value, MediaMetadataSetting.getCacheDays()));
    }

    private void onTmdbKey(View view) {
        editKey(R.string.metadata_tmdb_key, R.string.metadata_tmdb_key_hint, MediaMetadataSetting.getTmdbKey(), key -> {
            MediaMetadataSetting.putTmdbKey(key);
            MediaMetadataService.get().clearCache();
        });
    }

    private void onOmdbKey(View view) {
        editKey(R.string.metadata_omdb_key, R.string.metadata_omdb_key_hint, MediaMetadataSetting.getOmdbKey(), key -> {
            MediaMetadataSetting.putOmdbKey(key);
            MediaMetadataService.get().clearCache();
        });
    }

    private void editKey(int titleRes, int hintRes, String key, Consumer<String> setter) {
        DialogSingleInputBinding binding = DialogSingleInputBinding.inflate(getLayoutInflater());
        binding.input.setHint(hintRes);
        binding.input.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        binding.text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        binding.text.setText(key);
        binding.text.setSelection(TextUtils.isEmpty(key) ? 0 : key.length());
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(titleRes)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    CharSequence text = binding.text.getText();
                    setter.accept(text == null ? "" : text.toString());
                    refresh();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void onCacheDays(View view) {
        DialogSingleInputBinding binding = DialogSingleInputBinding.inflate(getLayoutInflater());
        binding.input.setHint(R.string.metadata_cache_days_hint);
        binding.text.setInputType(InputType.TYPE_CLASS_NUMBER);
        binding.text.setText(String.valueOf(MediaMetadataSetting.getCacheDays()));
        binding.text.setSelection(binding.text.length());
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.metadata_cache_days)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    CharSequence text = binding.text.getText();
                    int days = MediaMetadataSetting.DEFAULT_CACHE_DAYS;
                    try {
                        days = Integer.parseInt(text == null ? "" : text.toString().trim());
                    } catch (Throwable ignored) {
                    }
                    MediaMetadataSetting.putCacheDays(days);
                    refresh();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void onClearCache(View view) {
        MediaMetadataService.get().clearCache();
        Notify.show(R.string.metadata_cache_cleared);
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) refresh();
    }
}
