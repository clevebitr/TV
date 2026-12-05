package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.databinding.ActivitySearchBinding;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.fragment.SearchFragment;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.navigation.NavigationBarView;

public class SearchActivity extends BaseActivity implements NavigationBarView.OnItemSelectedListener {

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
        initRail();
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction().replace(R.id.container, SearchFragment.newInstance(getKeyword()), SearchFragment.class.getSimpleName()).commit();
        }
    }

    private void initRail() {
        NavigationBarView rail = findViewById(R.id.rail);
        if (rail == null) return;
        if (!ResUtil.isPad(this) || !ResUtil.isLand(this)) {
            rail.setVisibility(View.GONE);
            return;
        }
        rail.setVisibility(View.VISIBLE);
        rail.getMenu().findItem(R.id.vod).setVisible(true);
        rail.getMenu().findItem(R.id.setting).setVisible(true);
        rail.getMenu().findItem(R.id.live).setVisible(LiveConfig.hasUrl());
        // 搜索页不是导航目的地，高亮沿用来源大区（默认影视），避免侧边栏一项都不选中。
        rail.setSelectedItemId(getIntent().getIntExtra("position", 0) == 1 ? R.id.setting : R.id.vod);
        rail.setOnItemSelectedListener(this);
        rail.setOnItemReselectedListener(this::onNavigation);
    }

    @Override
    public boolean onNavigationItemSelected(@NonNull MenuItem item) {
        onNavigation(item);
        return true;
    }

    private void onNavigation(MenuItem item) {
        if (item.getItemId() == R.id.vod) {
            HomeActivity.showTab(this, 0);
            finish();
        } else if (item.getItemId() == R.id.setting) {
            HomeActivity.showTab(this, 1);
            finish();
        } else if (item.getItemId() == R.id.live) {
            LiveActivity.start(this);
        }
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
