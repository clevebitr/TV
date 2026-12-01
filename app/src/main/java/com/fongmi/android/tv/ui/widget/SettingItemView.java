package com.fongmi.android.tv.ui.widget;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.R;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textview.MaterialTextView;

/**
 * 设置页的通用条目。
 *
 * <p>条目由标题、可选摘要与尾部队列组成。尾部队列按用途分为取值文本、箭头与开关三种，
 * 箭头与开关互斥。开关可见时点击整行即切换开关，其余情况由调用方设置点击事件。
 */
public class SettingItemView extends LinearLayout {

    public interface OnSwitchChangedListener {

        void onSwitchChanged(boolean checked);
    }

    private MaterialTextView title;
    private MaterialTextView summary;
    private MaterialTextView value;
    private ImageView icon;
    private ImageView chevron;
    private MaterialSwitch switchView;
    private OnSwitchChangedListener listener;
    private boolean internal;

    public SettingItemView(Context context) {
        this(context, null);
    }

    public SettingItemView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SettingItemView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs);
    }

    private void init(Context context, @Nullable AttributeSet attrs) {
        LayoutInflater.from(context).inflate(R.layout.view_setting_item, this);
        title = findViewById(R.id.itemTitle);
        summary = findViewById(R.id.itemSummary);
        value = findViewById(R.id.itemValue);
        icon = findViewById(R.id.itemIcon);
        chevron = findViewById(R.id.itemChevron);
        switchView = findViewById(R.id.itemSwitch);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(dp(56));
        setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
        setClickable(true);
        setFocusable(true);
        TypedValue background = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true)) setBackgroundResource(background.resourceId);
        super.setOnClickListener(view -> {
            if (switchView.getVisibility() == VISIBLE) switchView.toggle();
        });
        switchView.setOnCheckedChangeListener((button, checked) -> {
            if (!internal && listener != null) listener.onSwitchChanged(checked);
        });
        if (attrs == null) return;
        TypedArray array = context.obtainStyledAttributes(attrs, R.styleable.SettingItemView);
        String titleText = array.getString(R.styleable.SettingItemView_settingTitle);
        String summaryText = array.getString(R.styleable.SettingItemView_settingSummary);
        String valueText = array.getString(R.styleable.SettingItemView_settingValue);
        int iconRes = array.getResourceId(R.styleable.SettingItemView_settingIcon, 0);
        boolean showChevron = array.getBoolean(R.styleable.SettingItemView_settingChevron, true);
        boolean showSwitch = array.getBoolean(R.styleable.SettingItemView_settingSwitch, false);
        boolean checked = array.getBoolean(R.styleable.SettingItemView_settingChecked, false);
        setTitle(titleText);
        setSummary(summaryText);
        setValue(valueText);
        if (iconRes != 0) setIcon(iconRes);
        setSwitchVisible(showSwitch);
        setChevronVisible(showChevron && !showSwitch);
        setChecked(checked);
        array.recycle();
    }

    public void setTitle(CharSequence text) {
        title.setText(text);
    }

    public void setSummary(CharSequence text) {
        summary.setText(text);
        summary.setVisibility(isEmpty(text) ? GONE : VISIBLE);
    }

    public void setValue(CharSequence text) {
        value.setText(text);
        value.setVisibility(isEmpty(text) ? GONE : VISIBLE);
    }

    public void setIcon(int resId) {
        icon.setImageResource(resId);
        icon.setVisibility(VISIBLE);
    }

    public void setChevronVisible(boolean visible) {
        chevron.setVisibility(visible ? VISIBLE : GONE);
    }

    public void setSwitchVisible(boolean visible) {
        switchView.setVisibility(visible ? VISIBLE : GONE);
        if (visible) setChevronVisible(false);
    }

    public boolean isChecked() {
        return switchView.isChecked();
    }

    /**
     * 设置开关状态但不回调监听器，用于初始化与外部状态同步。
     */
    public void setChecked(boolean checked) {
        internal = true;
        switchView.setChecked(checked);
        internal = false;
    }

    public void setOnSwitchChangedListener(OnSwitchChangedListener listener) {
        this.listener = listener;
    }

    private boolean isEmpty(CharSequence text) {
        return text == null || text.length() == 0;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
