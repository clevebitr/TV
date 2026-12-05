package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivitySearchBinding;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.fragment.SearchFragment;
import com.fongmi.android.tv.utils.ResUtil;

public class SearchActivity extends BaseActivity {

    /** Material caps expanded-window content at 840dp; the search column follows the same rule. */
    private static final int MAX_CONTENT_WIDTH = 840;

    public static void start(Activity activity) {
        start(activity, "");
    }

    public static void start(Activity activity, String keyword) {
        Intent intent = new Intent(activity, SearchActivity.class);
        intent.putExtra("keyword", keyword);
        activity.startActivity(intent);
    }

    private String getKeyword() {
        return getIntent().getStringExtra("keyword");
    }

    @Override
    protected ViewBinding getBinding() {
        return ActivitySearchBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setContentWidth();
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction().replace(R.id.container, SearchFragment.newInstance(getKeyword()), SearchFragment.class.getSimpleName()).commit();
        }
    }

    /**
     * A tablet window is far wider than a search column should be, so the content is capped and
     * centred instead of stretching the field and the results across the whole screen.
     */
    private void setContentWidth() {
        if (!ResUtil.isPad(this) || !ResUtil.isLand(this)) return;
        View container = findViewById(R.id.container);
        int max = ResUtil.dp2px(MAX_CONTENT_WIDTH);
        if (container == null || getResources().getDisplayMetrics().widthPixels <= max) return;
        ViewGroup.LayoutParams params = container.getLayoutParams();
        params.width = max;
        if (params instanceof FrameLayout.LayoutParams layout) layout.gravity = Gravity.CENTER_HORIZONTAL;
        container.setLayoutParams(params);
    }

    @Override
    protected void onBackInvoked() {
        if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
            getSupportFragmentManager().popBackStack();
        } else {
            super.onBackInvoked();
        }
    }
}
