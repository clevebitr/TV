package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import com.fongmi.android.tv.R;

/**
 * 使用固定宽度时间文本的进度视图，避免时间位数变化时挤压进度条。
 */
@SuppressWarnings("UnstableApiUsage")
public class Md3SeekView extends PlayerSeekView {

    public Md3SeekView(Context context) {
        this(context, null);
    }

    public Md3SeekView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Md3SeekView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(
                context,
                attrs,
                defStyleAttr,
                R.layout.view_md3_seek,
                androidx.media3.ui.R.id.exo_position,
                androidx.media3.ui.R.id.exo_progress,
                androidx.media3.ui.R.id.exo_duration);
    }
}
