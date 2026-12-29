package com.fongmi.android.tv.ui.dialog;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.MediaMetadata;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.databinding.DialogDanmakuSearchBinding;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.metadata.MediaIdentity;
import com.fongmi.android.tv.playback.vod.VodPlaybackMedia;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.ui.adapter.DanmakuAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;

import java.io.IOException;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** 通过自定义接口搜索弹幕的对话框。 */
public final class DanmakuSearchDialog extends BaseBottomSheetDialog implements DanmakuAdapter.OnClickListener, Callback {

    private static final String TAG = "TV-Danmaku";
    private static final String SEARCH_TAG = DanmakuSearchDialog.class.getSimpleName();

    private final DanmakuAdapter adapter;
    private DialogDanmakuSearchBinding binding;
    private PlayerManager player;

    public static DanmakuSearchDialog create() {
        return new DanmakuSearchDialog();
    }

    public DanmakuSearchDialog() {
        this.adapter = new DanmakuAdapter(this);
    }

    public DanmakuSearchDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public void show(FragmentActivity activity) {
        if (activity.getSupportFragmentManager().isStateSaved()) return;
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof DanmakuSearchDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogDanmakuSearchBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        player = DanmakuSettingDialog.resolvePlayer(this, player);
        binding.recycler.setAdapter(adapter);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(false);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.searchBar.searchSource.setVisibility(GONE);
        if (player == null) return;
        MediaMetadata metadata = player.getMetadata();
        MediaIdentity identity = VodPlaybackMedia.identity(metadata).prepare();
        String rawEpisode = metadata == null || metadata.artist == null ? "" : metadata.artist.toString();
        String keyword = identity.getSeason() > 0 ? identity.getTitle() + " 第" + identity.getSeason() + "季" : identity.getTitle();
        String episode = rawEpisode.isEmpty() ? identity.getEpisodeTag() : rawEpisode;
        setText(binding.searchBar.keyword, keyword);
        setText(binding.searchBar.episode, episode);
        Util.showKeyboard(binding.searchBar.keyword);
    }

    @Override
    protected void initEvent() {
        binding.searchBar.searchButton.setOnClickListener(view -> search());
        binding.searchBar.keyword.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH && !binding.searchBar.keyword.getText().toString().trim().isEmpty()) search();
            return true;
        });
        binding.searchBar.keyword.setOnKeyListener((view, keyCode, event) -> {
            if (KeyUtil.isActionDown(event) && KeyUtil.isDownKey(event) && binding.recycler.getVisibility() == VISIBLE) return binding.recycler.requestFocus();
            return false;
        });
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

    private void setText(android.widget.EditText view, String text) {
        String value = text == null ? "" : text;
        view.setText(value);
        view.setSelection(value.length());
    }

    private void showProgress() {
        binding.recycler.setVisibility(GONE);
        binding.progress.setVisibility(VISIBLE);
    }

    private void hideProgress(boolean empty) {
        binding.progress.setVisibility(GONE);
        binding.recycler.setVisibility(empty ? GONE : VISIBLE);
    }

    private void search() {
        String keyword = binding.searchBar.keyword.getText().toString().trim();
        if (keyword.isEmpty()) return;
        String episode = binding.searchBar.episode.getText().toString().trim();
        Call call = DanmakuApi.newCall(keyword, episode, SEARCH_TAG);
        if (call == null) {
            Notify.show(R.string.error_danmaku_api_invalid);
            return;
        }
        showProgress();
        adapter.clear();
        Util.hideKeyboard(binding.searchBar.keyword);
        call.enqueue(this);
    }

    private void onSuccess(List<Danmaku> items) {
        if (binding == null || !isAdded()) return;
        adapter.addAll(items);
        hideProgress(items.isEmpty());
        if (!items.isEmpty()) binding.recycler.requestFocus();
    }

    private void onError() {
        if (binding == null || !isAdded()) return;
        hideProgress(true);
        Notify.show(ResUtil.getString(R.string.error_empty));
    }

    @Override
    public void onResponse(@NonNull Call call, @NonNull Response response) {
        if (call.isCanceled()) return;
        try (ResponseBody body = response.body()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            if (body == null) throw new IOException("Empty body");
            List<Danmaku> items = Danmaku.arrayFrom(body.string());
            if (items.isEmpty()) throw new IOException("Empty result");
            App.post(() -> onSuccess(items));
        } catch (Exception e) {
            AppLog.w(TAG, "danmaku search parse failed", e);
            App.post(this::onError);
        }
    }

    @Override
    public void onFailure(@NonNull Call call, @NonNull IOException e) {
        if (call.isCanceled()) return;
        AppLog.w(TAG, "danmaku search failed", e);
        App.post(this::onError);
    }

    @Override
    public void onDestroyView() {
        DanmakuApi.cancel(SEARCH_TAG);
        binding = null;
        player = null;
        super.onDestroyView();
    }
}
