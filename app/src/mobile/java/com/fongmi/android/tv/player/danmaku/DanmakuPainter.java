package com.fongmi.android.tv.player.danmaku;

import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.text.TextPaint;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.android.SimpleTextCacheStuffer;

import com.fongmi.android.tv.setting.DanmakuConfig;

/**
 * 在 DanmakuFlameMaster 文本绘制之上补充颜色模式与阴影透明度。
 *
 * <p>颜色覆盖模式与渐变模式按文本散列稳定取色，避免同一弹幕每帧变色；配置对象由外部替换，
 * 切换后调用方需触发一次重绘。
 */
final class DanmakuPainter extends SimpleTextCacheStuffer {

    /** 房间聊天弹幕标记：固定颜色，不参与剧集弹幕的颜色覆盖与渐变。 */
    static final Object ROOM_TAG = new Object();

    private static final int[] PALETTE = {
            0xFFFFFFFF, 0xFFFFEB3B, 0xFF00E5FF, 0xFFFF80AB, 0xFFB2FF59,
            0xFFFFAB40, 0xFFB388FF, 0xFFFF5252, 0xFF69F0AE
    };

    private volatile DanmakuConfig config;

    DanmakuPainter(DanmakuConfig config) {
        this.config = config;
    }

    void setConfig(DanmakuConfig config) {
        this.config = config;
    }

    @Override
    protected void drawText(BaseDanmaku danmaku, String lineText, android.graphics.Canvas canvas, float left, float top, TextPaint paint, boolean fromWorkerThread) {
        DanmakuConfig current = config;
        Shader previousShader = paint.getShader();
        boolean shadowLayer = false;
        if (current != null && current.colorMode != DanmakuConfig.COLOR_MODE_DEFAULT && danmaku.tag != ROOM_TAG) {
            applyColorMode(danmaku, current, paint, left, top);
        }
        if (current != null && current.styleMode == DanmakuConfig.STYLE_SHADOW) {
            float textSize = paint.getTextSize() > 0 ? paint.getTextSize() : danmaku.textSize;
            float radius = Math.max(1.5f, textSize * 0.16f);
            int alpha = Math.round(255f * (1f - Math.clamp(current.shadowTransparency, 0f, 0.9f)));
            int color = (danmaku.textShadowColor & 0x00FFFFFF) | (alpha << 24);
            paint.setShadowLayer(radius, 0, 0, color);
            shadowLayer = true;
        }
        try {
            super.drawText(danmaku, lineText, canvas, left, top, paint, fromWorkerThread);
        } finally {
            paint.setShader(previousShader);
            if (shadowLayer) paint.clearShadowLayer();
        }
    }

    private void applyColorMode(BaseDanmaku danmaku, DanmakuConfig current, TextPaint paint, float left, float top) {
        int alpha = paint.getAlpha();
        int index = Math.floorMod(danmaku.text == null ? 0 : danmaku.text.toString().hashCode(), PALETTE.length);
        if (current.colorMode == DanmakuConfig.COLOR_MODE_GRADIENT) {
            int start = PALETTE[index];
            int end = PALETTE[(index + 3) % PALETTE.length];
            float width = Math.max(1f, danmaku.paintWidth);
            paint.setShader(new LinearGradient(left, top, left + width, top, start, end, Shader.TileMode.CLAMP));
        } else {
            paint.setShader(null);
            paint.setColor(PALETTE[index]);
            paint.setAlpha(alpha);
        }
    }

}
