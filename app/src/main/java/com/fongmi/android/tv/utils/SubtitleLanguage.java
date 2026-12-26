package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 字幕语言代码转可读标签，支持多语言组合与未知语言兜底。 */
public final class SubtitleLanguage {

    private SubtitleLanguage() {
    }

    public static String label(String lang) {
        if (lang == null) return ResUtil.getString(R.string.subtitle_lang_unknown);
        String text = lang.trim();
        if (text.isEmpty()) return ResUtil.getString(R.string.subtitle_lang_unknown);
        List<String> labels = new ArrayList<>();
        for (String part : text.split("[/,;|]+")) {
            String label = single(part.trim());
            if (label.isEmpty() || labels.contains(label)) continue;
            labels.add(label);
        }
        if (labels.isEmpty()) return ResUtil.getString(R.string.subtitle_lang_unknown);
        return String.join(" / ", labels);
    }

    private static String single(String value) {
        if (value.isEmpty()) return "";
        String key = value.toLowerCase(Locale.ROOT).replace('_', '-');
        if (key.equals("zh") || key.equals("chi") || key.equals("zho") || key.equals("zh-cn") || key.equals("zh-hans") || key.equals("chs") || key.equals("zc") || key.equals("sc") || key.equals("chinese") || key.equals("中文") || key.equals("简体") || key.equals("简体中文")) return ResUtil.getString(R.string.subtitle_lang_chinese);
        if (key.equals("zh-tw") || key.equals("zh-hk") || key.equals("zh-hant") || key.equals("cht") || key.equals("tc") || key.equals("zt") || key.equals("big5") || key.equals("繁体") || key.equals("繁體") || key.equals("繁体中文") || key.equals("traditional chinese")) return ResUtil.getString(R.string.subtitle_lang_traditional);
        if (key.equals("en") || key.equals("eng") || key.equals("english") || key.equals("英文") || key.equals("英语") || key.equals("英語")) return ResUtil.getString(R.string.subtitle_lang_english);
        if (key.equals("ja") || key.equals("jpn") || key.equals("japanese") || key.equals("日文") || key.equals("日语") || key.equals("日語")) return ResUtil.getString(R.string.subtitle_lang_japanese);
        if (key.equals("ko") || key.equals("kor") || key.equals("korean") || key.equals("韩文") || key.equals("韩语") || key.equals("韓文")) return ResUtil.getString(R.string.subtitle_lang_korean);
        if (key.equals("za")) return ResUtil.getString(R.string.subtitle_lang_bilingual);
        if (key.equals("multi") || key.equals("multilingual") || key.equals("多语言") || key.equals("多語言")) return ResUtil.getString(R.string.subtitle_lang_multi);
        return value;
    }
}
