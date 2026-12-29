package com.fongmi.android.tv.sync;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ViewSyncHudBinding;
import com.fongmi.android.tv.setting.SpeedSetting;
import com.fongmi.android.tv.utils.ResUtil;

/**
 * 播放器右上角的一起看状态卡片。
 * <p>
 * 主行只显示最近一条房间消息：优先房间通知（含聊天回显），否则显示等待缓冲提示；
 * 节奏倍速作为第二行以主题色显示。控制叠层出现时卡片整体下移，避免压住顶部工具栏。
 */
public final class SyncPlayHud implements SyncPlayManager.Listener {

    private static final long FADE_IN_MS = 160L;
    private static final long FADE_OUT_MS = 140L;
    private static final int CONTROLS_OFFSET_DP = 52;

    private final SyncPlayManager manager = SyncPlayManager.get();
    private final ViewSyncHudBinding binding;
    private final int baseTopMargin;
    private final int baseEndMargin;
    private boolean suppressed;
    private boolean visible;
    private int safeTop;
    private int safeEnd;

    private SyncPlayHud(ViewSyncHudBinding binding) {
        this.binding = binding;
        ViewGroup.LayoutParams raw = binding.getRoot().getLayoutParams();
        ViewGroup.MarginLayoutParams params = raw instanceof ViewGroup.MarginLayoutParams ? (ViewGroup.MarginLayoutParams) raw : null;
        this.baseTopMargin = params != null ? params.topMargin : ResUtil.dp2px(12);
        this.baseEndMargin = params != null ? params.getMarginEnd() : ResUtil.dp2px(12);
    }

    public static SyncPlayHud attach(ViewSyncHudBinding binding) {
        SyncPlayHud hud = new SyncPlayHud(binding);
        hud.manager.addListener(hud);
        hud.applyMargins();
        hud.render();
        return hud;
    }

    public void detach() {
        manager.removeListener(this);
        binding.getRoot().animate().cancel();
    }

    /** 控制叠层可见时卡片下移，让出顶部工具栏位置。 */
    public void setSuppressed(boolean suppressed) {
        if (this.suppressed == suppressed) return;
        this.suppressed = suppressed;
        applyMargins();
    }

    /** 避开状态栏与右上角刘海/挖孔区域，由页面在系统栏 inset 变化时设置。 */
    public void setSafeInsets(int top, int end) {
        if (safeTop == top && safeEnd == end) return;
        safeTop = top;
        safeEnd = end;
        applyMargins();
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
        boolean enabled = manager.isHudEnabled();
        String notice = enabled ? manager.getNotice() : "";
        String wait = enabled ? manager.getBufferingMessage() : "";
        boolean noticeShown = !notice.isEmpty();
        boolean waitShown = !noticeShown && !wait.isEmpty();
        setRow(binding.syncHudNoticeRow, binding.syncHudNotice, noticeShown ? notice : "");
        setRow(binding.syncHudWaitRow, binding.syncHudWait, waitShown ? wait : "");

        float tempo = manager.getTempo();
        boolean tempoShown = enabled && tempo != 1f;
        String tempoText = tempoShown ? ResUtil.getString(R.string.sync_play_hud_tempo, SpeedSetting.formatValue(tempo)) : "";
        setRow(binding.syncHudTempoRow, binding.syncHudTempo, tempoText);
        applyTempoMargin(noticeShown || waitShown);
        setRootVisible(noticeShown || waitShown || tempoShown);
    }

    private void applyMargins() {
        View root = binding.getRoot();
        ViewGroup.LayoutParams raw = root.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) raw;
        int top = baseTopMargin + safeTop + (suppressed ? ResUtil.dp2px(CONTROLS_OFFSET_DP) : 0);
        int end = baseEndMargin + safeEnd;
        if (params.topMargin == top && params.getMarginEnd() == end) return;
        params.topMargin = top;
        params.setMarginEnd(end);
        root.setLayoutParams(params);
    }

    private void applyTempoMargin(boolean primaryShown) {
        View row = binding.syncHudTempoRow;
        ViewGroup.LayoutParams raw = row.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) raw;
        int top = primaryShown ? ResUtil.dp2px(4) : 0;
        if (params.topMargin == top) return;
        params.topMargin = top;
        row.setLayoutParams(params);
    }

    private void setRow(View row, TextView text, String value) {
        if (!value.isEmpty() && !value.contentEquals(text.getText())) text.setText(value);
        int visibility = value.isEmpty() ? View.GONE : View.VISIBLE;
        if (row.getVisibility() != visibility) row.setVisibility(visibility);
        if (text.getVisibility() != visibility) text.setVisibility(visibility);
    }

    private void setRootVisible(boolean show) {
        View root = binding.getRoot();
        if (visible == show) return;
        visible = show;
        root.animate().cancel();
        if (show) {
            boolean wasVisible = root.getVisibility() == View.VISIBLE;
            root.setVisibility(View.VISIBLE);
            if (!wasVisible || root.getAlpha() < 1f) {
                root.setAlpha(0f);
                root.setTranslationY(-ResUtil.dp2px(4));
            }
            root.animate().alpha(1f).translationY(0f).setDuration(FADE_IN_MS).start();
        } else {
            root.animate().alpha(0f).translationY(-ResUtil.dp2px(4)).setDuration(FADE_OUT_MS)
                    .withEndAction(() -> {
                        if (!visible) root.setVisibility(View.GONE);
                    }).start();
        }
    }
}
