package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;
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
import com.fongmi.android.tv.metadata.MediaCandidate;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.metadata.MetadataProviderInfo;
import com.fongmi.android.tv.metadata.ScrapeConfig;
import com.fongmi.android.tv.metadata.ScrapeSourceInfo;
import com.fongmi.android.tv.metadata.ScrapeState;
import com.fongmi.android.tv.metadata.ScrapeStep;
import com.fongmi.android.tv.ui.adapter.MetadataCandidateAdapter;
import com.fongmi.android.tv.ui.adapter.MetadataScrapeFieldAdapter;
import com.fongmi.android.tv.ui.adapter.MetadataScrapeSourceAdapter;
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
    private String busyProviderId = "";
    private boolean suppressOverrideChange;

    public static MetadataScrapeDialog create() {
        return new MetadataScrapeDialog();
    }

    public MetadataScrapeDialog vod(Vod vod) {
        this.vod = vod;
        return this;
    }

    public void show(FragmentActivity activity) {
        FragmentManager manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        for (Fragment fragment : manager.getFragments()) if (fragment instanceof MetadataScrapeDialog) return;
        show(manager, null);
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
    protected void initView() {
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
        busyProviderId = "";
        state = null;
        allCandidates.clear();
        filterProviderId = "";
        filterSourceName = "";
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
        if (binding == null || operationRunning) return;
        String keyword = binding.keyword.getText() == null ? "" : binding.keyword.getText().toString().trim();
        loadCandidates(keyword.isEmpty() ? null : keyword);
    }

    private void loadCandidates(@Nullable String keyword) {
        if (vod == null || binding == null) return;
        final int gen = generation;
        final int token = ++candidateToken;
        allCandidates.clear();
        if (candidateAdapter != null) candidateAdapter.clear();
        binding.matchProgress.setVisibility(View.VISIBLE);
        binding.matchEmpty.setVisibility(View.GONE);
        binding.matchRecycler.setVisibility(View.GONE);
        binding.matchFailedSources.setVisibility(View.GONE);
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
                binding.matchProgress.setVisibility(View.GONE);
                List<MediaCandidate> visible = filteredCandidates();
                boolean empty = visible.isEmpty();
                binding.matchEmpty.setText(emptyText());
                binding.matchEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.matchRecycler.setVisibility(empty ? View.GONE : View.VISIBLE);
            }
        });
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
        return getText(R.string.metadata_select_empty);
    }

    private String filterSourceLabel() {
        return TextUtils.isEmpty(filterSourceName) ? filterProviderId : filterSourceName;
    }

    private void renderFailedSources(@Nullable List<String> sources) {
        if (binding == null) return;
        if (sources == null || sources.isEmpty()) {
            binding.matchFailedSources.setVisibility(View.GONE);
            return;
        }
        binding.matchFailedSources.setText(getString(R.string.metadata_select_failed_sources, TextUtils.join("、", sources)));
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
        filterProviderId = "";
        filterSourceName = "";
        renderCandidates();
    }

    @Override
    public void onItemClick(MediaCandidate item) {
        if (operationRunning || item == null || vod == null) return;
        runOperation(true, "", callback -> MediaMetadataService.get().select(vod, item, callback));
    }

    @Override
    public void onSetPrimary(ScrapeSourceInfo item) {
        if (operationRunning || item == null || vod == null) return;
        if (item.getState() != MetadataProviderInfo.State.AVAILABLE) return;
        runOperation(true, item.getProviderId(), callback -> MediaMetadataService.get().setPrimarySource(vod, item.getProviderId(), callback));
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
        if (item.getRole() == ScrapeSourceInfo.Role.PRIMARY || item.getState() != MetadataProviderInfo.State.AVAILABLE) return;
        List<String> order = secondaryOrder();
        String providerId = item.getProviderId();
        if (enabled) {
            if (!order.contains(providerId)) order.add(providerId);
        } else {
            order.remove(providerId);
        }
        saveConfig(order, state.getOverrideExisting());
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
        saveConfig(order, state.getOverrideExisting());
    }

    @Override
    public void onRetry(ScrapeSourceInfo item, ScrapeStep step) {
        if (operationRunning || item == null || step == null || vod == null) return;
        if (item.getState() != MetadataProviderInfo.State.AVAILABLE) return;
        runOperation(true, item.getProviderId(), callback -> MediaMetadataService.get().retryProvider(vod, item.getProviderId(), step, callback));
    }

    private void reaggregate() {
        if (operationRunning || vod == null) return;
        runOperation(true, "", callback -> MediaMetadataService.get().reaggregate(vod, callback));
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
        runOperation(true, "", callback -> MediaMetadataService.get().resetEntry(vod, callback));
    }

    private void saveConfig(List<String> order, boolean overrideExisting) {
        if (vod == null || binding == null) return;
        ScrapeConfig config = ScrapeConfig.builder().secondaryOrder(order).overrideExisting(overrideExisting).build();
        runOperation(false, "", callback -> MediaMetadataService.get().saveScrapeConfig(vod, config, callback));
    }

    private List<String> secondaryOrder() {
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
        if (operationRunning || vod == null || binding == null) return;
        final int gen = generation;
        final Listener host = listener;
        final Vod target = vod;
        operationRunning = true;
        busyProviderId = providerId == null ? "" : providerId;
        binding.operationMessage.setVisibility(View.GONE);
        updateBusyUi();
        final boolean notifyHost = hostLoading;
        if (notifyHost && host != null) host.onScrapeStarted(target);
        MediaMetadataService.Callback callback = new MediaMetadataService.Callback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata) {
                if (notifyHost && metadata != null && host != null) host.onScrapeResult(target, metadata);
            }

            @Override
            public void onSupplementing() {
                if (notifyHost && host != null) host.onScrapeSupplementing(target, true);
            }

            @Override
            public void onSupplementFinished() {
                if (notifyHost && host != null) host.onScrapeSupplementing(target, false);
            }

            @Override
            public void onFailed(@Nullable List<String> sources) {
                if (isAlive(gen)) showOperationFailure(sources);
                if (notifyHost && host != null) host.onScrapeFailed(target, sources);
            }

            @Override
            public void onComplete() {
                if (isAlive(gen)) {
                    operationRunning = false;
                    busyProviderId = "";
                    updateBusyUi();
                    loadState();
                }
                if (notifyHost && host != null) host.onScrapeCompleted(target);
            }
        };
        try {
            call.run(callback);
        } catch (Exception e) {
            Log.w(TAG, "刮削面板操作异常", e);
            if (isAlive(gen)) {
                operationRunning = false;
                busyProviderId = "";
                updateBusyUi();
                showOperationFailure(null);
            }
            if (host != null) {
                host.onScrapeFailed(target, null);
                host.onScrapeCompleted(target);
            }
        }
    }

    private void showOperationFailure(@Nullable List<String> sources) {
        if (binding == null) return;
        CharSequence text;
        if (sources == null || sources.isEmpty()) text = getText(R.string.metadata_scrape_failed);
        else text = getString(R.string.metadata_scrape_failed_sources, TextUtils.join("、", sources));
        binding.operationMessage.setText(text);
        binding.operationMessage.setVisibility(View.VISIBLE);
    }

    private void updateBusyUi() {
        if (binding == null) return;
        binding.operationProgress.setVisibility(operationRunning ? View.VISIBLE : View.GONE);
        boolean enabled = !operationRunning;
        binding.searchButton.setEnabled(enabled);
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
        if (sourceAdapter != null) sourceAdapter.setItems(state == null ? null : state.getSources());
        if (fieldAdapter != null) fieldAdapter.setState(binding.getRoot().getContext(), state);
        boolean hasSources = state != null && !state.getSources().isEmpty();
        binding.sourcesEmpty.setVisibility(hasSources ? View.GONE : View.VISIBLE);
        binding.sourcesRecycler.setVisibility(hasSources ? View.VISIBLE : View.GONE);
        binding.fieldsRecycler.setVisibility(state != null ? View.VISIBLE : View.GONE);
        suppressOverrideChange = true;
        binding.overrideSwitch.setChecked(state != null && state.getOverrideExisting());
        suppressOverrideChange = false;
        updateBusyUi();
    }
}
