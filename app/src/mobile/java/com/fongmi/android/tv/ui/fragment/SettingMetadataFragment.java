package com.fongmi.android.tv.ui.fragment;

import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSingleInputBinding;
import com.fongmi.android.tv.databinding.FragmentSettingMetadataBinding;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.library.LibraryRepository;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.function.Consumer;

public class SettingMetadataFragment extends BaseFragment {

    private FragmentSettingMetadataBinding mBinding;
    private boolean mClearingCache;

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
            clearMetadataCache(null);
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
        boolean tmdbKeyMissing = MediaMetadataSetting.getTmdbKey().isEmpty();
        boolean omdbKeyMissing = MediaMetadataSetting.getOmdbKey().isEmpty();
        mBinding.enrich.setChecked(MediaMetadataSetting.isEnrichEnabled());
        mBinding.override.setChecked(MediaMetadataSetting.isOverride());
        mBinding.translate.setChecked(MediaMetadataSetting.isTranslateEnabled());
        mBinding.tmdb.setChecked(MediaMetadataSetting.isTmdbEnabled());
        mBinding.tmdb.setSummary(tmdbKeyMissing ? getString(R.string.metadata_source_needs_key) : "");
        mBinding.omdb.setChecked(MediaMetadataSetting.isOmdbEnabled());
        mBinding.omdb.setSummary(omdbKeyMissing ? getString(R.string.metadata_source_needs_key) : "");
        mBinding.bangumi.setChecked(MediaMetadataSetting.isBangumiEnabled());
        mBinding.anilist.setChecked(MediaMetadataSetting.isAniListEnabled());
        mBinding.tvmaze.setChecked(MediaMetadataSetting.isTvMazeEnabled());
        mBinding.wikidata.setChecked(MediaMetadataSetting.isWikidataEnabled());
        mBinding.douban.setChecked(MediaMetadataSetting.isDoubanEnabled());
        mBinding.tmdbKey.setValue(tmdbKeyMissing ? getString(R.string.metadata_tmdb_key_empty) : getString(R.string.metadata_tmdb_key_set));
        mBinding.omdbKey.setValue(omdbKeyMissing ? getString(R.string.metadata_omdb_key_empty) : getString(R.string.metadata_omdb_key_set));
        mBinding.cacheDays.setValue(getString(R.string.metadata_cache_days_value, MediaMetadataSetting.getCacheDays()));
        updateClearCacheState();
    }

    private void onTmdbKey(View view) {
        editKey(R.string.metadata_tmdb_key, R.string.metadata_tmdb_key_hint, MediaMetadataSetting.getTmdbKey(), key -> {
            MediaMetadataSetting.putTmdbKey(key);
            clearMetadataCache(null);
        });
    }

    private void onOmdbKey(View view) {
        editKey(R.string.metadata_omdb_key, R.string.metadata_omdb_key_hint, MediaMetadataSetting.getOmdbKey(), key -> {
            MediaMetadataSetting.putOmdbKey(key);
            clearMetadataCache(null);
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
        AlertDialog dialog = new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.metadata_cache_days)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.dialog_positive, null)
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String raw = binding.text.getText() == null ? "" : binding.text.getText().toString().trim();
            if (raw.isEmpty()) {
                binding.input.setError(getString(R.string.metadata_cache_days_invalid));
                return;
            }
            int days;
            try {
                days = Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                binding.input.setError(getString(R.string.metadata_cache_days_invalid));
                return;
            }
            if (days < MediaMetadataSetting.MIN_CACHE_DAYS || days > MediaMetadataSetting.MAX_CACHE_DAYS) {
                binding.input.setError(getString(R.string.metadata_cache_days_range));
                return;
            }
            binding.input.setError(null);
            MediaMetadataSetting.putCacheDays(days);
            refresh();
            dialog.dismiss();
        });
    }

    private void onClearCache(View view) {
        if (mClearingCache) return;
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.metadata_cache_clear_title)
                .setMessage(R.string.metadata_cache_clear_message)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.metadata_cache_clear_confirm, (dialog, which) -> clearMetadataCache(() -> Notify.show(R.string.metadata_cache_cleared)))
                .show();
    }

    private void updateClearCacheState() {
        if (mBinding == null) return;
        mBinding.clearCache.setEnabled(!mClearingCache);
        mBinding.clearCache.setAlpha(mClearingCache ? 0.5f : 1f);
    }

    /** 后台清空资料缓存，完成后清理影视库进程内缓存并通知页面刷新，避免继续显示旧资料。 */
    private void clearMetadataCache(@Nullable Runnable afterClear) {
        if (mClearingCache) return;
        mClearingCache = true;
        updateClearCacheState();
        MediaMetadataService.get().clearCache(() -> {
            mClearingCache = false;
            if (getView() != null) updateClearCacheState();
            LibraryRepository.clearMemoryMetadata();
            RefreshEvent.history();
            if (afterClear != null) afterClear.run();
        });
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) refresh();
    }
}
