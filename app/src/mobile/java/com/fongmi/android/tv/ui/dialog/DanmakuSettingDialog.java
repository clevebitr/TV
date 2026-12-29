package com.fongmi.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.databinding.DialogDanmakuSettingBinding;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.utils.Util;

/** 弹幕设置面板的底部抽屉与侧边抽屉容器。 */
public final class DanmakuSettingDialog {

    private PlayerManager player;

    public static DanmakuSettingDialog create() {
        return new DanmakuSettingDialog();
    }

    public DanmakuSettingDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public void show(FragmentActivity activity) {
        FragmentManager manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        for (Fragment fragment : manager.getFragments()) if (fragment instanceof BottomSheet || fragment instanceof SideSheet) return;
        if (Util.isFullscreenLand(activity) || Util.isLeanback()) new SideSheet(player).show(manager, null);
        else new BottomSheet(player).show(manager, null);
    }

    private static DialogDanmakuSettingBinding inflate(LayoutInflater inflater, ViewGroup container) {
        return DialogDanmakuSettingBinding.inflate(inflater, container, false);
    }

    /** 重建后的弹幕对话框从宿主取回播放器，避免字段注入丢失后为空。 */
    static PlayerManager resolvePlayer(@Nullable Fragment fragment, @Nullable PlayerManager player) {
        if (player != null) return player;
        if (fragment != null && fragment.getActivity() instanceof PlaybackActivity activity) return activity.getPlaybackPlayer();
        return null;
    }

    public static final class BottomSheet extends BaseBottomSheetDialog {

        private DialogDanmakuSettingBinding binding;
        private PlayerManager player;

        public BottomSheet() {
        }

        BottomSheet(PlayerManager player) {
            this.player = player;
        }

        @Override
        protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
            return binding = DanmakuSettingDialog.inflate(inflater, container);
        }

        @Override
        protected void initView() {
            player = resolvePlayer(this, player);
            new DanmakuSettingPanel(binding, player).bind();
        }

        @Override
        public void onDestroyView() {
            binding = null;
            player = null;
            super.onDestroyView();
        }
    }

    public static final class SideSheet extends BaseSideSheetDialog {

        private DialogDanmakuSettingBinding binding;
        private PlayerManager player;

        public SideSheet() {
        }

        SideSheet(PlayerManager player) {
            this.player = player;
        }

        @Override
        protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
            return binding = DanmakuSettingDialog.inflate(inflater, container);
        }

        @Override
        protected void initView() {
            player = resolvePlayer(this, player);
            new DanmakuSettingPanel(binding, player).bind();
        }

        @Override
        public void onDestroyView() {
            binding = null;
            player = null;
            super.onDestroyView();
        }
    }
}
