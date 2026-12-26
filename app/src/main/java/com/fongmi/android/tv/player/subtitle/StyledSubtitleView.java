package com.fongmi.android.tv.player.subtitle;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.media3.common.text.Cue;
import androidx.media3.ui.CaptionStyleCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 自绘字幕视图：支持多行、富文本着色、屏幕两端与上下定位，
 * 并在描边模式下保留内嵌颜色，弥补 Media3 SubtitleView 的限制。
 */
public final class StyledSubtitleView extends View {

    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint edgePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private List<Cue> cues = Collections.emptyList();
    private CaptionStyleCompat style = CaptionStyleCompat.DEFAULT;
    private float fractionalTextSize = 0.046f;
    private float bottomPaddingFraction = 0.04f;
    private boolean respectEmbeddedTextSize;

    public StyledSubtitleView(Context context) {
        super(context);
        setWillNotDraw(false);
    }

    public void setCues(@Nullable List<Cue> value) {
        List<Cue> next = value == null || value.isEmpty() ? Collections.emptyList() : new ArrayList<>(value);
        if (sameCues(cues, next)) return;
        cues = next;
        invalidate();
    }

    public void setStyle(@Nullable CaptionStyleCompat value) {
        CaptionStyleCompat next = value == null ? CaptionStyleCompat.DEFAULT : value;
        if (style.equals(next)) return;
        style = next;
        invalidate();
    }

    public void setFractionalTextSize(float value) {
        if (fractionalTextSize == value) return;
        fractionalTextSize = value;
        invalidate();
    }

    /** 原始样式模式下保留字幕内嵌字号；强制样式模式下由用户字号覆盖。 */
    public void setRespectEmbeddedTextSize(boolean value) {
        if (respectEmbeddedTextSize == value) return;
        respectEmbeddedTextSize = value;
        invalidate();
    }

    public void setBottomPaddingFraction(float value) {
        if (bottomPaddingFraction == value) return;
        bottomPaddingFraction = value;
        invalidate();
    }

    private static boolean sameCues(List<Cue> first, List<Cue> second) {
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) if (first.get(i) != second.get(i)) return false;
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cues.isEmpty()) return;
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        for (Cue cue : cues) drawCue(canvas, cue, width, height);
    }

    private void drawCue(Canvas canvas, Cue cue, int width, int height) {
        if (cue.bitmap != null) {
            drawBitmapCue(canvas, cue, width, height);
            return;
        }
        CharSequence text = cue.text;
        if (text == null || text.length() == 0) return;
        float textSize = resolveTextSize(cue, height);
        boolean positionSet = cue.position != Cue.DIMEN_UNSET;
        int anchorX = positionSet && cue.positionAnchor != Cue.TYPE_UNSET ? cue.positionAnchor : Cue.ANCHOR_TYPE_MIDDLE;
        Layout.Alignment alignment = resolveAlignment(cue, positionSet, anchorX);
        float sizeFraction = cue.size != Cue.DIMEN_UNSET ? Math.clamp(cue.size, 0.05f, 1f) : 1f;
        int layoutWidth = Math.max(1, Math.round(width * sizeFraction));

        textPaint.setTextSize(textSize);
        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setColor(style.foregroundColor);
        StaticLayout layout = buildLayout(text, alignment, layoutWidth, textPaint);
        if (layout == null) return;
        int layoutHeight = layout.getHeight();

        float left;
        if (positionSet) {
            // 按实际行范围计算文本边界，避免 StaticLayout 整屏宽度让 position/anchor 全部退化为 0
            float minLeft = Float.MAX_VALUE;
            float maxRight = 0f;
            for (int i = 0; i < layout.getLineCount(); i++) {
                minLeft = Math.min(minLeft, layout.getLineLeft(i));
                maxRight = Math.max(maxRight, layout.getLineRight(i));
            }
            if (maxRight <= 0f || minLeft == Float.MAX_VALUE) {
                minLeft = 0f;
                maxRight = layoutWidth;
            }
            float posX = cue.position;
            left = switch (anchorX) {
                case Cue.ANCHOR_TYPE_START -> width * posX - minLeft;
                case Cue.ANCHOR_TYPE_END -> width * posX - maxRight;
                default -> width * posX - (minLeft + maxRight) / 2f;
            };
            float minOffset = -minLeft;
            float maxOffset = Math.max(minOffset, width - maxRight);
            left = Math.max(minOffset, Math.min(left, maxOffset));
        } else {
            left = Math.max(0f, (width - layoutWidth) / 2f);
        }
        float top = resolveTop(cue, layout, layoutHeight, height);
        top = Math.max(0f, Math.min(top, Math.max(0f, height - layoutHeight)));

        canvas.save();
        canvas.translate(left, top);
        drawBackground(canvas, layout);
        drawText(canvas, text, layout, alignment, layoutWidth, textSize);
        canvas.restore();
    }

    private float resolveTextSize(Cue cue, int height) {
        if (respectEmbeddedTextSize && cue.textSize != Cue.DIMEN_UNSET) {
            if (cue.textSizeType == Cue.TEXT_SIZE_TYPE_ABSOLUTE) return Math.max(1f, cue.textSize);
            return Math.max(1f, cue.textSize * height);
        }
        return Math.max(1f, fractionalTextSize * height);
    }

    private static Layout.Alignment resolveAlignment(Cue cue, boolean positionSet, int anchorX) {
        if (cue.textAlignment != null) return cue.textAlignment;
        if (positionSet && anchorX == Cue.ANCHOR_TYPE_START) return Layout.Alignment.ALIGN_NORMAL;
        if (positionSet && anchorX == Cue.ANCHOR_TYPE_END) return Layout.Alignment.ALIGN_OPPOSITE;
        return Layout.Alignment.ALIGN_CENTER;
    }

    private float resolveTop(Cue cue, StaticLayout layout, int layoutHeight, int height) {
        if (cue.line == Cue.DIMEN_UNSET) return height * (1f - bottomPaddingFraction) - layoutHeight;
        int lineType = cue.lineType == Cue.TYPE_UNSET ? Cue.LINE_TYPE_FRACTION : cue.lineType;
        int anchor = cue.lineAnchor;
        float reference;
        if (lineType == Cue.LINE_TYPE_NUMBER) {
            float lineHeight = layout.getLineCount() > 0 ? layout.getLineBottom(0) - layout.getLineTop(0) : layoutHeight;
            reference = cue.line >= 0 ? cue.line * lineHeight : height + (cue.line + 1) * lineHeight;
            if (anchor == Cue.TYPE_UNSET) anchor = cue.line >= 0 ? Cue.ANCHOR_TYPE_START : Cue.ANCHOR_TYPE_END;
        } else {
            // 分数行号支持负值，表示从画面底部向上起算
            float fraction = cue.line < 0f ? 1f + Math.clamp(cue.line, -1f, 0f) : Math.clamp(cue.line, 0f, 1f);
            reference = height * fraction;
            if (anchor == Cue.TYPE_UNSET) anchor = Cue.ANCHOR_TYPE_END;
        }
        return switch (anchor) {
            case Cue.ANCHOR_TYPE_START -> reference;
            case Cue.ANCHOR_TYPE_MIDDLE -> reference - layoutHeight / 2f;
            default -> reference - layoutHeight;
        };
    }

    private void drawBackground(Canvas canvas, StaticLayout layout) {
        int color = style.backgroundColor;
        if (android.graphics.Color.alpha(color) == 0) return;
        backgroundPaint.setColor(color);
        backgroundPaint.setStyle(Paint.Style.FILL);
        float radius = Math.max(2f, textPaint.getTextSize() * 0.08f);
        float padV = Math.max(1f, textPaint.getTextSize() * 0.06f);
        for (int i = 0; i < layout.getLineCount(); i++) {
            float lineLeft = layout.getLineLeft(i);
            float lineRight = layout.getLineRight(i);
            if (lineRight <= lineLeft) continue;
            rect.set(lineLeft - padV, layout.getLineTop(i) - padV, lineRight + padV, layout.getLineBottom(i) + padV);
            canvas.drawRoundRect(rect, radius, radius, backgroundPaint);
        }
    }

    private void drawText(Canvas canvas, CharSequence text, StaticLayout layout, Layout.Alignment alignment, int layoutWidth, float textSize) {
        int edgeType = style.edgeType;
        if (edgeType == CaptionStyleCompat.EDGE_TYPE_OUTLINE) {
            edgePaint.setTextSize(textSize);
            edgePaint.setTypeface(Typeface.DEFAULT);
            edgePaint.setColor(style.edgeColor);
            edgePaint.setStyle(Paint.Style.STROKE);
            edgePaint.setStrokeWidth(Math.max(1.5f, textSize * 0.09f));
            edgePaint.setStrokeJoin(Paint.Join.ROUND);
            edgePaint.setStrokeCap(Paint.Cap.ROUND);
            StaticLayout edgeLayout = buildLayout(stripColorSpans(text), alignment, layoutWidth, edgePaint);
            if (edgeLayout != null) edgeLayout.draw(canvas);
        } else if (edgeType == CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW) {
            edgePaint.setTextSize(textSize);
            edgePaint.setTypeface(Typeface.DEFAULT);
            edgePaint.setColor(style.edgeColor);
            edgePaint.setStyle(Paint.Style.FILL);
            float offset = Math.max(1.5f, textSize * 0.05f);
            canvas.save();
            canvas.translate(offset, offset);
            StaticLayout shadowLayout = buildLayout(stripColorSpans(text), alignment, layoutWidth, edgePaint);
            if (shadowLayout != null) shadowLayout.draw(canvas);
            canvas.restore();
        }
        textPaint.setStyle(Paint.Style.FILL);
        textPaint.setColor(style.foregroundColor);
        textPaint.clearShadowLayer();
        layout.draw(canvas);
    }

    private void drawBitmapCue(Canvas canvas, Cue cue, int width, int height) {
        Bitmap bitmap = cue.bitmap;
        if (bitmap == null || bitmap.isRecycled() || bitmap.getHeight() <= 0) return;
        float targetHeight = cue.bitmapHeight != Cue.DIMEN_UNSET ? cue.bitmapHeight * height : bitmap.getHeight();
        float scale = targetHeight / bitmap.getHeight();
        float bitmapWidth = bitmap.getWidth() * scale;
        boolean positionSet = cue.position != Cue.DIMEN_UNSET;
        float posX = positionSet ? cue.position : 0.5f;
        int anchorX = positionSet && cue.positionAnchor != Cue.TYPE_UNSET ? cue.positionAnchor : Cue.ANCHOR_TYPE_MIDDLE;
        float left = switch (anchorX) {
            case Cue.ANCHOR_TYPE_START -> width * posX;
            case Cue.ANCHOR_TYPE_END -> width * posX - bitmapWidth;
            default -> width * posX - bitmapWidth / 2f;
        };
        float top;
        if (cue.line == Cue.DIMEN_UNSET) {
            top = height * (1f - bottomPaddingFraction) - targetHeight;
        } else {
            float line = cue.line;
            float reference = line < 0 ? height * (1f + Math.clamp(line, -1f, 0f)) : height * Math.clamp(line, 0f, 1f);
            int anchor = cue.lineAnchor;
            top = switch (anchor) {
                case Cue.ANCHOR_TYPE_START -> reference;
                case Cue.ANCHOR_TYPE_MIDDLE -> reference - targetHeight / 2f;
                default -> reference - targetHeight;
            };
        }
        rect.set(left, top, left + bitmapWidth, top + targetHeight);
        canvas.drawBitmap(bitmap, null, rect, null);
    }

    @Nullable
    private static StaticLayout buildLayout(CharSequence text, Layout.Alignment alignment, int width, TextPaint paint) {
        try {
            return StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, width))
                    .setAlignment(alignment)
                    .setIncludePad(false)
                    .setLineSpacing(0f, 1.0f)
                    .build();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 边线层去掉颜色 span，保证描边颜色统一，填充层再还原彩色文字。 */
    private static CharSequence stripColorSpans(CharSequence text) {
        if (!(text instanceof Spanned)) return text;
        SpannableStringBuilder builder = new SpannableStringBuilder(text);
        for (ForegroundColorSpan span : builder.getSpans(0, builder.length(), ForegroundColorSpan.class)) builder.removeSpan(span);
        for (BackgroundColorSpan span : builder.getSpans(0, builder.length(), BackgroundColorSpan.class)) builder.removeSpan(span);
        return builder;
    }
}
