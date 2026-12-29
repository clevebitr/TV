package com.fongmi.android.tv.player.danmaku;

import android.graphics.Color;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.DanmakuConfig;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.UriUtil;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import master.flame.danmaku.controller.DrawHandler;
import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.Duration;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.danmaku.util.DanmakuUtils;
import master.flame.danmaku.ui.widget.DanmakuView;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 移动端弹幕渲染控制器。
 *
 * <p>渲染由 DanmakuFlameMaster 的 {@link DanmakuView} 承担，时间轴使用外部时钟：主线程每帧采样
 * Media3 播放位置写入 volatile，绘制线程只读取该值，避免跨线程调用 Player。播放、暂停、seek、
 * 倍速与一起看 tempo 均通过播放位置与 Player.Listener 同步。
 */
// 绘制线程只读采样位置并等待准备回调
// agents see: .agents/memories/codes/danmaku-DanmakuPlayer#外部时钟避免跨线程
public final class DanmakuPlayer {

    private static final String TAG = "TV-Danmaku";
    static final long MAX_CONTENT_BYTES = 32L * 1024 * 1024;
    private static final float BASE_TEXT_SP = 14f;
    private static final long ROOM_HIDE_DELAY_MS = 800;
    private static final int ROOM_TEXT_COLOR = 0xFF4DD0E1;
    private static final int ROOM_SHADOW_COLOR = 0xE6000000;

    private final DanmakuView view;
    /** 阻塞式加载需随页面关闭可中断，按工具地图例外使用命名守护线程。 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "DanmakuLoader");
        thread.setDaemon(true);
        return thread;
    });
    private final String loadTag = "DanmakuPlayer:" + System.identityHashCode(this);
    private final AtomicBoolean boundsUpdating = new AtomicBoolean(false);
    private final List<String> pendingSend = new ArrayList<>();
    private final List<String> pendingRoom = new ArrayList<>();
    private final Runnable roomVisibilityTask = this::updateVisibility;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            clockPosted = false;
            if (!playing || player == null) return;
            updateClock();
            postClockFrame();
        }
    };

    private final DrawHandler.Callback drawCallback = new DrawHandler.Callback() {
        @Override
        public void prepared() {
            int token = activePrepareToken;
            App.post(() -> onPrepared(token));
        }

        @Override
        public void updateTimer(master.flame.danmaku.danmaku.model.DanmakuTimer timer) {
        }

        @Override
        public void danmakuShown(BaseDanmaku danmaku) {
        }

        @Override
        public void drawingFinished() {
        }
    };

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            syncPlayState(false);
        }

        @Override
        public void onPlaybackStateChanged(int playbackState) {
            syncPlayState(false);
        }

        @Override
        public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
            onSeek();
        }
    };

    private Player player;
    private DanmakuContext context;
    private DanmakuPainter painter;
    private DanmakuParser parser;
    private DanmakuConfig config = DanmakuSetting.getConfig();
    private String source = "";
    private String episodeContent;
    private String rawContent;
    private long roomHoldUntil;
    private volatile long clockPositionMs;
    private boolean playing;
    private boolean started;
    private boolean enabled = true;
    private boolean layerVisible = true;
    private boolean fullscreen;
    private boolean prepared;
    private boolean ready;
    private boolean loading;
    private boolean clockPosted;
    private int generation;
    private volatile int prepareToken;
    private volatile int activePrepareToken;
    private volatile Call loadCall;
    private int videoWidth;
    private int videoHeight;
    private int[] appliedMargins = new int[4];

    public DanmakuPlayer(DanmakuView view) {
        this.view = view;
        view.setClickable(false);
        view.setFocusable(false);
        view.setFocusableInTouchMode(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.enableDanmakuDrawingCache(false);
        view.setOnTouchListener((v, event) -> false);
        view.setCallback(drawCallback);
        view.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            applyVideoBounds();
            if (context != null && config != null) applyMaxLines(config, view.getResources().getDisplayMetrics().density);
        });
    }

    public void bind(Player player) {
        if (this.player == player) {
            syncPlayState(true);
            return;
        }
        unbind();
        this.player = player;
        if (player != null) player.addListener(playerListener);
        updateClock();
        syncPlayState(true);
    }

    public void unbind() {
        if (player != null) player.removeListener(playerListener);
        player = null;
        playing = false;
        stopClockLoop();
        if (prepared && ready && started) view.pause();
    }

    public void release() {
        generation++;
        cancelLoad();
        executor.shutdownNow();
        unbind();
        stopClockLoop();
        App.removeCallbacks(roomVisibilityTask);
        view.stop();
        episodeContent = null;
        rawContent = null;
        pendingSend.clear();
        pendingRoom.clear();
        roomHoldUntil = 0;
        prepared = false;
        ready = false;
        loading = false;
        started = false;
    }

    public void setSource(Danmaku source) {
        setSource(source == null ? null : source.getUri());
    }

    public void setSource(android.net.Uri uri) {
        setSourceInternal(uri == null ? "" : uri.toString());
    }

    public void setSourceInternal(String value) {
        if (Objects.equals(source, value) && (prepared || loading || value.isEmpty() || episodeContent != null)) return;
        source = value;
        generation++;
        cancelLoad();
        episodeContent = null;
        rawContent = null;
        parser = null;
        loading = false;
        pendingSend.clear();
        pendingRoom.clear();
        roomHoldUntil = 0;
        App.removeCallbacks(roomVisibilityTask);
        stopView();
        prepared = false;
        ready = false;
        started = false;
        if (value.isEmpty()) return;
        int currentGeneration = generation;
        long durationMs = 0;
        if (player != null) {
            long duration = player.getDuration();
            if (duration > 0 && duration != C.TIME_UNSET) durationMs = duration;
        }
        long sourceDurationMs = durationMs;
        loading = true;
        AppLog.i(TAG, "load source host=" + UriUtil.host(value) + " durationMs=" + durationMs);
        executor.execute(() -> {
            if (currentGeneration != generation) return;
            try {
                String content = readContent(value, sourceDurationMs, () -> currentGeneration != generation);
                App.post(() -> {
                    if (currentGeneration != generation) return;
                    loading = false;
                    onContentLoaded(content);
                });
            } catch (Exception e) {
                AppLog.w(TAG, "load failed", e);
                App.post(() -> {
                    if (currentGeneration != generation) return;
                    loading = false;
                    onContentLoaded(null);
                });
            }
        });
    }

    public void setConfig(DanmakuConfig config) {
        if (config == null) return;
        DanmakuConfig previous = this.config;
        this.config = config;
        if (painter != null) painter.setConfig(config);
        if (context == null) return;
        applyContextConfig(config);
        if (!prepared || rawContent == null) return;
        boolean showChanged = previous.showScroll != config.showScroll || previous.showTop != config.showTop || previous.showBottom != config.showBottom || previous.showReverse != config.showReverse || previous.showPositioned != config.showPositioned || previous.showSubtitle != config.showSubtitle || previous.showSpecial != config.showSpecial;
        if (showChanged) {
            startPrepared();
            return;
        }
        boolean durationChanged = previous.durationMs != config.durationMs || previous.fixedDurationMs != config.fixedDurationMs;
        if (durationChanged && parser != null) {
            parser.updateDurations(config.durationMs, config.fixedDurationMs);
            context.mGlobalFlagValues.updateMeasureFlag();
            context.mGlobalFlagValues.updateVisibleFlag();
        }
        if (previous.timeOffsetMs != config.timeOffsetMs) {
            updateClock();
            if (started && ready) {
                view.seekTo(clockPositionMs);
                if (!playing) view.pause();
            }
        }
        view.forceRender();
        view.invalidate();
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        AppLog.i(TAG, "enabled=" + enabled + " layerVisible=" + layerVisible);
        // 剧集弹幕开关只影响剧集弹幕，房间弹幕保持可用：关闭时改用空解析器。
        if (!enabled) {
            pendingSend.clear();
            if (rawContent != null && !rawContent.isEmpty()) {
                rawContent = "";
                startPrepared();
            }
        } else if (episodeContent != null && !episodeContent.isEmpty() && (rawContent == null || rawContent.isEmpty())) {
            rawContent = episodeContent;
            startPrepared();
        }
        updateVisibility();
    }

    public void setLayerVisible(boolean visible) {
        if (layerVisible == visible) return;
        layerVisible = visible;
        updateVisibility();
    }

    /** 全屏时弹幕层改用整屏高度，行数与滚动区域随之重算；非全屏仍贴合视频画面。 */
    public void setFullscreen(boolean fullscreen) {
        if (this.fullscreen == fullscreen) return;
        this.fullscreen = fullscreen;
        applyVideoBounds();
        if (context != null && config != null) applyMaxLines(config, view.getResources().getDisplayMetrics().density);
    }

    public void setVideoSize(VideoSize size) {
        if (size == null) return;
        videoWidth = size.width;
        videoHeight = size.height;
        applyVideoBounds();
    }

    public void onWebPlaybackChanged(boolean webActive) {
        setLayerVisible(!webActive);
    }

    public void seekToCurrent() {
        onSeek();
    }

    private void onSeek() {
        updateClock();
        if (!prepared || !ready || !started) return;
        AppLog.i(TAG, "seek clock=" + clockPositionMs);
        view.seekTo(clockPositionMs);
        if (!playing) view.pause();
        else view.resume();
    }

    private void onContentLoaded(String content) {
        if (content == null || content.trim().isEmpty()) {
            episodeContent = null;
            rawContent = "";
            // 加载失败时若有房间消息待显示，用空解析器推进一次，避免队列永久卡住。
            if (!pendingRoom.isEmpty()) {
                startPrepared();
            } else {
                rawContent = null;
                stopView();
                prepared = false;
                ready = false;
                started = false;
                updateVisibility();
            }
            Notify.show(content == null ? R.string.error_danmaku_load : R.string.error_danmaku_empty);
            return;
        }
        episodeContent = content;
        AppLog.i(TAG, "content loaded length=" + content.length() + " enabled=" + enabled);
        if (enabled) {
            rawContent = content;
            startPrepared();
        } else {
            rawContent = "";
            if (!pendingRoom.isEmpty()) startPrepared();
            else updateVisibility();
        }
    }

    private void startPrepared() {
        if (rawContent == null) return;
        stopView();
        ensureContext();
        applyContextConfig(config);
        parser = new DanmakuParser(rawContent, config);
        ready = false;
        activePrepareToken = ++prepareToken;
        AppLog.i(TAG, "prepare rawLength=" + rawContent.length() + " enabled=" + enabled + " layerVisible=" + layerVisible);
        view.prepare(parser, context);
        prepared = true;
        started = false;
        updateClock();
        updateVisibility();
        playing = false;
        syncPlayState(true);
    }

    private void stopView() {
        started = false;
        ready = false;
        view.stop();
        view.clear();
    }

    private boolean roomActive() {
        return !pendingRoom.isEmpty() || SystemClock.elapsedRealtime() < roomHoldUntil;
    }

    private void onPrepared(int token) {
        if (token != prepareToken || !prepared || !view.isPrepared()) return;
        ready = true;
        updateClock();
        boolean visible = isLayerVisible();
        int parsed = parser == null ? -1 : parser.getParsedCount();
        AppLog.i(TAG, "prepared parsed=" + parsed + " playing=" + playing + " visible=" + visible + " clock=" + clockPositionMs + " view=" + view.getWidth() + "x" + view.getHeight());
        if (parsed == 0 && rawContent != null && !rawContent.isEmpty()) Notify.show(R.string.error_danmaku_empty);
        if (playing && visible) {
            view.start(clockPositionMs);
            started = true;
            postClockFrame();
        }
        flushPending();
    }

    private void ensureContext() {
        if (context != null) return;
        context = DanmakuContext.create();
        painter = new DanmakuPainter(config);
        context.setCacheStuffer(painter, null);
        context.timeSource = () -> clockPositionMs;
        context.updateMethod = 0;
    }

    private void applyContextConfig(DanmakuConfig config) {
        ensureContext();
        float density = view.getResources().getDisplayMetrics().density;
        float baseTextPx = BASE_TEXT_SP * density * config.textScale;
        context.setScaleTextSize(config.textScale);
        context.setDanmakuTransparency(1f - clamp(config.transparency, 0f, 0.9f));
        context.setDanmakuBold(config.textBold);
        applyStyle(config, baseTextPx);
        context.setMaximumVisibleSizeInScreen(config.maxOnScreen);
        context.scrollGapRatio = config.scrollGapRatio;
        context.setDanmakuMargin(Math.max(0, Math.round((config.lineSpacing - 1f) * BASE_TEXT_SP * density * config.textScale)));
        context.mDanmakuFactory.customMaxDuration = Math.max(15000L, Math.max(config.durationMs, config.fixedDurationMs)) + 1000L;
        applyMaxLines(config, density);
    }

    private void applyStyle(DanmakuConfig config, float baseTextPx) {
        switch (config.styleMode) {
            case DanmakuConfig.STYLE_NONE -> context.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_NONE);
            case DanmakuConfig.STYLE_SHADOW -> context.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_SHADOW, Math.max(1.5f, baseTextPx * 0.16f));
            case DanmakuConfig.STYLE_PROJECTION -> context.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_PROJECTION,
                    Math.max(1f, baseTextPx * config.projectionOffsetXMultiplier),
                    Math.max(1f, baseTextPx * config.projectionOffsetYMultiplier),
                    Math.round(255f * (1f - clamp(config.projectionTransparency, 0f, 0.9f))));
            default -> context.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, Math.max(1f, baseTextPx * config.strokeWidthMultiplier));
        }
    }

    private void applyMaxLines(DanmakuConfig config, float density) {
        int height = view.getHeight();
        if (height <= 0 || density <= 0) return;
        float lineHeight = Math.max(1f, BASE_TEXT_SP * density * config.textScale * 1.2f);
        int autoScroll = Math.max(1, (int) Math.floor(height * clamp(config.scrollAreaRatio, 0.1f, 1.0f) / lineHeight));
        int fullLines = Math.max(1, (int) Math.floor(height / lineHeight));
        int scroll = config.maxScrollLines > 0 ? config.maxScrollLines : autoScroll;
        int top = config.maxTopLines > 0 ? config.maxTopLines : fullLines;
        int bottom = config.maxBottomLines > 0 ? config.maxBottomLines : fullLines;
        Map<Integer, Integer> lines = new HashMap<>();
        lines.put(BaseDanmaku.TYPE_SCROLL_RL, scroll);
        lines.put(BaseDanmaku.TYPE_SCROLL_LR, scroll);
        lines.put(BaseDanmaku.TYPE_FIX_TOP, top);
        lines.put(BaseDanmaku.TYPE_FIX_BOTTOM, bottom);
        context.setMaximumLines(lines);
        context.mGlobalFlagValues.updateFilterFlag();
    }

    private boolean isLayerVisible() {
        return layerVisible && (enabled || roomActive());
    }

    private void updateVisibility() {
        // 房间消息超过保持窗口仍未等到解析器就绪时丢弃，避免队列长期占用可见性。
        if (!pendingRoom.isEmpty() && SystemClock.elapsedRealtime() >= roomHoldUntil) pendingRoom.clear();
        boolean visible = isLayerVisible();
        view.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        if (!visible) {
            stopClockLoop();
            view.hide();
            return;
        }
        view.show();
        if (prepared) syncPlayState(true);
    }

    private void syncPlayState(boolean force) {
        boolean nowPlaying = player != null && player.isPlaying() && player.getPlaybackState() != Player.STATE_ENDED;
        if (!force && nowPlaying == playing) {
            updateClock();
            return;
        }
        if (playing != nowPlaying) AppLog.i(TAG, "playing=" + nowPlaying + " prepared=" + prepared + " ready=" + ready + " started=" + started + " enabled=" + enabled + " layerVisible=" + layerVisible + " clock=" + clockPositionMs);
        playing = nowPlaying;
        boolean visible = isLayerVisible();
        if (nowPlaying) {
            updateClock();
            if (prepared && ready && visible) {
                if (!started) {
                    view.start(clockPositionMs);
                    started = true;
                } else {
                    view.resume();
                }
                postClockFrame();
            } else {
                stopClockLoop();
            }
        } else {
            updateClock();
            stopClockLoop();
            if (prepared && ready && started) view.pause();
        }
    }

    public void sendNow(String text) {
        if (text == null || text.trim().isEmpty()) return;
        AppLog.i(TAG, "sendNow requested");
        if (!enabled || !layerVisible) return;
        if (!prepared || rawContent == null) {
            pendingSend.add(text);
            ensurePreparedEmpty();
            return;
        }
        if (!ready) {
            pendingSend.add(text);
            syncPlayState(true);
            return;
        }
        if (playing && !started) syncPlayState(true);
        showNow(text);
    }

    private void ensurePreparedEmpty() {
        if (prepared || loading) return;
        generation++;
        cancelLoad();
        rawContent = "";
        startPrepared();
    }

    private void flushPending() {
        if (!ready) return;
        if (!pendingSend.isEmpty()) {
            List<String> items = new ArrayList<>(pendingSend);
            pendingSend.clear();
            for (String item : items) showNow(item);
        }
        if (!pendingRoom.isEmpty()) {
            List<String> items = new ArrayList<>(pendingRoom);
            pendingRoom.clear();
            for (String item : items) showRoomNow(item);
        }
    }

    /**
     * 房间聊天弹幕：昵称前缀加固定标识色，不受剧集弹幕开关、颜色覆盖与类型显隐影响。
     */
    public void showRoomDanmaku(String sender, String message) {
        if (message == null || message.trim().isEmpty() || !layerVisible) return;
        String name = sender == null ? "" : sender.trim();
        String text = message.replace('\r', ' ').replace('\n', ' ').trim();
        String line = name.isEmpty() ? text : name + ": " + text;
        if (line.length() > 200) line = line.substring(0, 200);
        AppLog.i(TAG, "room danmaku received");
        long duration = config == null ? 4500L : Math.max(2000L, config.durationMs);
        roomHoldUntil = SystemClock.elapsedRealtime() + duration + ROOM_HIDE_DELAY_MS;
        scheduleRoomHide();
        updateVisibility();
        if (!prepared || rawContent == null) {
            pendingRoom.add(line);
            ensurePreparedEmpty();
            return;
        }
        if (!ready) {
            pendingRoom.add(line);
            syncPlayState(true);
            return;
        }
        if (playing && !started) syncPlayState(true);
        showRoomNow(line);
    }

    private void scheduleRoomHide() {
        long delay = Math.max(500L, roomHoldUntil - SystemClock.elapsedRealtime());
        App.post(roomVisibilityTask, delay);
    }

    private void showRoomNow(String line) {
        ensureContext();
        BaseDanmaku item = context.mDanmakuFactory.createDanmaku(BaseDanmaku.TYPE_SCROLL_RL, context);
        if (item == null) return;
        float density = view.getResources().getDisplayMetrics().density;
        item.setTime(clockPositionMs);
        item.duration = new Duration(config == null ? 4500L : config.durationMs);
        item.textSize = BASE_TEXT_SP * density;
        item.textColor = ROOM_TEXT_COLOR;
        item.textShadowColor = ROOM_SHADOW_COLOR;
        item.priority = 1;
        item.tag = DanmakuPainter.ROOM_TAG;
        DanmakuUtils.fillText(item, line);
        view.addDanmaku(item);
        view.forceRender();
        view.invalidate();
    }

    private void showNow(String text) {
        DanmakuParser.Immediate immediate = DanmakuParser.parseImmediate(text);
        if (immediate == null) return;
        int type = mapImmediateType(immediate.mode());
        if (type < 0 || !isImmediateVisible(type)) return;
        ensureContext();
        BaseDanmaku item = context.mDanmakuFactory.createDanmaku(type, context);
        if (item == null) return;
        float density = view.getResources().getDisplayMetrics().density;
        item.setTime(clockPositionMs);
        item.duration = new Duration(type == BaseDanmaku.TYPE_FIX_TOP || type == BaseDanmaku.TYPE_FIX_BOTTOM ? config.fixedDurationMs : config.durationMs);
        item.textSize = immediate.textSizeSp() * density;
        item.textColor = 0xFF000000 | immediate.color();
        item.textShadowColor = (immediate.color() & 0xFFFFFF) == 0 ? Color.WHITE : Color.BLACK;
        DanmakuUtils.fillText(item, immediate.text());
        view.addDanmaku(item);
        view.forceRender();
        view.invalidate();
        AppLog.i(TAG, "sendNow added type=" + type + " clock=" + clockPositionMs);
    }

    private int mapImmediateType(int mode) {
        return switch (mode) {
            case 1, 2, 3 -> BaseDanmaku.TYPE_SCROLL_RL;
            case 4 -> BaseDanmaku.TYPE_FIX_BOTTOM;
            case 5 -> BaseDanmaku.TYPE_FIX_TOP;
            case 6 -> BaseDanmaku.TYPE_SCROLL_LR;
            default -> -1;
        };
    }

    private boolean isImmediateVisible(int type) {
        return switch (type) {
            case BaseDanmaku.TYPE_SCROLL_RL -> config.showScroll;
            case BaseDanmaku.TYPE_SCROLL_LR -> config.showReverse;
            case BaseDanmaku.TYPE_FIX_TOP -> config.showTop;
            case BaseDanmaku.TYPE_FIX_BOTTOM -> config.showBottom;
            default -> false;
        };
    }

    private void updateClock() {
        long raw = 0;
        if (player != null) {
            raw = player.getCurrentPosition();
            if (raw == C.TIME_UNSET || raw < 0) raw = 0;
        }
        long offset = config == null ? 0 : config.timeOffsetMs;
        clockPositionMs = Math.max(0, raw - offset);
    }

    private void postClockFrame() {
        if (clockPosted) return;
        clockPosted = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void stopClockLoop() {
        clockPosted = false;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
    }

    private void cancelLoad() {
        OkHttp.cancel(OkHttp.player(), loadTag);
        Call call = loadCall;
        loadCall = null;
        if (call != null) call.cancel();
    }

    private String readContent(String address, long durationMs, java.util.function.BooleanSupplier canceled) throws IOException {
        if (address.startsWith("http://") || address.startsWith("https://")) {
            if (DanmakuFetcher.supports(address)) return DanmakuFetcher.fetch(address, durationMs, loadTag, canceled);
            return readRemote(address);
        }
        InputStream input = openLocal(address);
        try (InputStream stream = input) {
            return readStream(stream);
        }
    }

    private String readRemote(String address) throws IOException {
        OkHttpClient client = OkHttp.player();
        Call call = OkHttp.newCall(client, address, loadTag);
        loadCall = call;
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Empty body");
            return readStream(body.byteStream());
        } finally {
            if (loadCall == call) loadCall = null;
        }
    }

    private InputStream openLocal(String address) throws IOException {
        if (address.startsWith("content://")) {
            InputStream stream = App.get().getContentResolver().openInputStream(android.net.Uri.parse(address));
            if (stream == null) throw new IOException("Cannot open " + address);
            return stream;
        }
        if (address.startsWith("file://")) {
            String path = android.net.Uri.parse(address).getPath();
            if (path == null) throw new IOException("Invalid file uri: " + address);
            return new FileInputStream(path);
        }
        if (address.startsWith("/")) return new FileInputStream(address);
        throw new IOException("Unsupported danmaku source: " + address);
    }

    private String readStream(InputStream stream) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = stream.read(buffer)) != -1) {
            total += read;
            if (total > MAX_CONTENT_BYTES) throw new IOException("Danmaku content too large");
            output.write(buffer, 0, read);
        }
        return decodeText(output.toByteArray());
    }

    /** 剔除 UTF-8 BOM；非合法 UTF-8 时回退 GB18030，避免传统中文弹幕文件乱码。 */
    private static String decodeText(byte[] data) {
        int offset = 0;
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) offset = 3;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, offset, data.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(data, offset, data.length - offset, Charset.forName("GB18030"));
        }
    }

    // 全屏弹幕铺满整屏并重算行数
    // agents see: .agents/memories/codes/danmaku-DanmakuPlayer#全屏弹幕铺满整屏
    private void applyVideoBounds() {
        if (!boundsUpdating.compareAndSet(false, true)) return;
        try {
            View parentView = (View) view.getParent();
            if (!(parentView instanceof ViewGroup parent)) return;
            int containerWidth = parent.getWidth();
            int containerHeight = parent.getHeight();
            if (containerWidth <= 0 || containerHeight <= 0) return;
            int left = 0, top = 0, right = 0, bottom = 0;
            // 全屏不按视频比例裁剪弹幕层，让黑边区域也能参与弹幕排布
            if (!fullscreen && videoWidth > 0 && videoHeight > 0) {
                float videoRatio = (float) videoWidth / videoHeight;
                float containerRatio = (float) containerWidth / containerHeight;
                if (containerRatio > videoRatio) {
                    int contentWidth = Math.round(containerHeight * videoRatio);
                    left = right = Math.max(0, (containerWidth - contentWidth) / 2);
                } else if (containerRatio < videoRatio) {
                    int contentHeight = Math.round(containerWidth / videoRatio);
                    top = bottom = Math.max(0, (containerHeight - contentHeight) / 2);
                }
            }
            if (appliedMargins[0] == left && appliedMargins[1] == top && appliedMargins[2] == right && appliedMargins[3] == bottom) return;
            appliedMargins = new int[]{left, top, right, bottom};
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params instanceof FrameLayout.LayoutParams frameParams) {
                frameParams.setMargins(left, top, right, bottom);
                view.setLayoutParams(frameParams);
            } else if (params instanceof ViewGroup.MarginLayoutParams marginParams) {
                marginParams.setMargins(left, top, right, bottom);
                view.setLayoutParams(marginParams);
            }
        } finally {
            boundsUpdating.set(false);
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.clamp(value, min, max);
    }
}
