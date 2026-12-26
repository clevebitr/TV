package com.fongmi.android.tv.ui.dialog;

import android.content.Intent;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSubtitleSettingBinding;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.slider.Slider;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

/** 字幕样式设置面板，只绑定 ExoPlayer 下实际生效的样式项。 */
final class SubtitleSettingPanel {

    private final DialogSubtitleSettingBinding binding;
    private final PlaybackActivity activity;
    private int currentTab;

    SubtitleSettingPanel(DialogSubtitleSettingBinding binding, PlaybackActivity activity) {
        this.binding = binding;
        this.activity = activity;
    }

    void bind() {
        bindAppearance();
        bindAdjust();
        bindTabs();
        showTab(0);
        binding.reset.setOnClickListener(this::onReset);
    }

    private void bindAppearance() {
        var appearance = binding.appearance;
        setupChip(appearance.styleGroup, styleChip(SubtitleSetting.getStyleMode()), checkedId -> {
            SubtitleSetting.putStyleMode(styleForChip(checkedId));
            updateStyleVisibility();
            applyStyle();
        });
        appearance.systemSetting.setOnClickListener(view -> openSystemCaptionSettings());
        setupChip(appearance.textColorGroup, textColorChip(SubtitleSetting.getTextBaseColor()), checkedId -> {
            SubtitleSetting.putTextColor(textColorForChip(checkedId));
            applyStyle();
        });
        bindOpacity(appearance.textOpacity.title, appearance.textOpacity.value, appearance.textOpacity.slider,
                R.string.subtitle_text_opacity, SubtitleSetting.getTextOpacity(), SubtitleSetting::putTextOpacity);
        setupChip(appearance.edgeGroup, edgeChip(SubtitleSetting.getEdgeType()), checkedId -> {
            SubtitleSetting.putEdgeType(edgeForChip(checkedId));
            applyStyle();
        });
        setupChip(appearance.edgeColorGroup, edgeColorChip(SubtitleSetting.getEdgeBaseColor()), checkedId -> {
            SubtitleSetting.putEdgeColor(edgeColorForChip(checkedId));
            applyStyle();
        });
        bindOpacity(appearance.edgeOpacity.title, appearance.edgeOpacity.value, appearance.edgeOpacity.slider,
                R.string.subtitle_edge_opacity, SubtitleSetting.getEdgeOpacity(), SubtitleSetting::putEdgeOpacity);
        setupChip(appearance.backgroundGroup, backgroundChip(SubtitleSetting.getBackgroundBaseColor()), checkedId -> {
            SubtitleSetting.putBackgroundColor(backgroundForChip(checkedId));
            applyStyle();
        });
        bindOpacity(appearance.backgroundOpacity.title, appearance.backgroundOpacity.value, appearance.backgroundOpacity.slider,
                R.string.subtitle_background_opacity, SubtitleSetting.getBackgroundOpacity(), SubtitleSetting::putBackgroundOpacity);
        updateStyleVisibility();
    }

    private void bindAdjust() {
        var adjust = binding.adjust;
        bindSlider(adjust.size.title, adjust.size.value, adjust.size.slider, R.string.subtitle_size,
                SubtitleSetting.getScale(), SubtitleSetting.MIN_SCALE, SubtitleSetting.MAX_SCALE, 0.1f,
                value -> String.format(Locale.getDefault(), "%.1fx", value), SubtitleSetting::putScale);
        bindSlider(adjust.position.title, adjust.position.value, adjust.position.slider, R.string.subtitle_position,
                SubtitleSetting.getPosition(), SubtitleSetting.MIN_POSITION, SubtitleSetting.MAX_POSITION, 1f,
                value -> String.format(Locale.getDefault(), "%.0f%%", value), SubtitleSetting::putPosition);
        bindSlider(adjust.timeOffset.title, adjust.timeOffset.value, adjust.timeOffset.slider, R.string.subtitle_offset,
                SubtitleSetting.getOffsetMs(), SubtitleSetting.MIN_OFFSET_MS, SubtitleSetting.MAX_OFFSET_MS, 500f,
                value -> formatOffset(value), value -> SubtitleSetting.putOffsetMs(Math.round(value)));
    }

    private void bindTabs() {
        MaterialButton[] tabs = {binding.tabAppearance, binding.tabAdjust};
        for (MaterialButton tab : tabs) tab.setOnFocusChangeListener((view, focused) -> {
            if (focused) binding.tabGroup.check(tab.getId());
        });
        binding.tabGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            for (int i = 0; i < tabs.length; i++) if (checkedId == tabs[i].getId()) showTab(i);
        });
        binding.tabGroup.check(binding.tabAppearance.getId());
    }

    private void showTab(int index) {
        View[] roots = {binding.appearance.getRoot(), binding.adjust.getRoot()};
        currentTab = index;
        for (int i = 0; i < roots.length; i++) roots[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
    }

    private void onReset(View view) {
        if (currentTab == 0) SubtitleSetting.resetStyle();
        else SubtitleSetting.resetAdjust();
        bindAppearance();
        bindAdjust();
        applyStyle();
    }

    /** 原始模式下自定义项无效，仅在自定义模式展示；系统模式给出系统字幕设置入口。 */
    private void updateStyleVisibility() {
        boolean custom = SubtitleSetting.isCustomStyle();
        int visibility = custom ? View.VISIBLE : View.GONE;
        var appearance = binding.appearance;
        appearance.textSection.setVisibility(visibility);
        appearance.edgeStyleSection.setVisibility(visibility);
        appearance.edgeColorSection.setVisibility(visibility);
        appearance.backgroundSection.setVisibility(visibility);
        appearance.systemSetting.setVisibility(SubtitleSetting.isSystemStyle() ? View.VISIBLE : View.GONE);
    }

    private void bindOpacity(TextView title, TextView value, Slider slider, int titleRes, float initial, Consumer<Float> setter) {
        bindSlider(title, value, slider, titleRes, initial, SubtitleSetting.MIN_OPACITY, SubtitleSetting.MAX_OPACITY, 0.05f,
                amount -> String.format(Locale.getDefault(), "%.2f", amount), setter);
    }

    private void bindSlider(TextView title, TextView value, Slider slider, int titleRes, float initial, float min, float max, float step, Function<Float, String> formatter, Consumer<Float> setter) {
        title.setText(titleRes);
        float clamped = Math.clamp(initial, min, max);
        slider.clearOnChangeListeners();
        slider.setValueTo(max);
        if (min > 0f) slider.setValue(max);
        slider.setValueFrom(min);
        slider.setStepSize(step);
        float snapped = Math.clamp(min + Math.round((clamped - min) / step) * step, min, max);
        slider.setValue(snapped);
        value.setText(formatter.apply(snapped));
        slider.setLabelFormatter(formatter::apply);
        slider.addOnChangeListener((source, amount, fromUser) -> {
            if (!fromUser) return;
            setter.accept(amount);
            value.setText(formatter.apply(amount));
            applyStyle();
        });
    }

    private void setupChip(ChipGroup group, int checkedId, IntConsumer onChange) {
        group.setOnCheckedStateChangeListener(null);
        group.check(checkedId);
        group.setOnCheckedStateChangeListener((source, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            onChange.accept(checkedIds.get(0));
        });
    }

    private static String formatOffset(float valueMs) {
        if (Math.abs(valueMs) < 1f) return "0.0s";
        return String.format(Locale.getDefault(), "%+.1fs", valueMs / 1000f);
    }

    private void applyStyle() {
        try {
            SubtitleSetting.applyStyle(activity.getPlaybackSubtitleView());
            com.fongmi.android.tv.player.PlayerManager player = activity.getPlaybackPlayer();
            if (player != null) player.refreshSubtitleOffset();
        } catch (Throwable ignored) {
        }
    }

    private void openSystemCaptionSettings() {
        try {
            activity.startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    private int styleChip(int mode) {
        var appearance = binding.appearance;
        if (mode == SubtitleSetting.STYLE_SYSTEM) return appearance.styleSystem.getId();
        if (mode == SubtitleSetting.STYLE_CUSTOM) return appearance.styleCustom.getId();
        return appearance.styleOriginal.getId();
    }

    private int styleForChip(int checkedId) {
        var appearance = binding.appearance;
        if (checkedId == appearance.styleSystem.getId()) return SubtitleSetting.STYLE_SYSTEM;
        if (checkedId == appearance.styleCustom.getId()) return SubtitleSetting.STYLE_CUSTOM;
        return SubtitleSetting.STYLE_ORIGINAL;
    }

    private int textColorChip(int color) {
        var appearance = binding.appearance;
        if (color == SubtitleSetting.SUBTITLE_COLOR_YELLOW) return appearance.textYellow.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_CYAN) return appearance.textCyan.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_GREEN) return appearance.textGreen.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_ORANGE) return appearance.textOrange.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_PINK) return appearance.textPink.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_RED) return appearance.textRed.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_BLUE) return appearance.textBlue.getId();
        return appearance.textWhite.getId();
    }

    private int textColorForChip(int checkedId) {
        var appearance = binding.appearance;
        if (checkedId == appearance.textYellow.getId()) return SubtitleSetting.SUBTITLE_COLOR_YELLOW;
        if (checkedId == appearance.textCyan.getId()) return SubtitleSetting.SUBTITLE_COLOR_CYAN;
        if (checkedId == appearance.textGreen.getId()) return SubtitleSetting.SUBTITLE_COLOR_GREEN;
        if (checkedId == appearance.textOrange.getId()) return SubtitleSetting.SUBTITLE_COLOR_ORANGE;
        if (checkedId == appearance.textPink.getId()) return SubtitleSetting.SUBTITLE_COLOR_PINK;
        if (checkedId == appearance.textRed.getId()) return SubtitleSetting.SUBTITLE_COLOR_RED;
        if (checkedId == appearance.textBlue.getId()) return SubtitleSetting.SUBTITLE_COLOR_BLUE;
        return SubtitleSetting.SUBTITLE_COLOR_WHITE;
    }

    private int edgeChip(int edgeType) {
        var appearance = binding.appearance;
        if (edgeType == androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE) return appearance.edgeNone.getId();
        if (edgeType == androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW) return appearance.edgeShadow.getId();
        return appearance.edgeOutline.getId();
    }

    private int edgeForChip(int checkedId) {
        var appearance = binding.appearance;
        if (checkedId == appearance.edgeNone.getId()) return androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE;
        if (checkedId == appearance.edgeShadow.getId()) return androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW;
        return androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE;
    }

    private int edgeColorChip(int color) {
        var appearance = binding.appearance;
        if (color == SubtitleSetting.SUBTITLE_COLOR_WHITE) return appearance.edgeWhite.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_GRAY) return appearance.edgeGray.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_YELLOW) return appearance.edgeYellow.getId();
        return appearance.edgeBlack.getId();
    }

    private int edgeColorForChip(int checkedId) {
        var appearance = binding.appearance;
        if (checkedId == appearance.edgeWhite.getId()) return SubtitleSetting.SUBTITLE_COLOR_WHITE;
        if (checkedId == appearance.edgeGray.getId()) return SubtitleSetting.SUBTITLE_COLOR_GRAY;
        if (checkedId == appearance.edgeYellow.getId()) return SubtitleSetting.SUBTITLE_COLOR_YELLOW;
        return SubtitleSetting.SUBTITLE_COLOR_BLACK;
    }

    private int backgroundChip(int color) {
        var appearance = binding.appearance;
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_DIM) return appearance.backgroundDim.getId();
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_BLACK) return appearance.backgroundBlack.getId();
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_GRAY) return appearance.backgroundGray.getId();
        return appearance.backgroundTransparent.getId();
    }

    private int backgroundForChip(int checkedId) {
        var appearance = binding.appearance;
        if (checkedId == appearance.backgroundDim.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_DIM;
        if (checkedId == appearance.backgroundBlack.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_BLACK;
        if (checkedId == appearance.backgroundGray.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_GRAY;
        return android.graphics.Color.TRANSPARENT;
    }
}
