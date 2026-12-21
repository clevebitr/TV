package com.fongmi.android.tv.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.R;

/**
 * 设置页的分组容器。
 *
 * <p>负责圆角底板、外轮廓裁剪与条目之间的分隔线，条目本身无需再绘制背景。
 */
public class SettingGroupView extends LinearLayout {

    public SettingGroupView(Context context) {
        this(context, null);
    }

    public SettingGroupView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SettingGroupView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.bg_setting_group);
        setClipToOutline(true);
        setShowDividers(SHOW_DIVIDER_MIDDLE);
        setDividerDrawable(ContextCompat.getDrawable(context, R.drawable.divider_setting_group));
    }
}
