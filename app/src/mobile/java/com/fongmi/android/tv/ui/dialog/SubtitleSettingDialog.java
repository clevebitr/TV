package com.fongmi.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.databinding.DialogSubtitleSettingBinding;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.utils.Util;

/** 字幕样式设置抽屉，供手机播放页叠加层入口打开。 */
public final class SubtitleSettingDialog {

    public static SubtitleSettingDialog create() {
        return new SubtitleSettingDialog();
    }

    public void show(FragmentActivity activity) {
        FragmentManager manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        for (Fragment fragment : manager.getFragments()) if (fragment instanceof BottomSheet || fragment instanceof SideSheet) return;
        DialogFragment dialog = Util.isFullscreenLand(activity) || Util.isLeanback() ? new SideSheet() : new BottomSheet();
        dialog.show(manager, null);
    }

    public static final class BottomSheet extends BaseBottomSheetDialog {

        private DialogSubtitleSettingBinding binding;

        @Override
        protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
            return binding = DialogSubtitleSettingBinding.inflate(inflater, container, false);
        }

        @Override
        protected void initView() {
            new SubtitleSettingPanel(binding, (PlaybackActivity) requireActivity()).bind();
        }

        @Override
        public void onDestroyView() {
            binding = null;
            super.onDestroyView();
        }
    }

    public static final class SideSheet extends BaseSideSheetDialog {

        private DialogSubtitleSettingBinding binding;

        @Override
        protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
            return binding = DialogSubtitleSettingBinding.inflate(inflater, container, false);
        }

        @Override
        protected void initView() {
            new SubtitleSettingPanel(binding, (PlaybackActivity) requireActivity()).bind();
        }

        @Override
        public void onDestroyView() {
            binding = null;
            super.onDestroyView();
        }
    }
}
