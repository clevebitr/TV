package com.fongmi.android.tv.ui.holder;

import android.text.TextUtils;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.databinding.AdapterEpisodeHoriBinding;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.base.BaseEpisodeHolder;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;

public class EpisodeHoriHolder extends BaseEpisodeHolder {

    private static final long FALLBACK_TIMEOUT_MS = 15_000L;

    private final EpisodeAdapter.OnClickListener listener;
    private final AdapterEpisodeHoriBinding binding;
    private Runnable pendingFallback;

    public EpisodeHoriHolder(@NonNull AdapterEpisodeHoriBinding binding, EpisodeAdapter.OnClickListener listener) {
        super(binding.getRoot());
        this.binding = binding;
        this.listener = listener;
    }

    @Override
    public void initView(Episode item) {
        binding.getRoot().setSelected(item.isSelected());
        binding.title.setSelected(item.isSelected());
        binding.title.setText(item.getName());
        String subtitle = item.getTitle();
        boolean showSubtitle = !TextUtils.isEmpty(subtitle) && !subtitle.equalsIgnoreCase(item.getName());
        binding.subtitle.setVisibility(showSubtitle ? View.VISIBLE : View.GONE);
        if (showSubtitle) binding.subtitle.setText(subtitle);
        String still = item.getStill();
        boolean showImage = !TextUtils.isEmpty(still);
        cancelWatchdog();
        applyLayout(showImage, showSubtitle);
        String previous = binding.image.getTag() instanceof String value ? value : "";
        binding.image.setTag(still);
        if (showImage) {
            // 同一剧照重新绑定时保留已显示的图片，避免元数据回调刷新造成反复清图与重复排队。
            boolean same = still.equals(previous);
            if (!same || binding.image.getDrawable() == null) binding.image.setImageDrawable(null);
            binding.image.setVisibility(View.VISIBLE);
            binding.imageLoading.setVisibility(binding.image.getDrawable() == null ? View.VISIBLE : View.GONE);
            ImgUtil.load(item.getName(), still, binding.image, true, () -> onImageFallback(still), () -> onImageLoaded(still));
            // 命中失败缓存的地址会同步回退，此时不再重复挂看门狗
            if (binding.image.getVisibility() == View.VISIBLE) {
                // 请求排队、被取消或代理返回空图时 onLoadFailed 不会回调，看门狗到点后兜底隐藏剧照
                pendingFallback = () -> {
                    if (!still.equals(binding.image.getTag())) return;
                    if (binding.image.getDrawable() == null) onImageFallback(still);
                };
                binding.image.postDelayed(pendingFallback, FALLBACK_TIMEOUT_MS);
            }
        } else {
            ImgUtil.clear(binding.image);
            binding.image.setVisibility(View.GONE);
            binding.imageLoading.setVisibility(View.GONE);
        }
        binding.getRoot().setOnClickListener(v -> listener.onItemClick(item));
    }

    @Override
    public void recycle() {
        cancelWatchdog();
    }

    private void cancelWatchdog() {
        if (pendingFallback == null) return;
        binding.image.removeCallbacks(pendingFallback);
        pendingFallback = null;
    }

    /** 剧照隐藏后收起上方占位，把标题区变成垂直居中的紧凑文字按钮。 */
    private void applyLayout(boolean showImage, boolean showSubtitle) {
        ConstraintLayout.LayoutParams params = (ConstraintLayout.LayoutParams) binding.title.getLayoutParams();
        if (showImage) {
            params.topToTop = ConstraintLayout.LayoutParams.UNSET;
            params.topToBottom = binding.image.getId();
            params.bottomToBottom = ConstraintLayout.LayoutParams.UNSET;
            params.topMargin = ResUtil.dp2px(6);
        } else {
            params.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
            params.topToBottom = ConstraintLayout.LayoutParams.UNSET;
            params.bottomToBottom = showSubtitle ? ConstraintLayout.LayoutParams.UNSET : ConstraintLayout.LayoutParams.PARENT_ID;
            params.topMargin = 0;
        }
        binding.title.setLayoutParams(params);
        binding.title.setMinHeight(!showImage && !showSubtitle ? ResUtil.dp2px(28) : 0);
        binding.getRoot().requestLayout();
    }

    private void onImageLoaded(String still) {
        if (!still.equals(binding.image.getTag())) return;
        cancelWatchdog();
        boolean hidden = binding.image.getVisibility() != View.VISIBLE;
        binding.image.setVisibility(View.VISIBLE);
        binding.imageLoading.setVisibility(View.GONE);
        if (hidden) applyLayout(true, binding.subtitle.getVisibility() == View.VISIBLE);
        binding.getRoot().requestLayout();
        binding.image.requestLayout();
    }

    private void onImageFallback(String still) {
        if (!still.equals(binding.image.getTag())) return;
        cancelWatchdog();
        binding.image.setImageDrawable(null);
        binding.image.setVisibility(View.GONE);
        binding.imageLoading.setVisibility(View.GONE);
        applyLayout(false, binding.subtitle.getVisibility() == View.VISIBLE);
    }
}
