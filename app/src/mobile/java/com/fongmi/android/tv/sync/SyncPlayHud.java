package com.fongmi.android.tv.sync;

import android.view.View;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ViewSyncHudBinding;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.Locale;

/**
 * Renders the watch-together status rows in the player overlay.
 * <p>
 * Every row is independent: the stack keeps all rows that are currently meaningful and grows
 * downwards, so a tempo correction and a room pause can be visible at the same time.
 */
public final class SyncPlayHud implements SyncPlayManager.Listener {

    private final SyncPlayManager manager = SyncPlayManager.get();
    private final ViewSyncHudBinding binding;
    private boolean suppressed;

    private SyncPlayHud(ViewSyncHudBinding binding) {
        this.binding = binding;
    }

    public static SyncPlayHud attach(ViewSyncHudBinding binding) {
        SyncPlayHud hud = new SyncPlayHud(binding);
        hud.manager.addListener(hud);
        hud.render();
        return hud;
    }

    public void detach() {
        manager.removeListener(this);
    }

    /** 控制叠层可见时状态栈让位：两者都占据右上角，同时出现会互相压字。 */
    public void setSuppressed(boolean suppressed) {
        if (this.suppressed == suppressed) return;
        this.suppressed = suppressed;
        render();
    }

    @Override
    public void onSessionChanged() {
        render();
    }

    @Override
    public void onBufferingChanged() {
        render();
    }

    @Override
    public void onNoticeChanged() {
        render();
    }

    public void render() {
        String tempo = getTempoText();
        String wait = getWaitText();
        String notice = getNoticeText();
        setText(binding.syncHudTempo, tempo);
        setText(binding.syncHudWait, wait);
        setText(binding.syncHudNotice, notice);
        setVisibility(binding.getRoot(), !suppressed && (!tempo.isEmpty() || !wait.isEmpty() || !notice.isEmpty()));
    }

    /** Tempo row: the icon and the multiplier stay as long as the sync layer corrects the rate. */
    private String getTempoText() {
        float tempo = manager.getTempo();
        if (!manager.isHudEnabled() || tempo == 1f) return "";
        return ResUtil.getString(R.string.sync_play_hud_tempo, String.format(Locale.getDefault(), "%.2f", tempo));
    }

    private String getWaitText() {
        return manager.isHudEnabled() ? manager.getBufferingMessage() : "";
    }

    private String getNoticeText() {
        return manager.isHudEnabled() ? manager.getNotice() : "";
    }

    private void setText(TextView view, String text) {
        if (!text.isEmpty() && !text.contentEquals(view.getText())) view.setText(text);
        setVisibility(view, !text.isEmpty());
    }

    private void setVisibility(View view, boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        if (view.getVisibility() != visibility) view.setVisibility(visibility);
    }
}
