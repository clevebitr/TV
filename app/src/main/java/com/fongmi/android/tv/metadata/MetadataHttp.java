package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.BuildConfig;

/** 影视资料网络请求共享常量：版本号统一取 BuildConfig，避免各来源重复定义 User-Agent。 */
final class MetadataHttp {

    static final String USER_AGENT = "clevebitr/TV/" + BuildConfig.VERSION_NAME + " (Android) (https://github.com/clevebitr/TV)";
    static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";

    private MetadataHttp() {
    }
}
