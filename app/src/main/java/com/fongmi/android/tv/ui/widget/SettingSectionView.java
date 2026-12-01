package com.fongmi.android.tv.ui.widget;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;

import com.fongmi.android.tv.R;

/**
 * 设置页的分组标题。
 *
 * <p>统一分组标题的字号、字距与上下留白，避免各页面重复书写。
 */
public class SettingSectionView extends AppCompatTextView {

    public SettingSectionView(Context context) {
        this(context, null);
    }

    public SettingSectionView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SettingSectionView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setTextAppearance(R.style.TextAppearance_App_SettingSection);
        setPadding(dp(16), dp(20), dp(16), dp(8));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
