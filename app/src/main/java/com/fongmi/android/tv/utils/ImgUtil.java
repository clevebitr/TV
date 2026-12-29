package com.fongmi.android.tv.utils;

import static android.widget.ImageView.ScaleType.CENTER_CROP;
import static android.widget.ImageView.ScaleType.FIT_CENTER;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.Base64;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.impl.CustomTarget;
import com.fongmi.android.tv.server.Server;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Json;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.net.HttpHeaders;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import jahirfiquitiva.libs.textdrawable.TextDrawable;

public class ImgUtil {

    private static final int MAX_CACHE_SIZE = 16 * 1024 * 1024;
    private static final int MAX_DATA_URI_LENGTH = 8 * 1024 * 1024;
    private static final Pattern IMAGE_MIME = Pattern.compile("image/[a-z0-9.+-]+");
    /** 记录失败过的 URL 供多候选排序参考；不再因单次失败直接短路已缓存的封面。 */
    private static final Cache<String, Long> FAILED = CacheBuilder.newBuilder().expireAfterWrite(5, TimeUnit.MINUTES).build();
    private static final Cache<String, Image> CACHE = CacheBuilder.newBuilder().maximumWeight(MAX_CACHE_SIZE).weigher((String key, Image value) -> value.data().length).build();

    public static void logo(ImageView view) {
        try {
            Glide.with(view).load(UrlUtil.convert(VodConfig.get().getConfig().getLogo())).circleCrop().override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL).error(R.drawable.ic_logo).into(view);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(String url, CustomTarget<Bitmap> target) {
        try {
            Glide.with(App.get()).asBitmap().load(getUrl(url)).override(ResUtil.dp2px(96), ResUtil.dp2px(96)).error(R.drawable.artwork).into(target);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(Context context, String url, CustomTarget<Drawable> target) {
        try {
            Glide.with(context).load(getUrl(url)).override(ResUtil.getScreenWidth(), ResUtil.getScreenHeight()).error(R.drawable.artwork).into(target);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(String text, String url, ImageView view) {
        load(text, url, view, true);
    }

    public static void load(String text, String url, ImageView view, boolean vod) {
        load(text, url, view, vod, null);
    }

    /** 加载失败或已标记失败时执行 onFallback，供外部做文字按钮等降级展示。 */
    public static void load(String text, String url, ImageView view, boolean vod, @Nullable Runnable onFallback) {
        load(text, url, view, vod, onFallback, null);
    }

    /** onLoaded 在有效图片加载完成时执行，供外部收起加载指示器并触发重新布局。 */
    public static void load(String text, String url, ImageView view, boolean vod, @Nullable Runnable onFallback, @Nullable Runnable onLoaded) {
        List<String> urls = new ArrayList<>(1);
        if (!TextUtils.isEmpty(url)) urls.add(url);
        loadCandidates(text, urls, view, vod, onFallback, onLoaded);
    }

    /** 清空图片与加载标记，避免回收复用的视图残留旧请求状态导致后续同地址被跳过。 */
    public static void clear(ImageView view) {
        view.setTag(R.id.imageLoadTag, null);
        view.setTag(R.id.imageLoadingTag, null);
        view.setTag(R.id.imageResolvedTag, null);
        Glide.with(view).clear(view);
    }

    /** 按优先级依次尝试候选封面，当前候选失败时自动回退，全部失败才显示占位。 */
    public static void loadCandidates(String text, List<String> urls, ImageView view) {
        loadCandidates(text, urls, view, true, null, null);
    }

    public static void loadCandidates(String text, List<String> urls, ImageView view, boolean vod) {
        loadCandidates(text, urls, view, vod, null, null);
    }

    public static void loadCandidates(String text, List<String> urls, ImageView view, boolean vod, @Nullable Runnable onFallback, @Nullable Runnable onLoaded) {
        view.setScaleType(vod ? CENTER_CROP : FIT_CENTER);
        String signature = candidateSignature(urls);
        List<String> candidates = normalizeCandidates(urls);
        if (candidates.isEmpty()) {
            view.setTag(R.id.imageResolvedTag, null);
            view.setTag(R.id.imageLoadingTag, null);
            Glide.with(view).clear(view);
            if (!vod) {
                view.setImageDrawable(null);
                view.setVisibility(View.GONE);
                return;
            }
            view.setImageDrawable(getTextDrawable(text, true));
            if (onFallback != null) onFallback.run();
            return;
        }
        if (!vod) view.setVisibility(View.VISIBLE);
        // 同一组候选已经成功显示时直接复用，避免重绑或布局切换重复请求导致封面回退。
        String resolvedSignature = view.getDrawable() != null ? (String) view.getTag(R.id.imageResolvedTag) : null;
        if (signature.equals(resolvedSignature)) {
            if (onLoaded != null) onLoaded.run();
            return;
        }
        // 新候选只是在已显示候选后追加次级海报时保留当前封面，避免元数据补入时重建同一主图导致闪烁。
        if (resolvedSignature != null && !resolvedSignature.isEmpty() && signature.startsWith(resolvedSignature + "|")) {
            view.setTag(R.id.imageResolvedTag, signature);
            if (onLoaded != null) onLoaded.run();
            return;
        }
        // 同一组候选正在加载时直接复用该次请求，避免多次 render 相互取消。
        if (signature.equals(view.getTag(R.id.imageLoadingTag))) return;
        view.setTag(R.id.imageLoadingTag, signature);
        view.setTag(R.id.imageResolvedTag, null);
        loadCandidate(text, candidates, signature, 0, 0, view, vod, onFallback, onLoaded);
    }

    private static String candidateSignature(@Nullable List<String> urls) {
        StringBuilder builder = new StringBuilder();
        if (urls != null) {
            for (String url : urls) {
                if (url == null || url.trim().isEmpty()) continue;
                if (builder.length() > 0) builder.append('|');
                builder.append(url.trim());
            }
        }
        return builder.toString();
    }

    private static List<String> normalizeCandidates(@Nullable List<String> urls) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        if (urls != null) for (String url : urls) if (url != null && !url.trim().isEmpty()) unique.add(url.trim());
        List<String> result = new ArrayList<>(unique.size());
        if (unique.size() <= 1) {
            result.addAll(unique);
            return result;
        }
        for (String url : unique) if (FAILED.getIfPresent(url) == null) result.add(url);
        for (String url : unique) if (FAILED.getIfPresent(url) != null) result.add(url);
        return result;
    }

    private static void loadCandidate(String text, List<String> urls, String signature, int index, int attempt, ImageView view, boolean vod, @Nullable Runnable onFallback, @Nullable Runnable onLoaded) {
        if (index >= urls.size()) {
            Object failedToken = view.getTag(R.id.imageLoadTag);
            if (attempt < 1 && view.isAttachedToWindow()) {
                view.postDelayed(() -> {
                    if (view.getTag(R.id.imageLoadTag) == failedToken) loadCandidate(text, urls, signature, 0, attempt + 1, view, vod, onFallback, onLoaded);
                }, 320L);
                return;
            }
            view.setTag(R.id.imageLoadingTag, null);
            Object resolved = view.getTag(R.id.imageResolvedTag);
            if (!signature.equals(resolved) || view.getDrawable() == null) {
                view.setTag(R.id.imageResolvedTag, null);
                view.setImageDrawable(getTextDrawable(text, vod));
            }
            if (onFallback != null) onFallback.run();
            return;
        }
        String url = urls.get(index);
        Object token = new Object();
        view.setTag(R.id.imageLoadTag, token);
        try {
            Object model = getUrl(url);
            if (model == null) {
                loadCandidate(text, urls, signature, index + 1, attempt, view, vod, onFallback, onLoaded);
                return;
            }
            RequestListener<Drawable> listener = getListener(text, urls, signature, index, attempt, view, vod, token, onFallback, onLoaded);
            RequestBuilder<Drawable> builder = Glide.with(view).load(model).listener(listener);
            if (vod) builder.centerCrop().into(view);
            else builder.fitCenter().into(view);
        } catch (Throwable e) {
            e.printStackTrace();
            view.post(() -> {
                if (isCurrent(view, token)) loadCandidate(text, urls, signature, index + 1, attempt, view, vod, onFallback, onLoaded);
            });
        }
    }

    private static boolean isCurrent(ImageView view, Object token) {
        return view.getTag(R.id.imageLoadTag) == token;
    }

    /** 预取到 Glide 磁盘缓存，供选集卡片滚动或打开选集弹窗时直接命中。 */
    public static void prefetch(String url) {
        prefetch(url, null);
    }

    /** 预取并回调完成状态；回调在主线程执行一次，用于驱动加载提示。 */
    public static void prefetch(String url, @Nullable Runnable onComplete) {
        if (TextUtils.isEmpty(url) || FAILED.getIfPresent(url) != null) {
            if (onComplete != null) App.post(onComplete);
            return;
        }
        try {
            Object model = getUrl(url);
            if (model == null) {
                if (onComplete != null) App.post(onComplete);
                return;
            }
            RequestBuilder<File> builder = Glide.with(App.get()).downloadOnly().load(model);
            if (onComplete == null) {
                builder.preload();
                return;
            }
            java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean(false);
            Runnable finish = () -> {
                if (done.compareAndSet(false, true)) App.post(onComplete);
            };
            builder.listener(new RequestListener<>() {
                @Override
                public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<File> target, boolean isFirstResource) {
                    finish.run();
                    return false;
                }

                @Override
                public boolean onResourceReady(@NonNull File resource, Object model, Target<File> target, @NonNull DataSource dataSource, boolean isFirstResource) {
                    finish.run();
                    return false;
                }
            }).preload();
        } catch (Throwable ignored) {
            if (onComplete != null) App.post(onComplete);
        }
    }

    public static Object getUrl(String url) {
        String param = null;
        url = UrlUtil.convert(url);
        if (url.startsWith("data:")) return url;
        LazyHeaders.Builder builder = new LazyHeaders.Builder();
        if (url.contains("@Headers=")) addHeader(builder, param = url.split("@Headers=")[1].split("@")[0]);
        if (url.contains("@Cookie=")) builder.addHeader(HttpHeaders.COOKIE, param = url.split("@Cookie=")[1].split("@")[0]);
        if (url.contains("@Referer=")) builder.addHeader(HttpHeaders.REFERER, param = url.split("@Referer=")[1].split("@")[0]);
        if (url.contains("@User-Agent=")) builder.addHeader(HttpHeaders.USER_AGENT, param = url.split("@User-Agent=")[1].split("@")[0]);
        url = param == null ? url : url.split("@")[0];
        return TextUtils.isEmpty(url) ? null : new GlideUrl(url, builder.build());
    }

    public static String cache(String url) {
        if (!isData(url)) return url;
        if (url.length() > MAX_DATA_URI_LENGTH) return "";
        String key = Crypto.md5(url);
        if (TextUtils.isEmpty(key)) return "";
        if (CACHE.asMap().computeIfAbsent(key, ignored -> decode(url)) == null) return "";
        String address = Server.get().getAddress("/image/" + key);
        FAILED.invalidate(address);
        return address;
    }

    private static boolean isData(String url) {
        return !TextUtils.isEmpty(url) && url.regionMatches(true, 0, "data:", 0, 5);
    }

    private static Image decode(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma == -1) return null;
            String metadata = url.substring(5, comma).toLowerCase(Locale.ROOT);
            String mime = metadata.split(";", 2)[0];
            if (!IMAGE_MIME.matcher(mime).matches() || !metadata.endsWith(";base64")) return null;
            byte[] data = Base64.decode(url.substring(comma + 1), Base64.DEFAULT);
            return data.length == 0 ? null : new Image(mime, data);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static Image getImage(String key) {
        return CACHE.getIfPresent(key);
    }

    public record Image(String mime, byte[] data) {
    }

    private static void addHeader(LazyHeaders.Builder builder, String header) {
        Map<String, String> map = Json.toMap(Json.parse(header));
        for (Map.Entry<String, String> entry : map.entrySet()) builder.addHeader(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
    }

    private static Drawable getTextDrawable(String text, boolean vod) {
        TextDrawable.Builder builder = new TextDrawable.Builder();
        text = TextUtils.isEmpty(text) ? "！" : text.substring(0, 1);
        if (vod) builder.buildRect(text, ColorGenerator.get400(text));
        return builder.buildRoundRect(text, ColorGenerator.get400(text), ResUtil.dp2px(4));
    }

    private static RequestListener<Drawable> getListener(String text, List<String> urls, String signature, int index, int attempt, ImageView view, boolean vod, Object token, @Nullable Runnable onFallback, @Nullable Runnable onLoaded) {
        String url = urls.get(index);
        return new RequestListener<>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<Drawable> target, boolean isFirstResource) {
                if (!isCurrent(view, token)) return true;
                FAILED.put(url, System.currentTimeMillis());
                view.post(() -> {
                    if (isCurrent(view, token)) loadCandidate(text, urls, signature, index + 1, attempt, view, vod, onFallback, onLoaded);
                });
                return true;
            }

            @Override
            public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean isFirstResource) {
                if (!isCurrent(view, token)) return true;
                // wsrv 等代理在上游失败时可能返回 200 的极小占位图，尝试下一个候选而不是直接覆盖封面
                if (resource != null && (resource.getIntrinsicWidth() < 32 || resource.getIntrinsicHeight() < 32)) {
                    FAILED.put(url, System.currentTimeMillis());
                    view.post(() -> {
                        if (isCurrent(view, token)) loadCandidate(text, urls, signature, index + 1, attempt, view, vod, onFallback, onLoaded);
                    });
                    return true;
                }
                view.setTag(R.id.imageResolvedTag, signature);
                view.setTag(R.id.imageLoadingTag, null);
                if (onLoaded != null) onLoaded.run();
                return false;
            }
        };
    }
}
