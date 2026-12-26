package com.fongmi.android.tv.player;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.Consumer;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.subtitle.StyledSubtitleView;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.SubtitleFile;
import com.github.catvod.utils.Task;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 外挂字幕叠加渲染：选择字幕后直接解析并按播放进度写入 SubtitleView，避免重载媒体源。
 * 解析失败的格式交由宿主回退到重建媒体项的方式。
 */
final class ExternalSubtitleOverlay {

    interface Host {
        @Nullable
        Player getPlayer();

        @Nullable
        StyledSubtitleView getSubtitleView();

        void setEmbeddedTextDisabled(boolean disabled);

        void onUnsupported(Sub sub);
    }

    private static final long PLAYING_TICK_MS = 80L;
    private static final long IDLE_TICK_MS = 500L;

    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Window> windows = new ArrayList<>();
    private final Player.Listener playbackListener = new Player.Listener() {
        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            if (active) scheduleTick();
        }
    };
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            scheduleTick();
        }
    };

    private Sub subtitle;
    private Player listenedPlayer;
    private boolean active;
    private int token;
    private List<Window> lastWindows = List.of();

    ExternalSubtitleOverlay(Host host) {
        this.host = host;
    }

    void show(Sub sub) {
        if (sub == null || sub.isEmpty()) return;
        int current = ++token;
        Task.execute(() -> {
            List<Window> parsed = parse(sub);
            App.post(() -> onParsed(current, sub, parsed));
        });
    }

    @Nullable
    Sub getSubtitle() {
        return subtitle;
    }

    boolean isActive() {
        return active;
    }

    void activate() {
        if (subtitle == null || windows.isEmpty()) return;
        active = true;
        attachPlayer();
        host.setEmbeddedTextDisabled(true);
        lastWindows = List.of();
        scheduleTick();
    }

    void deactivate() {
        stopRendering();
        host.setEmbeddedTextDisabled(false);
    }

    /** 关闭外挂字幕但保持内嵌文本轨道禁用，避免自动选中内嵌字幕。 */
    void deactivateOnly() {
        stopRendering();
    }

    private void stopRendering() {
        active = false;
        handler.removeCallbacks(ticker);
        detachPlayer();
        lastWindows = List.of();
        clearCues();
    }

    /** 字幕偏移等显示参数变化时立即重绘。 */
    void refresh() {
        if (!active) return;
        lastWindows = List.of();
        clearCues();
        scheduleTick();
    }

    /** 媒体重新加载或释放时清空，新 MediaItem 已包含 spec 中的外挂字幕。 */
    void reset() {
        token++;
        subtitle = null;
        windows.clear();
        lastWindows = List.of();
        active = false;
        handler.removeCallbacks(ticker);
        detachPlayer();
        host.setEmbeddedTextDisabled(false);
        clearCues();
    }

    private void onParsed(int current, Sub sub, List<Window> parsed) {
        if (current != token) return;
        if (parsed.isEmpty()) {
            reset();
            host.onUnsupported(sub);
            return;
        }
        subtitle = sub;
        windows.clear();
        windows.addAll(parsed);
        active = true;
        attachPlayer();
        host.setEmbeddedTextDisabled(true);
        lastWindows = List.of();
        clearCues();
        scheduleTick();
    }

    /** 渲染当前字幕并安排下一次轮询：播放中保持高频，暂停或视图不可用时降频。 */
    private void scheduleTick() {
        handler.removeCallbacks(ticker);
        if (!active) return;
        attachPlayer();
        boolean playing = render();
        handler.postDelayed(ticker, playing ? PLAYING_TICK_MS : IDLE_TICK_MS);
    }

    private boolean render() {
        if (!active) return false;
        Player player = host.getPlayer();
        StyledSubtitleView view = subtitleView();
        if (player == null || view == null) return false;
        long position = player.getCurrentPosition() - SubtitleSetting.getOffsetMs();
        List<Window> current = windowsAt(position);
        if (current.equals(lastWindows)) return player.isPlaying();
        lastWindows = current;
        List<Cue> cues = new ArrayList<>();
        for (Window window : current) cues.addAll(window.cues);
        view.setCues(cues);
        return player.isPlaying();
    }

    private void attachPlayer() {
        Player player = host.getPlayer();
        if (player == listenedPlayer) return;
        detachPlayer();
        listenedPlayer = player;
        if (player != null) player.addListener(playbackListener);
    }

    private void detachPlayer() {
        Player player = listenedPlayer;
        listenedPlayer = null;
        if (player == null) return;
        try {
            player.removeListener(playbackListener);
        } catch (Throwable ignored) {
        }
    }

    private List<Window> windowsAt(long positionMs) {
        List<Window> result = null;
        for (Window window : windows) {
            if (window.startMs > positionMs) break;
            if (window.endMs <= positionMs) continue;
            if (result == null) result = new ArrayList<>();
            result.add(window);
        }
        return result == null ? List.of() : result;
    }

    private void clearCues() {
        StyledSubtitleView view = subtitleView();
        if (view != null) view.setCues(Collections.emptyList());
    }

    @Nullable
    private StyledSubtitleView subtitleView() {
        try {
            return host.getSubtitleView();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<Window> parse(Sub sub) {
        try {
            byte[] data = readBytes(sub.getUri());
            if (data == null || data.length == 0) return List.of();
            Format format = buildFormat(sub);
            if (format == null) return List.of();
            DefaultSubtitleParserFactory factory = new DefaultSubtitleParserFactory();
            if (!factory.supportsFormat(format)) return List.of();
            SubtitleParser parser = factory.create(format);
            List<Window> result = new ArrayList<>();
            Consumer<CuesWithTiming> consumer = timing -> {
                if (timing == null || timing.cues == null || timing.cues.isEmpty()) return;
                long startUs = timing.startTimeUs;
                long endUs = timing.endTimeUs;
                if (startUs == C.TIME_UNSET || endUs <= startUs) return;
                result.add(new Window(startUs / 1000L, endUs / 1000L, new ArrayList<>(timing.cues)));
            };
            parser.parse(data, 0, data.length, SubtitleParser.OutputOptions.allCues(), consumer);
            result.sort(Comparator.comparingLong(window -> window.startMs));
            return result;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    @Nullable
    private static Format buildFormat(Sub sub) {
        String mimeType = sub.getFormat();
        Uri uri = sub.getUri();
        if (TextUtils.isEmpty(mimeType) && uri != null) mimeType = SubtitleFile.getMimeType(uri.toString());
        if (TextUtils.isEmpty(mimeType)) return null;
        return new Format.Builder().setSampleMimeType(mimeType).build();
    }

    @Nullable
    private static byte[] readBytes(@Nullable Uri uri) {
        if (uri == null) return null;
        try {
            String scheme = uri.getScheme();
            if ("http".equals(scheme) || "https".equals(scheme)) return readRemote(uri.toString());
            if ("content".equals(scheme) || "android.resource".equals(scheme)) {
                try (InputStream input = App.get().getContentResolver().openInputStream(uri)) {
                    return input == null ? null : readLimited(input);
                }
            }
            File file = new File(scheme == null ? uri.toString() : uri.getPath());
            return Files.readAllBytes(file.toPath());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 远程字幕直接下载解析，供投屏下发或历史记忆的 URL 字幕使用。 */
    @Nullable
    private static byte[] readRemote(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(true);
            if (connection.getResponseCode() / 100 != 2) return null;
            try (InputStream input = connection.getInputStream()) {
                return readLimited(input);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    @Nullable
    private static byte[] readLimited(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
            if (output.size() > 8 * 1024 * 1024) return null;
        }
        return output.toByteArray();
    }

    private static final class Window {

        final long startMs;
        final long endMs;
        final List<Cue> cues;

        Window(long startMs, long endMs, List<Cue> cues) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.cues = cues;
        }
    }
}
