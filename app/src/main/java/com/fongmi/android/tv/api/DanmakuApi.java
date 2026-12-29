package com.fongmi.android.tv.api;

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Trans;

import java.io.IOException;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 兼容旧版自定义弹幕搜索接口的请求入口。
 *
 * <p>不内置任何站点抓取逻辑；接口地址来自用户偏好或配置下发的 danmaku 字段，
 * 含 {name}/{episode} 占位符时走 GET 模板，否则以表单参数 POST。
 */
public class DanmakuApi {

    private static final String TAG = DanmakuApi.class.getSimpleName();

    public static boolean canSearch() {
        return DanmakuSetting.isLoad() && DanmakuSetting.isAuto() && !TextUtils.isEmpty(DanmakuSetting.getEffectiveApiUrl());
    }

    public static Call newCall(String name, String episode) {
        return newCall(name, episode, TAG);
    }

    /** 校验配置的搜索接口是否为可解析的 URL；占位符按示例值替换后再校验。 */
    public static boolean isValidApiUrl() {
        String url = DanmakuSetting.getEffectiveApiUrl();
        if (TextUtils.isEmpty(url)) return false;
        String probe = url.replace("{name}", "x").replace("{episode}", "1");
        return HttpUrl.parse(probe) != null;
    }

    /** @return null 表示接口地址无效，调用方需提示用户而不是直接请求。 */
    @Nullable
    public static Call newCall(String name, String episode, String tag) {
        String url = DanmakuSetting.getEffectiveApiUrl();
        if (TextUtils.isEmpty(url)) return null;
        OkHttp.cancel(tag);
        name = Trans.t2s(name == null ? "" : name);
        episode = Trans.t2s(episode == null ? "" : episode);
        if (url.contains("{name}") || url.contains("{episode}")) {
            String resolved = templateUrl(url, name, episode);
            if (HttpUrl.parse(resolved) == null) {
                AppLog.w(TAG, "invalid danmaku api url");
                return null;
            }
            return OkHttp.newCall(resolved, tag);
        } else {
            if (HttpUrl.parse(url) == null) {
                AppLog.w(TAG, "invalid danmaku api url");
                return null;
            }
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("name", name);
            params.put("episode", episode);
            return OkHttp.newCall(url, OkHttp.toBody(params), tag);
        }
    }

    /** GET 模板中的名称与集数按组件编码后再交给 HttpUrl 解析，避免未编码字符破坏请求地址。 */
    private static String templateUrl(String template, String name, String episode) {
        String url = template.replace("{name}", Uri.encode(name, "")).replace("{episode}", Uri.encode(episode, ""));
        HttpUrl parsed = HttpUrl.parse(url);
        return parsed == null ? url : parsed.toString();
    }

    public static void search(String name, String episode, Consumer<Danmaku> found) {
        Call call = newCall(name, episode);
        if (call == null) return;
        call.enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try (ResponseBody body = response.body()) {
                    if (!response.isSuccessful()) {
                        AppLog.w(TAG, "danmaku search HTTP " + response.code());
                        return;
                    }
                    if (body == null) return;
                    Danmaku.arrayFrom(body.string()).stream().findFirst().ifPresent(item -> App.post(() -> found.accept(item)));
                } catch (IOException e) {
                    AppLog.w(TAG, "danmaku search response read failed", e);
                } catch (Exception e) {
                    AppLog.w(TAG, "danmaku search parse failed", e);
                }
            }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                if (!call.isCanceled()) AppLog.w(TAG, "danmaku search failed", e);
            }
        });
    }

    public static void cancel() {
        cancel(TAG);
    }

    public static void cancel(String tag) {
        OkHttp.cancel(tag);
    }
}
