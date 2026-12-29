package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.databinding.DialogDanmakuBinding;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.ui.adapter.DanmakuAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.FileChooser;

/** 播放页弹幕选择、本地文件与搜索入口。 */
public final class DanmakuDialog extends BaseBottomSheetDialog implements DanmakuAdapter.OnClickListener {

    private final DanmakuAdapter adapter;
    private DialogDanmakuBinding binding;
    private PlayerManager player;

    public static DanmakuDialog create() {
        return new DanmakuDialog();
    }

    public DanmakuDialog() {
        this.adapter = new DanmakuAdapter(this);
    }

    public DanmakuDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public void show(FragmentActivity activity) {
        if (activity.getSupportFragmentManager().isStateSaved()) return;
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof DanmakuDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogDanmakuBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        player = DanmakuSettingDialog.resolvePlayer(this, player);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(adapter);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        if (player == null) {
            binding.search.setVisibility(View.GONE);
            return;
        }
        adapter.addAll(player.getDanmakus());
        binding.recycler.post(() -> {
            if (binding == null) return;
            binding.recycler.scrollToPosition(adapter.getSelected());
        });
        binding.recycler.setVisibility(adapter.getItemCount() == 0 ? View.GONE : View.VISIBLE);
        binding.search.setVisibility(player.getMetadata() == null || DanmakuSetting.getEffectiveApiUrl().isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void initEvent() {
        binding.search.setOnClickListener(this::onSearch);
        binding.choose.setOnClickListener(this::onChoose);
        binding.setting.setOnClickListener(this::onSetting);
    }

    private void onSearch(View view) {
        if (player == null) return;
        DanmakuSearchDialog.create().player(player).show(requireActivity());
        dismiss();
    }

    private void onChoose(View view) {
        if (player == null) return;
        if (player.isPlaying()) {
            pausedForPick = true;
            player.pause();
        }
        FileChooser.from(launcher).show(new String[]{"text/*"});
    }

    private void onSetting(View view) {
        if (player == null) return;
        DanmakuSettingDialog.create().player(player).show(requireActivity());
        dismiss();
    }

    @Override
    public void onItemClick(Danmaku item) {
        if (player == null) {
            dismiss();
            return;
        }
        player.setDanmaku(item.isSelected() ? Danmaku.empty() : item);
        dismiss();
    }

    @Override
    public void onDestroyView() {
        binding = null;
        player = null;
        super.onDestroyView();
    }

    private boolean pausedForPick;

    private final ActivityResultLauncher<Intent> launcher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        PlayerManager target = pausedForPick ? player : null;
        if (pausedForPick) {
            pausedForPick = false;
            if (target != null && !target.isReleased()) target.play();
        }
        if (player == null || result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) return;
        FileChooser.getFileUri(result, uri -> {
            if (player == null) return;
            player.setDanmaku(Danmaku.from(uri.toString()));
            dismiss();
        });
    });
}
