package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.DialogMetadataScrapeBinding;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.metadata.MediaCandidate;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.metadata.MetadataCapability;
import com.fongmi.android.tv.metadata.MetadataProviderState;
import com.fongmi.android.tv.metadata.ScrapeConfig;
import com.fongmi.android.tv.metadata.ScrapeSourceInfo;
import com.fongmi.android.tv.metadata.ScrapeState;
import com.fongmi.android.tv.metadata.ScrapeStep;
import com.fongmi.android.tv.ui.adapter.MetadataCandidateAdapter;
import com.fongmi.android.tv.ui.adapter.MetadataScrapeFieldAdapter;
import com.fongmi.android.tv.ui.adapter.MetadataScrapeSourceAdapter;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Util;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 影视资料刮削面板：匹配、来源管理与字段补全三个选项卡，操作直接走统一数据层。 */
public final class MetadataScrapeDialog extends BaseBottomSheetDialog implements MetadataCandidateAdapter.OnClickListener, MetadataScrapeSourceAdapter.OnClickListener {

    public interface Listener {
        default void onScrapeStarted(@Nullable Vod vod) {
        }

        default void onScrapeResult(@Nullable Vod vod, @NonNull MediaMetadata metadata) {
        }

        default void onScrapeSupplementing(@Nullable Vod vod, boolean supplementing) {
        }

        default void onScrapeFailed(@Nullable Vod vod, @Nullable List<String> sources) {
        }

        default void onScrapeCompleted(@Nullable Vod vod) {
        }
    }

    private interface ServiceCall {
        void run(MediaMetadataService.Callback callback);
    }

    private static final String TAG = "MetadataScrapeDialog";
    private static final String ARG_VOD = "vod";
    private static final int TAB_MATCH = 0;
    private static final int TAB_SOURCES = 1;
    private static final int TAB_FIELDS = 2;

    private DialogMetadataScrapeBinding binding;
    private MetadataCandidateAdapter candidateAdapter;
    private MetadataScrapeSourceAdapter sourceAdapter;
    private MetadataScrapeFieldAdapter fieldAdapter;
    private Listener listener;
    private Vod vod;
    private ScrapeState state;
    private final List<MediaCandidate> allCandidates = new ArrayList<>();
    private String filterProviderId = "";
    private String filterSourceName = "";
    private int generation;
    private int candidateToken;
    private int stateToken;
    private boolean operationRunning;
    private boolean candidatesLoading;
    private boolean clearBusyAfterState;
    private String busyProviderId = "";
    private boolean suppressOverrideChange;
    /** 面板会话标签：关闭面板时通过它取消在途刮削操作，避免旧结果继续回写。 */
    private Object sessionTag = new Object();
    private Object candidateTag;

    public static MetadataScrapeDialog create() {
        return new MetadataScrapeDialog();
    }

    public MetadataScrapeDialog vod(Vod vod) {
        this.vod = vod;
        Bundle args = new Bundle();
        args.putParcelable(ARG_VOD, vod);
        setArguments(args);
        return this;
    }

    public void show(FragmentActivity activity) {
        FragmentManager manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) {
            AppLog.w(TAG, "状态已保存，跳过刮削面板展示");
            return;
        }
        for (Fragment fragment : manager.getFragments()) if (fragment instanceof MetadataScrapeDialog) return;
        show(manager, TAG);
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        Object target = getParentFragment() == null ? context : getParentFragment();
        if (target instanceof Listener) listener = (Listener) target;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogMetadataScrapeBinding.inflate(inflater, container, false);
    }

    @Override
    protected boolean usesSideSheet() {
        FragmentActivity activity = getActivity();
        return activity != null && Util.isFullscreenLand(activity);
    }

    @Override
    protected void initView() {
        if (vod == null && getArguments() != null) vod = getArguments().getParcelable(ARG_VOD);
        candidateAdapter = new MetadataCandidateAdapter(this);
        sourceAdapter = new MetadataScrapeSourceAdapter(this);
        fieldAdapter = new MetadataScrapeFieldAdapter();
        binding.matchRecycler.setItemAnimator(null);
        binding.matchRecycler.setHasFixedSize(false);
        binding.matchRecycler.setAdapter(candidateAdapter);
        binding.sourcesRecycler.setItemAnimator(null);
        binding.sourcesRecycler.setHasFixedSize(false);
        binding.sourcesRecycler.setAdapter(sourceAdapter);
        binding.fieldsRecycler.setItemAnimator(null);
        binding.fieldsRecycler.setHasFixedSize(false);
        binding.fieldsRecycler.setAdapter(fieldAdapter);
        binding.overrideSwitch.setContentDescription(getString(R.string.metadata_scrape_override));
        if (binding.tabs.getSelectedTabPosition() < 0) {
            TabLayout.Tab tab = binding.tabs.getTabAt(TAB_MATCH);
            if (tab != null) tab.select();
        }
        updatePage(binding.tabs.getSelectedTabPosition() < 0 ? TAB_MATCH : binding.tabs.getSelectedTabPosition());
        updateBusyUi();
        if (vod == null) return;
        String name = vod.getName() == null ? "" : vod.getName().trim();
        binding.keyword.setText(name);
        binding.keyword.setSelection(name.length());
        loadCandidates(null);
        loadState();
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
        binding.clearFilter.setOnClickListener(view -> clearFilter());
        binding.tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                updatePage(tab.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                updatePage(tab.getPosition());
            }
        });
        binding.overrideSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressOverrideChange || operationRunning || state == null || vod == null) return;
            saveConfig(secondaryOrder(), isChecked);
        });
        binding.reaggregate.setOnClickListener(view -> reaggregate());
        binding.resetEntry.setOnClickListener(view -> confirmReset());
    }

    @Override
    public void onDestroyView() {
        generation++;
        candidateToken++;
        stateToken++;
        operationRunning = false;
        candidatesLoading = false;
        clearBusyAfterState = false;
        busyProviderId = "";
        state = null;
        allCandidates.clear();
        filterProviderId = "";
        filterSourceName = "";
        MediaMetadataService.get().cancel(sessionTag);
        if (candidateTag != null) MediaMetadataService.get().cancel(candidateTag);
        candidateTag = null;
        sessionTag = new Object();
        binding = null;
        candidateAdapter = null;
        sourceAdapter = null;
        fieldAdapter = null;
        super.onDestroyView();
    }

    @Override
    public void onDetach() {
        listener = null;
        super.onDetach();
    }

    private boolean isAlive(int gen) {
        return binding != null && isAdded() && gen == generation;
    }

    private void updatePage(int index) {
        if (binding == null) return;
        binding.matchPage.setVisibility(index == TAB_MATCH ? View.VISIBLE : View.GONE);
        binding.sourcesPage.setVisibility(index == TAB_SOURCES ? View.VISIBLE : View.GONE);
        binding.fieldsPage.setVisibility(index == TAB_FIELDS ? View.VISIBLE : View.GONE);
    }

    private void selectTab(int index) {
        if (binding == null) return;
        TabLayout.Tab tab = binding.tabs.getTabAt(index);
        if (tab == null) return;
        if (binding.tabs.getSelectedTabPosition() == index) updatePage(index);
        else tab.select();
    }

    private void search() {
        if (binding == null || operationRunning || candidatesLoading) return;
        String keyword = binding.keyword.getText() == null ? "" : binding.keyword.getText().toString().trim();
        // 用户主动搜索时清除来源筛选，避免旧筛选把新关键词结果误判为空
        clearFilterSilently();
        loadCandidates(keyword.isEmpty() ? null : keyword);
    }

    private void loadCandidates(@Nullable String keyword) {
        if (vod == null || binding == null || candidatesLoading) return;
        final int gen = generation;
        final int token = ++candidateToken;
        final Object tag = new Object();
        if (candidateTag != null) MediaMetadataService.get().cancel(candidateTag);
        candidateTag = tag;
        candidatesLoading = true;
        allCandidates.clear();
        if (candidateAdapter != null) candidateAdapter.clear();
        binding.matchProgress.setVisibility(View.VISIBLE);
        binding.matchEmpty.setVisibility(View.GONE);
        binding.matchRecycler.setVisibility(View.GONE);
        binding.matchFailedSources.setVisibility(View.GONE);
        updateBusyUi();
        MediaMetadataService.get().candidates(vod, keyword, new MediaMetadataService.CandidatesCallback() {
            @Override
            public void onResult(List<MediaCandidate> candidates) {
                if (!isAlive(gen) || token != candidateToken) return;
                applyCandidates(candidates);
            }

            @Override
            public void onFailedSources(List<String> sources) {
                if (!isAlive(gen) || token != candidateToken) return;
                renderFailedSources(sources);
            }

            @Override
            public void onComplete() {
                if (!isAlive(gen) || token != candidateToken) return;
                candidatesLoading = false;
                if (candidateTag == tag) candidateTag = null;
                binding.matchProgress.setVisibility(View.GONE);
                List<MediaCandidate> visible = filteredCandidates();
                boolean empty = visible.isEmpty();
                binding.matchEmpty.setText(emptyText());
                binding.matchEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.matchRecycler.setVisibility(empty ? View.GONE : View.VISIBLE);
                updateBusyUi();
            }
        }, tag);
    }

    /** 数据层已经按合并键增量回调；这里再做一次去重，避免相同候选在过滤重绑时重复出现。 */
    private void applyCandidates(@Nullable List<MediaCandidate> candidates) {
        allCandidates.clear();
        if (candidates != null) {
            Map<String, MediaCandidate> unique = new LinkedHashMap<>();
            for (MediaCandidate candidate : candidates) {
                if (candidate == null) continue;
                String key = MetadataCandidateAdapter.keyOf(candidate);
                if (!unique.containsKey(key)) unique.put(key, candidate);
            }
            allCandidates.addAll(unique.values());
        }
        renderCandidates();
    }

    private void renderCandidates() {
        if (binding == null || candidateAdapter == null) return;
        updateFilterBanner();
        List<MediaCandidate> visible = filteredCandidates();
        candidateAdapter.addAll(visible);
        if (!visible.isEmpty()) {
            binding.matchEmpty.setVisibility(View.GONE);
            binding.matchRecycler.setVisibility(View.VISIBLE);
            return;
        }
        binding.matchRecycler.setVisibility(View.GONE);
        if (binding.matchProgress.getVisibility() != View.VISIBLE) {
            binding.matchEmpty.setText(emptyText());
            binding.matchEmpty.setVisibility(View.VISIBLE);
        }
    }

    private List<MediaCandidate> filteredCandidates() {
        List<MediaCandidate> visible = new ArrayList<>();
        for (MediaCandidate candidate : allCandidates) if (matchesFilter(candidate)) visible.add(candidate);
        return visible;
    }

    private boolean matchesFilter(MediaCandidate candidate) {
        if (TextUtils.isEmpty(filterProviderId)) return true;
        if (filterProviderId.equals(candidate.getProvider())) return true;
        return TextUtils.isEmpty(candidate.getProvider()) && filterSourceName.equals(candidate.getSource());
    }

    private CharSequence emptyText() {
        if (!TextUtils.isEmpty(filterProviderId)) return getString(R.string.metadata_scrape_filter_empty, filterSourceLabel());
        return getText(R.string.metadata_scrape_empty);
    }

    private String filterSourceLabel() {
        return TextUtils.isEmpty(filterSourceName) ? filterProviderId : filterSourceName;
    }

    private String listSeparator() {
        return getString(R.string.metadata_list_separator);
    }

    private void renderFailedSources(@Nullable List<String> sources) {
        if (binding == null) return;
        if (sources == null || sources.isEmpty()) {
            binding.matchFailedSources.setVisibility(View.GONE);
            return;
        }
        binding.matchFailedSources.setText(getString(R.string.metadata_scrape_failed_sources, TextUtils.join(listSeparator(), sources)));
        binding.matchFailedSources.setVisibility(View.VISIBLE);
    }

    private void updateFilterBanner() {
        if (binding == null) return;
        if (TextUtils.isEmpty(filterProviderId)) {
            binding.filterRow.setVisibility(View.GONE);
            return;
        }
        binding.filterText.setText(getString(R.string.metadata_scrape_filter_source, filterSourceLabel()));
        binding.filterRow.setVisibility(View.VISIBLE);
    }

    private void clearFilter() {
        if (binding == null || operationRunning) return;
        clearFilterSilently();
        renderCandidates();
    }

    private void clearFilterSilently() {
        filterProviderId = "";
        filterSourceName = "";
        if (binding != null) binding.filterRow.setVisibility(View.GONE);
    }

    @Override
    public void onItemClick(MediaCandidate item) {
        if (operationRunning || item == null || vod == null) return;
        Object tag = sessionTag;
        runOperation(true, "", R.string.metadata_scrape_select_success, callback -> MediaMetadataService.get().select(vod, item, callback, tag));
    }

    @Override
    public void onSetPrimary(ScrapeSourceInfo item) {
        if (operationRunning || item == null || vod == null) return;
        if (item.getState() != MetadataProviderState.AVAILABLE) return;
        Object tag = sessionTag;
        runOperation(true, item.getProviderId(), callback -> MediaMetadataService.get().setPrimarySource(vod, item.getProviderId(), callback, tag));
    }

    @Override
    public void onViewCandidates(ScrapeSourceInfo item) {
        if (item == null || binding == null) return;
        filterProviderId = item.getProviderId();
        filterSourceName = item.getSourceName();
        selectTab(TAB_MATCH);
        renderCandidates();
    }

    @Override
    public void onSecondaryToggle(ScrapeSourceInfo item, boolean enabled) {
        if (operationRunning || state == null || item == null || vod == null) return;
        if (item.getRole() == ScrapeSourceInfo.Role.PRIMARY || item.getState() != MetadataProviderState.AVAILABLE) return;
        List<String> order = secondaryOrder();
        String providerId = item.getProviderId();
        if (enabled) {
            if (!order.contains(providerId)) order.add(providerId);
        } else {
            order.remove(providerId);
        }
        saveConfig(order, state.isOverrideExisting());
    }

    @Override
    public void onMoveSecondary(ScrapeSourceInfo item, int direction) {
        if (operationRunning || state == null || item == null || vod == null) return;
        if (item.getRole() != ScrapeSourceInfo.Role.SECONDARY) return;
        List<String> order = secondaryOrder();
        int index = order.indexOf(item.getProviderId());
        int target = index + direction;
        if (index < 0 || target < 0 || target >= order.size()) return;
        String moved = order.remove(index);
        order.add(target, moved);
        saveConfig(order, state.isOverrideExisting());
    }

    @Override
    public void onRetryMenu(ScrapeSourceInfo item) {
        if (operationRunning || item == null || binding == null || !isAdded()) return;
        if (item.getState() != MetadataProviderState.AVAILABLE) return;
        List<ScrapeStep> steps = new ArrayList<>(4);
        List<String> labels = new ArrayList<>(4);
        steps.add(ScrapeStep.ALL);
        labels.add(getString(R.string.metadata_scrape_step_all));
        steps.add(ScrapeStep.SEARCH);
        labels.add(getString(R.string.metadata_scrape_step_search));
        steps.add(ScrapeStep.DETAIL);
        labels.add(getString(R.string.metadata_scrape_step_detail));
        if (item.getCapabilities() != null && item.getCapabilities().contains(MetadataCapability.ASYNC_ENHANCEMENT)) {
            steps.add(ScrapeStep.ENHANCEMENT);
            labels.add(getString(R.string.metadata_scrape_step_enhancement));
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.metadata_scrape_retry_title, item.getSourceName()))
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which < 0 || which >= steps.size()) return;
                    onRetry(item, steps.get(which));
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    @Override
    public void onRetry(ScrapeSourceInfo item, ScrapeStep step) {
        if (operationRunning || item == null || step == null || vod == null) return;
        if (item.getState() != MetadataProviderState.AVAILABLE) return;
        Object tag = sessionTag;
        runOperation(true, item.getProviderId(), callback -> MediaMetadataService.get().retryProvider(vod, item.getProviderId(), step, callback, tag));
    }

    private void reaggregate() {
        if (operationRunning || vod == null) return;
        Object tag = sessionTag;
        runOperation(true, "", callback -> MediaMetadataService.get().reaggregate(vod, callback, tag));
    }

    private void confirmReset() {
        if (operationRunning || vod == null || binding == null || !isAdded()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.metadata_scrape_reset_title)
                .setMessage(R.string.metadata_scrape_reset_message)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.metadata_scrape_reset_confirm, (dialog, which) -> resetEntry())
                .show();
    }

    private void resetEntry() {
        if (operationRunning || vod == null) return;
        Object tag = sessionTag;
        runOperation(true, "", callback -> MediaMetadataService.get().resetEntry(vod, callback, tag));
    }

    private void saveConfig(List<String> order, boolean overrideExisting) {
        if (vod == null || binding == null) return;
        ScrapeConfig config = ScrapeConfig.builder().secondaryOrder(order).overrideExisting(overrideExisting).build();
        Object tag = sessionTag;
        runOperation(false, "", callback -> MediaMetadataService.get().saveScrapeConfig(vod, config, callback, tag));
    }

    private List<String> secondaryOrder() {
        if (state != null && state.getSecondaryOrder() != null) return new ArrayList<>(state.getSecondaryOrder());
        List<ScrapeSourceInfo> secondaries = new ArrayList<>();
        if (state != null) {
            for (ScrapeSourceInfo source : state.getSources()) {
                if (source.getRole() == ScrapeSourceInfo.Role.SECONDARY && source.getSecondaryOrder() >= 0) secondaries.add(source);
            }
        }
        secondaries.sort((first, second) -> Integer.compare(first.getSecondaryOrder(), second.getSecondaryOrder()));
        List<String> order = new ArrayList<>(secondaries.size());
        for (ScrapeSourceInfo source : secondaries) order.add(source.getProviderId());
        return order;
    }

    private void runOperation(boolean hostLoading, String providerId, ServiceCall call) {
        runOperation(hostLoading, providerId, 0, call);
    }

    private void runOperation(boolean hostLoading, String providerId, int successMessageRes, ServiceCall call) {
        if (operationRunning || vod == null || binding == null) return;
        final int gen = generation;
        final Listener host = listener;
        final Vod target = vod;
        operationRunning = true;
        clearBusyAfterState = false;
        busyProviderId = providerId == null ? "" : providerId;
        binding.operationMessage.setVisibility(View.GONE);
        updateBusyUi();
        final boolean notifyHost = hostLoading;
        final boolean[] deliveredResult = new boolean[1];
        final boolean[] failed = new boolean[1];
        if (notifyHost && host != null) host.onScrapeStarted(target);
        MediaMetadataService.Callback callback = new MediaMetadataService.Callback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata) {
                if (metadata == null) return;
                deliveredResult[0] = true;
                if (notifyHost && host != null && isAlive(gen)) host.onScrapeResult(target, metadata);
            }

            @Override
            public void onSupplementing() {
                if (notifyHost && host != null && isAlive(gen)) host.onScrapeSupplementing(target, true);
            }

            @Override
            public void onSupplementFinished() {
                if (notifyHost && host != null && isAlive(gen)) host.onScrapeSupplementing(target, false);
            }

            @Override
            public void onFailed(@Nullable List<String> sources) {
                if (!isAlive(gen)) return;
                failed[0] = true;
                showOperationFailure(sources);
                if (notifyHost && host != null) host.onScrapeFailed(target, sources);
            }

            @Override
            public void onComplete() {
                if (!isAlive(gen)) return;
                if (successMessageRes != 0 && deliveredResult[0] && !failed[0]) Notify.show(successMessageRes);
                if (notifyHost && host != null) host.onScrapeCompleted(target);
                clearBusyAfterState = true;
                loadState();
            }
        };
        try {
            call.run(callback);
        } catch (Exception e) {
            AppLog.w(TAG, "刮削面板操作异常", e);
            if (isAlive(gen)) {
                operationRunning = false;
                busyProviderId = "";
                updateBusyUi();
                showOperationFailure(null);
            }
            if (notifyHost && host != null && isAlive(gen)) {
                host.onScrapeFailed(target, null);
                host.onScrapeCompleted(target);
            }
        }
    }

    private void showOperationFailure(@Nullable List<String> sources) {
        if (binding == null) return;
        CharSequence text;
        if (sources == null || sources.isEmpty()) text = getText(R.string.metadata_scrape_failed);
        else text = getString(R.string.metadata_scrape_failed_sources, TextUtils.join(listSeparator(), sources));
        binding.operationMessage.setText(text);
        binding.operationMessage.setVisibility(View.VISIBLE);
    }

    private void updateBusyUi() {
        if (binding == null) return;
        binding.operationProgress.setVisibility(operationRunning ? View.VISIBLE : View.GONE);
        boolean enabled = !operationRunning;
        binding.searchButton.setEnabled(enabled && !candidatesLoading);
        binding.clearFilter.setEnabled(enabled);
        boolean stateReady = enabled && state != null;
        binding.overrideSwitch.setEnabled(stateReady);
        binding.reaggregate.setEnabled(stateReady);
        binding.resetEntry.setEnabled(stateReady);
        if (sourceAdapter != null) sourceAdapter.setBusy(operationRunning, busyProviderId);
    }

    private void loadState() {
        if (vod == null || binding == null) return;
        final int gen = generation;
        final int token = ++stateToken;
        if (state == null) {
            binding.sourcesProgress.setVisibility(View.VISIBLE);
            binding.sourcesEmpty.setVisibility(View.GONE);
            binding.sourcesRecycler.setVisibility(View.GONE);
            binding.fieldsProgress.setVisibility(View.VISIBLE);
            binding.fieldsEmpty.setVisibility(View.GONE);
            binding.fieldsRecycler.setVisibility(View.GONE);
        }
        MediaMetadataService.get().scrapeState(vod, result -> {
            if (!isAlive(gen) || token != stateToken) return;
            state = result;
            renderState();
        });
    }

    private void renderState() {
        if (binding == null) return;
        binding.sourcesProgress.setVisibility(View.GONE);
        binding.fieldsProgress.setVisibility(View.GONE);
        if (candidateAdapter != null) candidateAdapter.setActiveCandidate(state == null ? null : state.getMetadata());
        if (sourceAdapter != null) sourceAdapter.setItems(state == null ? null : state.getSources());
        if (fieldAdapter != null) fieldAdapter.setState(binding.getRoot().getContext(), state);
        boolean hasSources = state != null && !state.getSources().isEmpty();
        binding.sourcesEmpty.setVisibility(hasSources ? View.GONE : View.VISIBLE);
        binding.sourcesRecycler.setVisibility(hasSources ? View.VISIBLE : View.GONE);
        boolean hasFields = state != null;
        binding.fieldsEmpty.setVisibility(hasFields ? View.GONE : View.VISIBLE);
        binding.fieldsRecycler.setVisibility(hasFields ? View.VISIBLE : View.GONE);
        suppressOverrideChange = true;
        binding.overrideSwitch.setChecked(state != null && state.isOverrideExisting());
        suppressOverrideChange = false;
        if (clearBusyAfterState) {
            clearBusyAfterState = false;
            operationRunning = false;
            busyProviderId = "";
        }
        updateBusyUi();
    }
}
