package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.TimeBar;

import com.fongmi.android.tv.R;

/**
 * 线形进度条，轨道与把手按 Material 3 的圆角样式绘制。
 * 轨道在把手两侧留出空隙，避免把手与轨道粘连。
 */
@SuppressWarnings("UnstableApiUsage")
public class Md3TimeBar extends DefaultTimeBar {

    private final Paint playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bufferedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unplayedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float barHeight;
    private final float thumbWidth;
    private final float thumbHeight;
    private final float thumbGap;

    private long position;
    private long bufferedPosition;
    private long duration;
    private long scrubPosition;
    private boolean scrubbing;

    public Md3TimeBar(Context context) {
        this(context, null);
    }

    public Md3TimeBar(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Md3TimeBar(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        barHeight = dp(context, 4);
        thumbWidth = dp(context, 4);
        thumbHeight = dp(context, 16);
        thumbGap = dp(context, 4);
        playedPaint.setColor(ContextCompat.getColor(context, R.color.white));
        bufferedPaint.setColor(ContextCompat.getColor(context, R.color.white_60));
        unplayedPaint.setColor(ContextCompat.getColor(context, R.color.white_20));
        thumbPaint.setColor(ContextCompat.getColor(context, R.color.white));
        addListener(new OnScrubListener() {
            @Override
            public void onScrubStart(TimeBar timeBar, long position) {
                scrubbing = true;
                scrubPosition = position;
                invalidate();
            }

            @Override
            public void onScrubMove(TimeBar timeBar, long position) {
                scrubPosition = position;
                invalidate();
            }

            @Override
            public void onScrubStop(TimeBar timeBar, long position, boolean canceled) {
                scrubbing = false;
                scrubPosition = position;
                invalidate();
            }
        });
    }

    @Override
    public void setPosition(long position) {
        this.position = position;
        super.setPosition(position);
    }

    @Override
    public void setBufferedPosition(long bufferedPosition) {
        this.bufferedPosition = bufferedPosition;
        super.setBufferedPosition(bufferedPosition);
    }

    @Override
    public void setDuration(long duration) {
        this.duration = duration;
        super.setDuration(duration);
    }

    @Override
    public void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        float trackLeft = getPaddingLeft();
        float trackRight = width - getPaddingRight();
        if (trackRight <= trackLeft) return;

        float centerY = height / 2f;
        float top = centerY - barHeight / 2f;
        float bottom = centerY + barHeight / 2f;
        float radius = barHeight / 2f;

        if (duration <= 0) {
            drawRoundedRect(canvas, trackLeft, trackRight, top, bottom, radius, unplayedPaint);
            return;
        }

        long displayPosition = scrubbing ? scrubPosition : position;
        float thumbX = trackLeft + (trackRight - trackLeft) * clamp(displayPosition) / duration;
        float thumbHalf = thumbWidth / 2f;
        float activeEnd = Math.max(trackLeft, thumbX - thumbHalf - thumbGap);
        float inactiveStart = Math.min(trackRight, thumbX + thumbHalf + thumbGap);

        drawRoundedRect(canvas, inactiveStart, trackRight, top, bottom, radius, unplayedPaint);
        float bufferedX = trackLeft + (trackRight - trackLeft) * clamp(bufferedPosition) / duration;
        if (bufferedX > inactiveStart) {
            drawRoundedRect(canvas, inactiveStart, Math.min(bufferedX, trackRight), top, bottom, radius, bufferedPaint);
        }
        drawRoundedRect(canvas, trackLeft, activeEnd, top, bottom, radius, playedPaint);

        float currentThumbHeight = scrubbing ? thumbHeight + dp(getContext(), 4) : thumbHeight;
        float thumbTop = centerY - currentThumbHeight / 2f;
        float thumbBottom = centerY + currentThumbHeight / 2f;
        rect.set(thumbX - thumbHalf, thumbTop, thumbX + thumbHalf, thumbBottom);
        canvas.drawRoundRect(rect, thumbHalf, thumbHalf, thumbPaint);
    }

    private long clamp(long value) {
        return Math.max(0, Math.min(value, duration));
    }

    private void drawRoundedRect(
            Canvas canvas, float left, float right, float top, float bottom, float radius, Paint paint) {
        if (right <= left) return;
        rect.set(left, top, right, bottom);
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    private static float dp(Context context, float value) {
        return value * context.getResources().getDisplayMetrics().density;
    }
}
