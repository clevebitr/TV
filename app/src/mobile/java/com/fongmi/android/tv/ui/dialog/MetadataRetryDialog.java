package com.fongmi.android.tv.ui.dialog;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.DialogMetadataRetryBinding;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.metadata.MetadataProviderInfo;
import com.fongmi.android.tv.ui.adapter.MetadataSourceAdapter;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 指定源重试面板：列出所有来源及可用状态，选中后只刷新该来源的资料。 */
public final class MetadataRetryDialog extends BaseAlertDialog implements MetadataSourceAdapter.OnClickListener {

    public interface Listener {
        void onMetadataRetryFrom(String providerId);
    }

    private DialogMetadataRetryBinding binding;
    private MetadataSourceAdapter adapter;
    private Listener listener;
    private Vod vod;

    public static MetadataRetryDialog create() {
        return new MetadataRetryDialog();
    }

    public MetadataRetryDialog vod(Vod vod) {
        this.vod = vod;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) if (fragment instanceof MetadataRetryDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        Object target = getParentFragment() == null ? context : getParentFragment();
        if (target instanceof Listener) listener = (Listener) target;
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogMetadataRetryBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        adapter = new MetadataSourceAdapter(this);
        binding.sources.setItemAnimator(null);
        binding.sources.setHasFixedSize(false);
        binding.sources.setAdapter(adapter);
        adapter.setItems(MediaMetadataService.get().providers(vod));
    }

    @Override
    public void onItemClick(MetadataProviderInfo item) {
        if (listener != null) listener.onMetadataRetryFrom(item.getProviderId());
        dismissAllowingStateLoss();
    }
}
