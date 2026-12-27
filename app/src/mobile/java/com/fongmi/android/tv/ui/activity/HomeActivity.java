package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewbinding.ViewBinding;
import androidx.window.core.layout.WindowWidthSizeClass;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Updater;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.api.node.NodeRuntime;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.databinding.ActivityHomeBinding;
import com.fongmi.android.tv.db.BackupManager;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.event.StateEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.playback.ExternalPlayback;
import com.fongmi.android.tv.receiver.ShortcutReceiver;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.service.PlaybackServiceConnection;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.FragmentStateManager;
import com.fongmi.android.tv.ui.fragment.LibraryFragment;
import com.fongmi.android.tv.ui.fragment.ModuleFragment;
import com.fongmi.android.tv.ui.fragment.SettingDanmakuFragment;
import com.fongmi.android.tv.ui.fragment.SettingFragment;
import com.fongmi.android.tv.ui.fragment.SettingMetadataFragment;
import com.fongmi.android.tv.ui.fragment.SubtitleServicesFragment;
import com.fongmi.android.tv.ui.fragment.SettingOutputFragment;
import com.fongmi.android.tv.ui.fragment.SettingPlayerFragment;
import com.fongmi.android.tv.ui.fragment.SettingPreloadFragment;
import com.fongmi.android.tv.ui.fragment.VodFragment;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.net.OkHttp;
import com.google.android.material.navigation.NavigationBarView;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

public class HomeActivity extends BaseActivity implements NavigationBarView.OnItemSelectedListener {

    private static final String STATE_ACTION_HANDLED = "action_handled";
    private static volatile int instanceCount;

    public static boolean isRunning() {
        return instanceCount > 0;
    }

    private FragmentStateManager mManager;
    private ActivityHomeBinding mBinding;
    private Intent pendingAction;
    private boolean actionReady;
    private int orientation;

    private static final int TAB_VOD = 0;
    private static final int TAB_SETTING = 1;
    private static final int TAB_LIBRARY = 9;
    /** Menu entry of each destination; a settings sub page highlights its tab. */
    private static final int[] MENU_IDS = {R.id.vod, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.setting, R.id.library};
    /** Destination the back key returns to; -1 marks a tab root. */
    private static final int[] PARENTS = {-1, TAB_VOD, TAB_SETTING, TAB_SETTING, 2, 2, TAB_SETTING, 2, 2, -1};

    private int current = TAB_VOD;
    private boolean applying;

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityHomeBinding.inflate(getLayoutInflater());
    }

    public static void showTab(Activity activity, int position) {
        Intent intent = new Intent(activity, HomeActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("position", position);
        activity.startActivity(intent);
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
        playbackConnection().cancelMediaSearch();
        pendingAction = intent;
        consumeAction();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != ExternalPlayback.REQUEST_CODE) return;
        setResult(resultCode, data);
        finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        instanceCount++;
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        if (savedInstanceState == null || !savedInstanceState.getBoolean(STATE_ACTION_HANDLED)) pendingAction = getIntent();
        new ViewModelProvider(this).get(SiteViewModel.class).getAction().observe(this, result -> WebActivity.handleAction(this, result));
        orientation = getResources().getConfiguration().orientation;
        for (NavigationBarView nav : navViews()) nav.setOnItemSelectedListener(this);
        initFragment(savedInstanceState);
        if (savedInstanceState != null) current = restoreCurrent();
        int position = getIntent().getIntExtra("position", -1);
        if (position >= 0) {
            getIntent().removeExtra("position");
            change(position);
        }
        setAdaptiveNavigation();
        renderNav();
        Updater.get().start(this, false);
        checkPermission();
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

    private NavigationBarView nav() {
        return mBinding.rail.getVisibility() == View.VISIBLE ? mBinding.rail : mBinding.navigation;
    }

    private void setAdaptiveNavigation() {
        boolean rail = isWindowAtLeastMedium();
        mBinding.rail.setVisibility(rail ? View.VISIBLE : View.GONE);
        mBinding.navigation.setVisibility(rail ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onAdaptiveLayoutChanged(@NonNull WindowWidthSizeClass widthSizeClass) {
        setAdaptiveNavigation();
    }

    private void renderNav() {
        int id = MENU_IDS[Math.min(Math.max(current, 0), MENU_IDS.length - 1)];
        applying = true;
        for (NavigationBarView bar : navViews()) {
            bar.getMenu().findItem(R.id.vod).setVisible(true);
            bar.getMenu().findItem(R.id.library).setVisible(true);
            bar.getMenu().findItem(R.id.setting).setVisible(true);
            bar.getMenu().findItem(R.id.live).setVisible(LiveConfig.hasUrl());
            bar.setSelectedItemId(id);
        }
        applying = false;
    }

    private int restoreCurrent() {
        Fragment primary = getSupportFragmentManager().getPrimaryNavigationFragment();
        if (primary == null) return TAB_VOD;
        for (int position = PARENTS.length - 1; position >= 0; position--) {
            if (primary == mManager.getFragment(position)) return position;
        }
        return TAB_VOD;
    }

    private void checkAction(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_VIEW.equals(intent.getAction())) {
            ExternalPlayback.open(this, intent, this::loadLive);
        } else if (Intent.ACTION_SEARCH.equals(intent.getAction())) {
            String keyword = intent.getStringExtra(SearchManager.QUERY);
            if (!TextUtils.isEmpty(keyword)) SearchActivity.start(this, keyword);
        } else if (MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH.equals(intent.getAction())) {
            searchAndPlay(intent.getStringExtra(SearchManager.QUERY));
        }
    }

    private void searchAndPlay(String query) {
        if (isDestroyed()) return;
        playbackConnection().playFromSearch(query == null ? "" : query.trim());
    }

    private PlaybackServiceConnection playbackConnection() {
        return new ViewModelProvider(this).get(PlaybackServiceConnection.class);
    }

    private void consumeAction() {
        if (!actionReady || pendingAction == null) return;
        Intent intent = pendingAction;
        pendingAction = null;
        checkAction(intent);
    }

    private void onConfigReady() {
        actionReady = true;
        consumeAction();
    }

    private void initFragment(Bundle savedInstanceState) {
        mManager = new FragmentStateManager(mBinding.container, getSupportFragmentManager(), this::createFragment);
        if (savedInstanceState == null) change(0);
    }

    private Fragment createFragment(int position) {
        return switch (position) {
            case 0 -> VodFragment.newInstance();
            case 1 -> SettingFragment.newInstance();
            case 2 -> SettingPlayerFragment.newInstance();
            case 3 -> SettingDanmakuFragment.newInstance();
            case 4 -> SettingPreloadFragment.newInstance();
            case 5 -> SettingOutputFragment.newInstance();
            case 6 -> ModuleFragment.newInstance();
            case 7 -> SettingMetadataFragment.newInstance();
            case 8 -> new SubtitleServicesFragment();
            case 9 -> LibraryFragment.newInstance();
            default -> null;
        };
    }

    private void checkPermission() {
        PermissionUtil.requestLocalNetwork(this, this::onNetworkPermissionResult);
    }

    private void onNetworkPermissionResult(boolean allGranted) {
        PermissionUtil.requestNotify(this);
        initConfig();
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
                onConfigReady();
            }

            @Override
            public void error(String msg) {
                onConfigReady();
                StateEvent.empty();
                Notify.show(msg);
            }
        };
    }

    private void loadLive(String url) {
        if (isFinishing() || isDestroyed()) return;
        LiveConfig.load(Config.find(url, 1), new Callback() {
            @Override
            public void success() {
                if (getIntent().getBooleanExtra(ExternalPlayback.FORWARD_RESULT, false)) startActivityForResult(new Intent(HomeActivity.this, LiveActivity.class).putExtra("empty", LiveConfig.isEmpty()), ExternalPlayback.REQUEST_CODE);
                else openLive();
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
                if (getIntent().getBooleanExtra(ExternalPlayback.FORWARD_RESULT, false)) finish();
            }
        });
    }

    private void setNavigation() {
        setAdaptiveNavigation();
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

    public void showTranslationServices() {
        change(7);
    }

    public void showSubtitleServices() {
        change(8);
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
        if (applying) return true;
        if (item.getItemId() == R.id.setting) return change(TAB_SETTING);
        if (item.getItemId() == R.id.vod) return change(TAB_VOD);
        if (item.getItemId() == R.id.library) return change(TAB_LIBRARY);
        if (item.getItemId() == R.id.live) return openLive();
        return false;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        App.post(() -> checkOrientation(newConfig), 100);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        outState.putBoolean(STATE_ACTION_HANDLED, pendingAction == null);
        super.onSaveInstanceState(outState);
    }

    private void checkOrientation(Configuration newConfig) {
        if (orientation != newConfig.orientation) {
            orientation = newConfig.orientation;
            RefreshEvent.home();
        }
        setAdaptiveNavigation();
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
            if (PlaybackService.isRunning()) Util.moveToBackground(this);
            else super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        if (--instanceCount == 0 && !isChangingConfigurations()) {
            BackupManager.backup();
            releaseResources();
        }
        super.onDestroy();
    }

    public static void releaseResources() {
        if (isRunning() || PlaybackService.isRunning()) return;
        LiveConfig.get().clear();
        VodConfig.get().destroy();
        OkHttp.get().clear();
        Source.get().exit();
        Server.get().stop();
        NodeRuntime.get().releaseIfUnused();
    }
}
