package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.fragment.app.Fragment;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Updater;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.databinding.ActivityHomeBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.event.StateEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.receiver.ShortcutReceiver;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.FragmentStateManager;
import com.fongmi.android.tv.ui.fragment.SettingDanmakuFragment;
import com.fongmi.android.tv.ui.fragment.SettingDecodeFragment;
import com.fongmi.android.tv.ui.fragment.SettingFragment;
import com.fongmi.android.tv.ui.fragment.SettingPlayerFragment;
import com.fongmi.android.tv.ui.fragment.SettingPreloadFragment;
import com.fongmi.android.tv.ui.fragment.VodFragment;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.google.android.material.navigation.NavigationBarView;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

public class HomeActivity extends BaseActivity implements NavigationBarView.OnItemSelectedListener {

    private FragmentStateManager mManager;
    private ActivityHomeBinding mBinding;
    private int orientation;

    private static final int TAB_VOD = 0;
    private static final int TAB_SETTING = 1;
    /** Menu entry of each destination; a settings sub page highlights its tab. */
    private static final int[] MENU_IDS = {R.id.vod, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.setting};
    /** Destination the back key returns to; -1 marks a tab root. */
    private static final int[] PARENTS = {-1, -1, TAB_SETTING, TAB_SETTING, 2, 2};

    private int current = TAB_VOD;
    private boolean applying;

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityHomeBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int position = intent.getIntExtra("position", -1);
        if (position >= 0) {
            intent.removeExtra("position");
            change(position);
        }
        checkAction(intent);
    }

    public static void showTab(Activity activity, int position) {
        Intent intent = new Intent(activity, HomeActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("position", position);
        activity.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        orientation = getResources().getConfiguration().orientation;
        for (NavigationBarView nav : navViews()) nav.setOnItemSelectedListener(this);
        PermissionUtil.requestNotify(this);
        initFragment(savedInstanceState);
        // A restored session shows whatever fragment came back; the bars may hold stale ids.
        if (savedInstanceState != null) current = restoreCurrent();
        int position = getIntent().getIntExtra("position", -1);
        if (position >= 0) {
            getIntent().removeExtra("position");
            change(position);
        }
        setPadNavigation();
        renderNav();
        Updater.create().start(this);
        initConfig();
    }

    @Override
    protected void initEvent() {
        for (NavigationBarView nav : navViews()) {
            View live = nav.findViewById(R.id.live);
            if (live != null) live.setOnLongClickListener(this::addShortcut);
        }
    }

    private NavigationBarView[] navViews() {
        return new NavigationBarView[]{mBinding.navigation, mBinding.rail};
    }

    /** The bar that is actually on screen, not the one the current configuration suggests. */
    private NavigationBarView nav() {
        return mBinding.rail.getVisibility() == View.VISIBLE ? mBinding.rail : mBinding.navigation;
    }

    private boolean isPadLand() {
        return ResUtil.isPad(this) && ResUtil.isLand(this);
    }

    private void setPadNavigation() {
        boolean pad = isPadLand();
        mBinding.rail.setVisibility(pad ? View.VISIBLE : View.GONE);
        mBinding.navigation.setVisibility(pad ? View.GONE : View.VISIBLE);
    }

    /**
     * The destination is the only state: both bars are renderers of it, so a restored or rebuilt
     * session cannot end up with a highlight that disagrees with the visible page.
     */
    private void renderNav() {
        int id = MENU_IDS[Math.min(Math.max(current, 0), MENU_IDS.length - 1)];
        applying = true;
        for (NavigationBarView bar : navViews()) {
            bar.getMenu().findItem(R.id.vod).setVisible(true);
            bar.getMenu().findItem(R.id.setting).setVisible(true);
            bar.getMenu().findItem(R.id.live).setVisible(LiveConfig.hasUrl());
            bar.setSelectedItemId(id);
        }
        applying = false;
    }

    /** Index of the destination that the restored fragment manager is actually showing. */
    private int restoreCurrent() {
        Fragment primary = getSupportFragmentManager().getPrimaryNavigationFragment();
        if (primary == null) return TAB_VOD;
        for (int position = PARENTS.length - 1; position >= 0; position--) {
            if (primary == mManager.getFragment(position)) return position;
        }
        return TAB_VOD;
    }

    private void checkAction(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            VideoActivity.push(this, intent.getStringExtra(Intent.EXTRA_TEXT));
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            PermissionUtil.requestFile(this, allGranted -> checkType(intent));
        } else if (Intent.ACTION_SEARCH.equals(intent.getAction())) {
            String keyword = intent.getStringExtra(SearchManager.QUERY);
            if (!TextUtils.isEmpty(keyword)) SearchActivity.start(this, keyword);
        }
    }

    private void checkType(Intent intent) {
        if ("text/plain".equals(intent.getType()) || UrlUtil.path(intent.getData()).endsWith(".m3u")) {
            loadLive("file:/" + FileChooser.getPathFromUri(intent.getData()));
        } else {
            VideoActivity.push(this, intent.getData().toString());
        }
    }

    private void initFragment(Bundle savedInstanceState) {
        mManager = new FragmentStateManager(mBinding.container, getSupportFragmentManager(), position -> switch (position) {
            case 0 -> VodFragment.newInstance();
            case 1 -> SettingFragment.newInstance();
            case 2 -> SettingPlayerFragment.newInstance();
            case 3 -> SettingDanmakuFragment.newInstance();
            case 4 -> SettingPreloadFragment.newInstance();
            case 5 -> SettingDecodeFragment.newInstance();
            default -> null;
        });
        if (savedInstanceState == null) change(0);
    }

    private void initConfig() {
        VodConfig.get().init().load(getCallback());
        LiveConfig.get().init().load();
        WallConfig.get().init();
    }

    private Callback getCallback() {
        return new Callback() {
            @Override
            public void success() {
                checkAction(getIntent());
            }

            @Override
            public void error(String msg) {
                checkAction(getIntent());
                StateEvent.empty();
                Notify.show(msg);
            }
        };
    }

    private void loadLive(String url) {
        LiveConfig.load(Config.find(url, 1), new Callback() {
            @Override
            public void success() {
                openLive();
            }
        });
    }

    private void setNavigation() {
        setPadNavigation();
        renderNav();
    }

    private boolean openLive() {
        LiveActivity.start(this);
        return false;
    }

    private boolean addShortcut(View view) {
        ShortcutInfoCompat info = new ShortcutInfoCompat.Builder(this, getString(R.string.nav_live)).setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher)).setIntent(new Intent(Intent.ACTION_VIEW, null, this, LiveActivity.class)).setShortLabel(getString(R.string.nav_live)).build();
        PendingIntent pendingIntent = PendingIntent.getBroadcast(this, 0, new Intent(this, ShortcutReceiver.class).setAction(ShortcutReceiver.ACTION), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        ShortcutManagerCompat.requestPinShortcut(this, info, pendingIntent.getIntentSender());
        return true;
    }

    public boolean change(int position) {
        current = position;
        mManager.change(position);
        renderNav();
        return true;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onConfigEvent(ConfigEvent event) {
        switch (event.type()) {
            case VOD:
                RefreshEvent.home();
                break;
            case COMMON:
                setNavigation();
                break;
            case BOOT:
                LiveActivity.start(this);
                break;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (event.getType() == RefreshEvent.Type.THEME) recreate();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onServerEvent(ServerEvent event) {
        if (event.type() == ServerEvent.Type.PUSH) VideoActivity.push(this, event.text());
        if (event.type() == ServerEvent.Type.SEARCH) SearchActivity.start(this, event.text());
    }

    @Override
    public boolean onNavigationItemSelected(@NonNull MenuItem item) {
        // renderNav() also selects items; that must not read as a user tap.
        if (applying) return true;
        if (item.getItemId() == R.id.setting) return change(TAB_SETTING);
        if (item.getItemId() == R.id.vod) return change(TAB_VOD);
        if (item.getItemId() == R.id.live) return openLive();
        return false;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        App.post(() -> checkOrientation(newConfig), 100);
    }

    private void checkOrientation(Configuration newConfig) {
        if (orientation != newConfig.orientation) {
            orientation = newConfig.orientation;
            RefreshEvent.home();
        }
        setPadNavigation();
    }

    @Override
    protected void onBackInvoked() {
        if (!nav().getMenu().findItem(R.id.vod).isVisible()) {
            setNavigation();
            return;
        }
        int parent = current >= 0 && current < PARENTS.length ? PARENTS[current] : -1;
        if (parent >= 0) {
            change(parent);
        } else if (mManager.canBack(TAB_VOD)) {
            if (PlaybackService.isRunning()) moveTaskToBack(true);
            else super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        LiveConfig.get().clear();
        VodConfig.get().clear();
        AppDatabase.backup();
        OkHttp.get().clear();
        Source.get().exit();
        Server.get().stop();
        super.onDestroy();
    }
}
