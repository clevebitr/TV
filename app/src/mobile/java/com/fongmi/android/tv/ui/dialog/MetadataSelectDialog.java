package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.DialogMetadataSelectBinding;
import com.fongmi.android.tv.metadata.MediaCandidate;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.ui.adapter.MetadataCandidateAdapter;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

/** 影视资料手动选择面板，汇总各数据源候选条目。 */
public final class MetadataSelectDialog extends BaseAlertDialog implements MetadataCandidateAdapter.OnClickListener {

    public interface Listener {
        void onMetadataSelected(MediaCandidate candidate);
    }

    private DialogMetadataSelectBinding binding;
    private MetadataCandidateAdapter adapter;
    private Listener listener;
    private Vod vod;
    private int token;

    public static MetadataSelectDialog create() {
        return new MetadataSelectDialog();
    }

    public MetadataSelectDialog vod(Vod vod) {
        this.vod = vod;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) if (fragment instanceof MetadataSelectDialog) return;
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
        return binding = DialogMetadataSelectBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        adapter = new MetadataCandidateAdapter(this);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(false);
        binding.recycler.setAdapter(adapter);
        String name = vod == null || vod.getName() == null ? "" : vod.getName().trim();
        binding.keyword.setText(name);
        binding.keyword.setSelection(name.length());
        load(null);
    }

    @Override
    protected void initEvent() {
        binding.searchButton.setOnClickListener(view -> search());
        binding.keyword.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search();
                return true;
            }
            return false;
        });
    }

    /** 输入框为空时按原条目匹配，否则用输入关键词搜索。 */
    private void search() {
        String keyword = binding.keyword.getText() == null ? "" : binding.keyword.getText().toString().trim();
        load(keyword.isEmpty() ? null : keyword);
    }

    private void load(String keyword) {
        final int current = ++token;
        binding.progress.setVisibility(View.VISIBLE);
        binding.empty.setVisibility(View.GONE);
        binding.recycler.setVisibility(View.GONE);
        binding.failedSources.setVisibility(View.GONE);
        MediaMetadataService.get().candidates(vod, keyword, new MediaMetadataService.CandidatesCallback() {
            @Override
            public void onResult(List<MediaCandidate> candidates) {
                if (current != token || binding == null) return;
                render(candidates);
            }

            @Override
            public void onFailedSources(List<String> sources) {
                if (current != token || binding == null) return;
                renderFailedSources(sources);
            }

            @Override
            public void onComplete() {
                if (current != token || binding == null) return;
                binding.progress.setVisibility(View.GONE);
                boolean empty = adapter.isEmpty();
                binding.empty.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.recycler.setVisibility(empty ? View.GONE : View.VISIBLE);
            }
        });
    }

    /** 增量渲染：某个源先回来就先展示，但所有来源返回前保留加载指示器。 */
    private void render(List<MediaCandidate> candidates) {
        if (binding == null) return;
        adapter.addAll(candidates);
        if (adapter.isEmpty()) return;
        binding.empty.setVisibility(View.GONE);
        binding.recycler.setVisibility(View.VISIBLE);
        // progress 由 onComplete 统一隐藏，避免部分来源未返回时误导用户以为已加载完
    }

    /** 把请求失败的来源列在面板里，避免与「该来源确实没有此条目」混淆。 */
    private void renderFailedSources(List<String> sources) {
        if (binding == null) return;
        if (sources == null || sources.isEmpty()) {
            binding.failedSources.setVisibility(View.GONE);
            return;
        }
        binding.failedSources.setText(ResUtil.getString(R.string.metadata_select_failed_sources, TextUtils.join("、", sources)));
        binding.failedSources.setVisibility(View.VISIBLE);
    }

    @Override
    public void onItemClick(MediaCandidate item) {
        if (listener != null) listener.onMetadataSelected(item);
        dismissAllowingStateLoss();
    }
}
