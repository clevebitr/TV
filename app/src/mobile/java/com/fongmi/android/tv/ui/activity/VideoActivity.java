package com.fongmi.android.tv.ui.activity;

import static com.github.catvod.utils.Util.substring;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.style.ClickableSpan;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.ui.custom.ControlOverlayAnimator;
import com.fongmi.android.tv.ui.custom.PlayerSeekView;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.transition.ChangeBounds;
import androidx.transition.TransitionManager;
import androidx.viewbinding.ViewBinding;
import androidx.window.core.layout.WindowWidthSizeClass;

import com.bumptech.glide.request.transition.Transition;
import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;
import com.google.android.flexbox.FlexDirection;
import com.google.android.flexbox.FlexboxLayoutManager;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.metadata.CastMember;
import com.fongmi.android.tv.metadata.MediaComment;
import com.fongmi.android.tv.metadata.MediaIdentity;
import com.fongmi.android.tv.metadata.MatchConfidence;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.fongmi.android.tv.sync.SyncPlayHud;
import com.fongmi.android.tv.sync.SyncPlayItem;
import com.fongmi.android.tv.sync.SyncPlayManager;
import com.fongmi.android.tv.sync.SyncPlayOverlay;
import com.fongmi.android.tv.databinding.ActivityVideoBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.CastEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.CustomTarget;
import com.fongmi.android.tv.model.VideoViewModel;
import com.fongmi.android.tv.playback.ExternalPlayback;
import com.fongmi.android.tv.playback.PlaybackAction;
import com.fongmi.android.tv.playback.PlaybackIntent;
import com.fongmi.android.tv.playback.PlaybackOrientation;
import com.fongmi.android.tv.playback.PlaybackReset;
import com.fongmi.android.tv.playback.PlaybackResult;
import com.fongmi.android.tv.playback.vod.VodDetailResult;
import com.fongmi.android.tv.playback.vod.VodPlayRequest;
import com.fongmi.android.tv.playback.vod.VodPlaybackController;
import com.fongmi.android.tv.playback.vod.VodPlaybackHost;
import com.fongmi.android.tv.playback.vod.VodPlaybackMedia;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.danmaku.DanmakuPlayer;
import com.fongmi.android.tv.player.media.MediaItemFactory;
import com.fongmi.android.tv.player.media.PlaySpec;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.setting.DanmakuConfig;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.ui.adapter.CastAdapter;
import com.fongmi.android.tv.ui.adapter.CommentAdapter;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.adapter.FlagAdapter;
import com.fongmi.android.tv.ui.adapter.GenreAdapter;
import com.fongmi.android.tv.ui.adapter.QualityAdapter;
import com.fongmi.android.tv.ui.adapter.QuickAdapter;
import com.fongmi.android.tv.ui.base.ViewType;
import com.fongmi.android.tv.ui.custom.PinchScaleFeedback;
import com.fongmi.android.tv.ui.custom.TouchInput;
import com.fongmi.android.tv.ui.custom.TapSeekFeedback;
import com.fongmi.android.tv.ui.custom.CustomMovement;
import com.fongmi.android.tv.ui.custom.MaxHeightRecyclerView;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.ui.dialog.CastDialog;
import com.fongmi.android.tv.ui.dialog.ControlDialog;
import com.fongmi.android.tv.ui.dialog.DanmakuDialog;
import com.fongmi.android.tv.ui.dialog.EpisodeGridDialog;
import com.fongmi.android.tv.ui.dialog.EpisodeListDialog;
import com.fongmi.android.tv.ui.dialog.InfoDialog;
import com.fongmi.android.tv.ui.dialog.MetadataScrapeDialog;
import com.fongmi.android.tv.ui.dialog.ParseDialog;
import com.fongmi.android.tv.ui.dialog.ReceiveDialog;
import com.fongmi.android.tv.ui.dialog.SpeedSettingDialog;
import com.fongmi.android.tv.ui.dialog.SubtitleSettingDialog;
import com.fongmi.android.tv.ui.dialog.SyncPlayDialog;
import com.fongmi.android.tv.ui.dialog.TrackDialog;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PiP;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.fongmi.android.tv.utils.Timer;
import com.fongmi.android.tv.utils.Traffic;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.utils.UriUtil;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public class VideoActivity extends PlaybackActivity implements Clock.Callback, TouchInput.Listener, ControlDialog.Listener, ParseDialog.Listener, VodPlaybackHost, FlagAdapter.OnClickListener, EpisodeAdapter.OnClickListener, QualityAdapter.OnClickListener, QuickAdapter.OnClickListener, CastDialog.Listener, InfoDialog.Listener, MetadataScrapeDialog.Listener, SyncPlayManager.Listener {

    private ActivityVideoBinding mBinding;
    private VideoViewModel mViewModel;
    private VodPlaybackController mVod;

    private static final long SOURCE_SWITCH_GUARD = 15000;
    private static final long STILLS_WATCHDOG_MS = 8000L;
    private static final int COMMENT_PREVIEW = 2;

    private String pendingEpisode;
    private String pendingSite;
    private int pendingIndex = -1;
    private Episode syncEpisode;
    private SyncPlayOverlay syncOverlay;
    private SyncPlayHud syncHud;
    private DanmakuPlayer danmakuPlayer;
    private boolean actionCrowded;
    private boolean syncSwitching;
    private long syncSwitchAt;
    private String syncSwitchName;
    private boolean imeVisible;
    private boolean layoutRecreationRequested;
    private boolean pendingLayoutRecreate;
    private boolean detailSettled;
    private boolean restoreDetailRequested;
    private CastAdapter mCastAdapter;
    private CommentAdapter mCommentAdapter;
    private boolean mCommentsExpanded;
    private boolean mMetadataScrapeShown;
    private GenreAdapter mGenreAdapter;
    private final Object mMetadataTag = new Object();
    private int metadataRequestToken;
    private boolean metadataLoading;
    private int metadataLoadingText;
    private boolean metadataSupplementing;
    private boolean metadataStillsLoading;
    private boolean metadataNotFound;
    private boolean metadataFailed;
    private boolean metadataUncertain;
    private boolean metadataFinalized = true;
    private CharSequence metadataFailedText = "";
    private ValueAnimator skeletonAnimator;
    private int stillsBatch;
    private int stillsPending;
    private String stillsKey = "";
    private final Runnable mStillsWatchdog = () -> {
        if (!metadataStillsLoading) return;
        stillsBatch++;
        stillsPending = 0;
        metadataStillsLoading = false;
        updateMetadataStatus();
    };
    private View mPanelHandle;
    private float mPanelRatio;
    private float mPanelDragStartX;
    private float mPanelDragStartRatio;
    private SpaceItemDecoration mEpisodeDecoration;
    private int mEpisodeSpan;
    private Vod mCurrentVod;
    private com.fongmi.android.tv.metadata.MediaMetadata mCurrentMetadata;
    private String playbackDescription = "";
    private String artworkUrl = "";
    private String mPrimaryTitle = "";

    private final SyncPlayManager.EpisodeHandler syncEpisodeHandler = new SyncPlayManager.EpisodeHandler() {

        private long lastSwitchAt;
        private String lastSite = "";

        @Override
        public SyncPlayItem getCurrentItem() {
            Site site = getSite();
            History history = mHistory;
            Episode item = syncEpisode;
            if (item == null && mEpisodeAdapter != null && mEpisodeAdapter.getItemCount() > 0) item = mEpisodeAdapter.getActivated();
            String episode = item == null || item.getName() == null ? "" : item.getName();
            String siteKey = site == null ? "" : site.getKey();
            String vodId = history != null && siteKey.equals(history.getSiteKey()) ? history.getVodId() : "";
            String vodName = history == null ? "" : history.getVodName();
            int index = mEpisodeAdapter == null || item == null ? -1 : mEpisodeAdapter.getItems().indexOf(item);
            return new SyncPlayItem(episode, siteKey, vodId, index, vodName);
        }

        @Override
        public boolean switchTo(SyncPlayItem item) {
            if (mVod == null || !item.hasEpisode()) return false;
            Site site = getSite();
            String current = site == null ? "" : site.getKey();
            String vodName = mHistory == null ? "" : mHistory.getVodName();
            boolean sameVod = !item.hasVodName() || vodName.isEmpty() || item.getVodName().equals(vodName);
            AppLog.d("SyncPlay", "switchTo episode=" + item.getEpisode() + " site=" + item.getSite() + " vod=" + item.getVodId() + " index=" + item.getIndex() + " sameVod=" + sameVod);
            if (sameVod && mVod.selectEpisode(item.getEpisode(), item.getIndex())) return true;
            if (!item.hasSource() || item.getSite().equals(current)) return false;
            if (item.getSite().equals(lastSite) && SystemClock.elapsedRealtime() - lastSwitchAt < SOURCE_SWITCH_GUARD) return true;
            Site target = VodConfig.get().getSite(item.getSite());
            if (target == null || target.getKey().isEmpty()) return false;
            lastSite = current;
            lastSwitchAt = SystemClock.elapsedRealtime();
            pendingEpisode = item.getEpisode();
            pendingIndex = item.getIndex();
            pendingSite = item.getSite();
            syncSwitching = true;
            syncSwitchAt = SystemClock.elapsedRealtime();
            syncSwitchName = item.getEpisode();
            Vod vod = new Vod();
            vod.setSite(target);
            vod.setId(item.getVodId());
            vod.setName(mHistory == null ? "" : mHistory.getVodName());
            mVod.selectSource(vod);
            Notify.show(ResUtil.getString(R.string.sync_play_source_changed, target.getName()));
            return true;
        }
    };
    private FlagAdapter mFlagAdapter;
    private EpisodeAdapter mEpisodeAdapter;
    private QualityAdapter mQualityAdapter;
    private QuickAdapter mQuickAdapter;
    private ViewGroup.LayoutParams mFrameParams;
    private Insets lastBars;
    private Insets lastCutout;
    private ValueAnimator mAnimator;
    private TouchInput mInput;
    private PinchScaleFeedback mScaleFeedback;
    private TapSeekFeedback mSeekFeedback;
    private Clock mClock;
    private PiP mPiP;
    private Runnable mR1;
    private Runnable mR2;
    private Runnable mR3;
    private Runnable mR4;
    private History mHistory;
    private boolean fullscreen;
    private boolean webFullscreen;
    private boolean externalPlaybackCompleted;
    private boolean useParse;
    private boolean rotate;

    public static void push(FragmentActivity activity, String text) {
        if (TextUtils.isEmpty(text)) return;
        Uri uri = UriUtil.uri(text);
        if (FileChooser.isFileSource(uri)) file(activity, uri);
        else start(activity, Sniffer.getUrl(text));
    }

    public static void file(FragmentActivity activity, Uri fileUri) {
        if (fileUri == null || activity.isFinishing() || activity.isDestroyed()) return;
        start(activity, SiteApi.LOCAL, fileUri.toString(), FileUtil.getDisplayName(fileUri));
    }

    public static void cast(Activity activity, History history) {
        history = history.copy();
        history.setVodPic(ImgUtil.cache(history.getVodPic()));
        Intent intent = createIntent(activity, history.getSiteKey(), history.getVodId(), history.getVodName(), history.getVodPic());
        intent.putExtra("history", history.toString());
        activity.startActivity(intent);
    }

    public static void collect(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null, true);
    }

    public static void collect(Activity activity, String key, Vod item) {
        Intent intent = createIntent(activity, key, item);
        intent.putExtra("collect", true);
        activity.startActivity(intent);
    }

    public static void start(Activity activity, String key, Vod item, String mark) {
        Intent intent = createIntent(activity, key, item);
        intent.putExtra("mark", item.getPlayId().isEmpty() ? mark : null);
        activity.startActivity(intent);
    }

    public static void start(Activity activity, String url) {
        start(activity, SiteApi.PUSH, url, url);
    }

    public static void start(Activity activity, String key, String id, String name) {
        start(activity, key, id, name, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark) {
        start(activity, key, id, name, pic, mark, false);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark, boolean collect) {
        Intent intent = createIntent(activity, key, id, name, pic);
        intent.putExtra("collect", collect);
        intent.putExtra("mark", mark);
        activity.startActivity(intent);
    }

    private static Intent createIntent(Activity activity, String key, Vod item) {
        Intent intent = createIntent(activity, key, item.getId(), item.getName(), item.getPic());
        intent.putExtra("playId", item.getPlayId());
        return intent;
    }

    private static Intent createIntent(Activity activity, String key, String id, String name, String pic) {
        Intent intent = new Intent(activity, VideoActivity.class);
        intent.putExtra("name", name);
        intent.putExtra("key", key);
        intent.putExtra("id", id);
        putPic(intent, pic);
        return intent;
    }

    private static void putPic(Intent intent, String pic) {
        intent.removeExtra("pic");
        pic = ImgUtil.cache(pic);
        if (!TextUtils.isEmpty(pic)) intent.putExtra("pic", pic);
    }

    private String getName() {
        return Objects.toString(getIntent().getStringExtra("name"), "");
    }

    private String getPic() {
        return Objects.toString(getIntent().getStringExtra("pic"), "");
    }

    private String getMark() {
        return Objects.toString(getIntent().getStringExtra("mark"), "");
    }

    private String getKey() {
        return Objects.toString(getIntent().getStringExtra("key"), "");
    }

    private String getId() {
        return Objects.toString(getIntent().getStringExtra("id"), "");
    }

    private boolean isSameVideo(Intent intent) {
        String key = Objects.toString(intent.getStringExtra("key"), "");
        String id = Objects.toString(intent.getStringExtra("id"), "");
        return TextUtils.equals(key, getKey()) && TextUtils.equals(id, getId());
    }

    @Override
    public String getHistoryKey() {
        return getKey().concat(AppDatabase.SYMBOL).concat(getId()).concat(AppDatabase.SYMBOL) + VodConfig.getCid();
    }

    @Override
    public History takeCastHistory() {
        Intent intent = getIntent();
        History history = History.objectFrom(intent.getStringExtra("history"));
        intent.removeExtra("history");
        return history;
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private int getScale() {
        return mHistory != null && mHistory.getScale() != -1 ? Math.clamp(mHistory.getScale(), PlayerSetting.MIN_SCALE, PlayerSetting.MAX_SCALE) : PlayerSetting.getScale();
    }

    private void setScale(int scale) {
        mVod.setScale(scale);
        mBinding.player.setResizeMode(PlayerSetting.getScaleMode(scale));
        mBinding.control.action.actionScale.setText(ResUtil.getStringArray(R.array.select_scale)[scale]);
    }

    @Override
    public boolean isFromCollect() {
        return getIntent().getBooleanExtra("collect", false);
    }

    private boolean isAutoRotate() {
        return Settings.System.getInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
    }

    private boolean isLand() {
        return "land".equals(mBinding.getRoot().getTag());
    }

    private boolean isPort() {
        return "port".equals(mBinding.getRoot().getTag());
    }

    private boolean isWindowLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    @Override
    protected void onAdaptiveLayoutChanged(@NonNull WindowWidthSizeClass widthSizeClass) {
        if (updateAdaptiveLayout(getResources().getConfiguration())) return;
        updatePortHeight();
    }

    private boolean updateAdaptiveLayout(@NonNull Configuration config) {
        if (layoutRecreationRequested) return true;
        if (isFinishing() || isDestroyed() || isWebPlaybackActive()) return false;
        // 与 layout-w600dp-land 资源限定符保持一致，避免窗口拖动过程中判定与已加载布局错位
        boolean dualPane = config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.screenWidthDp >= 600;
        if (dualPane == isLand()) {
            pendingLayoutRecreate = false;
            return false;
        }
        if (isFullscreen() || isInPictureInPictureMode()) return false;
        if (!getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
            pendingLayoutRecreate = true;
            return false;
        }
        layoutRecreationRequested = true;
        recreate();
        return true;
    }

    private void resizeTablet() {
        if (!isLand() || isFullscreen() || isInPictureInPictureMode()) return;
        int width = mBinding.getRoot().getWidth();
        int fullHeight = mBinding.getRoot().getHeight();
        int height = fullHeight - mBinding.statusBar.getHeight();
        if (width <= 0 || height <= 0) return;
        int left = splitLeft(width);
        RelativeLayout.LayoutParams video = (RelativeLayout.LayoutParams) mFrameParams;
        RelativeLayout.LayoutParams panel = (RelativeLayout.LayoutParams) mBinding.swipeLayout.getLayoutParams();
        if (video.width != left) {
            video.width = left;
            mBinding.video.setLayoutParams(video);
        }
        if (panel.width != width - left || panel.height != height) {
            panel.width = width - left;
            panel.height = height;
            mBinding.swipeLayout.setLayoutParams(panel);
        }
        updatePanelHandle(left, height);
        updateEpisodeSpan(width - left);
        updateTabletHeight();
    }

    /** 按右侧面板宽度折算选集网格列数，保证「第 xxx 集」类按钮有足够宽度不截断。 */
    private void updateEpisodeSpan(int panelWidth) {
        if (!(mBinding.episode.getLayoutManager() instanceof GridLayoutManager manager)) return;
        int content = Math.max(0, panelWidth - ResUtil.dp2px(32));
        int target = ResUtil.dp2px(140);
        int span = Math.max(2, Math.min(4, Math.round(content / (float) Math.max(1, target))));
        if (span == mEpisodeSpan) return;
        mEpisodeSpan = span;
        manager.setSpanCount(span);
        if (mEpisodeDecoration != null) mBinding.episode.removeItemDecoration(mEpisodeDecoration);
        mEpisodeDecoration = new SpaceItemDecoration(span, 8);
        mBinding.episode.addItemDecoration(mEpisodeDecoration);
    }

    private int splitLeft(int width) {
        int left = Math.round(width * getPanelRatio());
        int min = Math.round(width * 0.45f);
        int max = Math.round(width * 0.82f);
        return Math.max(min, Math.min(max, left));
    }

    private float getPanelRatio() {
        if (mPanelRatio <= 0f) mPanelRatio = clampPanelRatio(Prefers.getFloat("video_panel_ratio", 0.7f));
        return mPanelRatio;
    }

    private static float clampPanelRatio(float ratio) {
        return Math.max(0.45f, Math.min(0.82f, ratio));
    }

    private void updatePanelHandle(int left, int height) {
        if (mPanelHandle == null) return;
        ViewGroup.LayoutParams params = mPanelHandle.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            mPanelHandle.setLayoutParams(params);
        }
        mPanelHandle.setX(left - ResUtil.dp2px(12));
        mPanelHandle.setY(mBinding.statusBar.getHeight());
    }

    private void setupPanelHandle() {
        mPanelHandle = findViewById(R.id.panelHandle);
        if (mPanelHandle == null) return;
        mPanelHandle.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mPanelDragStartX = event.getRawX();
                    mPanelDragStartRatio = getPanelRatio();
                    if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int width = mBinding.getRoot().getWidth();
                    if (width <= 0) return true;
                    float delta = (event.getRawX() - mPanelDragStartX) / width;
                    mPanelRatio = clampPanelRatio(mPanelDragStartRatio + delta);
                    resizeTablet();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(false);
                    Prefers.put("video_panel_ratio", getPanelRatio());
                    return true;
                default:
                    return false;
            }
        });
    }

    private void updateTabletHeight() {
        if (!isLand() || isFullscreen() || isInPictureInPictureMode()) return;
        int width = mBinding.getRoot().getWidth();
        int fullHeight = mBinding.getRoot().getHeight();
        int height = fullHeight - mBinding.statusBar.getHeight();
        int left = splitLeft(width);
        if (left <= 0 || height <= 0) return;
        int maxHeight = Math.round(height * 0.85f);
        int videoHeight = Math.min(maxHeight, Math.round(left * 9f / 16f));
        if (service() != null) {
            int videoWidth = player().getVideoWidth();
            int ratioHeight = player().getVideoHeight();
            if (videoWidth > 0 && ratioHeight > 0) videoHeight = Math.min(maxHeight, Math.round(left * (float) ratioHeight / videoWidth));
        }
        RelativeLayout.LayoutParams video = (RelativeLayout.LayoutParams) mFrameParams;
        if (video.height != videoHeight) {
            video.height = videoHeight;
            mBinding.video.setLayoutParams(video);
        }
        View info = findViewById(R.id.infoPanel);
        if (info == null) return;
        RelativeLayout.LayoutParams infoParams = (RelativeLayout.LayoutParams) info.getLayoutParams();
        if (infoParams.width != left || infoParams.height != height - videoHeight) {
            infoParams.width = left;
            infoParams.height = height - videoHeight;
            info.setLayoutParams(infoParams);
        }
    }

    private void updateTabletChrome() {
        if (!isLand()) return;
        int visibility = !isFullscreen() && !isInPictureInPictureMode() ? View.VISIBLE : View.INVISIBLE;
        mBinding.swipeLayout.setVisibility(visibility);
        View info = findViewById(R.id.infoPanel);
        if (info != null) info.setVisibility(visibility);
        if (mPanelHandle != null) mPanelHandle.setVisibility(visibility);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityVideoBinding.inflate(getLayoutInflater());
    }

    @Override
    protected PlaybackService.NavigationCallback getNavigationCallback() {
        return mNavigationCallback;
    }

    @Override
    protected PlayerView getPlayerView() {
        return mBinding.player;
    }

    @Override
    protected PlayerSeekView getSeekView() {
        return mBinding.control.seek;
    }

    @Override
    protected void onServiceConnected() {
        mVod.onPlaybackServiceReady();
        checkLand();
        syncDanmakuState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (TextUtils.isEmpty(intent.getStringExtra("id")) || (isSameVideo(intent) && !intent.hasExtra("history") && TextUtils.isEmpty(intent.getStringExtra("playId")))) return;
        externalPlaybackCompleted = false;
        invalidateMetadata();
        mBinding.swipeLayout.setRefreshing(true);
        saveHistory(true);
        stopBackgroundAudio();
        mVod.reset();
        setPlaybackIntent(intent);
        renderFallbackName(getName());
        updateNavigationKey();
        checkControl();
        setOrient();
        checkId();
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        super.initView(savedInstanceState);
        ViewCompat.setOnApplyWindowInsetsListener(mBinding.getRoot(), (v, insets) -> setStatusBar(insets));
        mInput = TouchInput.create(this, mBinding.player, this);
        mScaleFeedback = new PinchScaleFeedback(mBinding.widget.widgetScale);
        mSeekFeedback = new TapSeekFeedback(mBinding.video, mInput::cancelSeekTaps);
        mFrameParams = mBinding.video.getLayoutParams();
        if (getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) {
            int statusHeight = getSystemStatusBarHeight();
            ViewGroup.LayoutParams statusParams = mBinding.statusBar.getLayoutParams();
            if (statusHeight > 0 && statusParams.height != statusHeight) {
                statusParams.height = statusHeight;
                mBinding.statusBar.setLayoutParams(statusParams);
            }
        }
        mBinding.content.setMaxLines(contentCollapsedLines());
        setupPanelHandle();
        initPortHeight();
        mBinding.getRoot().addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            resizeTablet();
            applyInfoWidthCap();
        });
        mBinding.progressLayout.showProgress();
        mBinding.swipeLayout.setEnabled(false);
        mClock = Clock.create();
        mR1 = this::hideControlOnTimeout;
        mR2 = this::setTraffic;
        mR3 = this::setOrient;
        mR4 = this::showEmpty;
        mPiP = new PiP();
        setRecyclerView();
        setVideoView();
        setViewModel();
        showProgress();
        setAnimator();
        syncOverlay = SyncPlayOverlay.attach(mBinding.syncOverlayLayer);
        if (mBinding.syncHud != null) syncHud = SyncPlayHud.attach(mBinding.syncHud);
        // 弹幕视图 id 保持唯一，避免与旧布局或控制条同名控件混淆
        // agents see: .agents/memories/codes/danmaku-VideoActivity#平板旧布局残留导致误绑定
        danmakuPlayer = new DanmakuPlayer(mBinding.danmakuView);
        danmakuPlayer.setConfig(DanmakuSetting.getConfig());
        danmakuPlayer.setEnabled(DanmakuSetting.isShow());
        danmakuPlayer.setFullscreen(isFullscreen());
        SyncPlayManager.get().setHudEnabled(isFullscreen() && !isInPictureInPictureMode());
        renderFallbackName(getName());
        checkId();
        ViewCompat.requestApplyInsets(mBinding.getRoot());
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    protected void initEvent() {
        mBinding.name.setOnClickListener(view -> onName());
        mBinding.more.setOnClickListener(view -> onMore());
        mBinding.metadata.actor.setOnClickListener(view -> onActor());
        mBinding.metadata.statusRow.setOnClickListener(view -> onMetadataStatusClick());
        mBinding.metadata.refresh.setOnClickListener(view -> refreshMetadata());
        mBinding.metadata.commentsToggle.setOnClickListener(view -> {
            mCommentsExpanded = !mCommentsExpanded;
            renderComments(mCurrentMetadata);
        });
        mBinding.metadata.select.setOnClickListener(view -> showMetadataScrape());
        mBinding.metadata.getRoot().setOnLongClickListener(view -> {
            refreshMetadata();
            return true;
        });
        mBinding.metadata.attribution.setOnLongClickListener(view -> {
            refreshMetadata();
            return true;
        });
        mBinding.content.setOnClickListener(view -> onContent());
        mBinding.reverse.setOnClickListener(view -> onReverse());
        mBinding.metadata.director.setOnClickListener(view -> onDirector());
        mBinding.name.setOnLongClickListener(view -> onChange());
        mBinding.content.setOnLongClickListener(view -> onCopy());
        mBinding.control.back.setOnClickListener(view -> onBack());
        mBinding.control.cast.setOnClickListener(view -> onCast());
        mBinding.control.info.setOnClickListener(view -> onInfo());
        mBinding.control.keep.setOnClickListener(view -> onKeep());
        mBinding.control.play.setOnClickListener(view -> checkPlay());
        mBinding.control.next.setOnClickListener(view -> checkNext());
        mBinding.control.prev.setOnClickListener(view -> checkPrev());
        mBinding.control.setting.setOnClickListener(view -> onSetting());
        mBinding.control.heading.setOnLongClickListener(view -> onChange());
        mBinding.control.right.lock.setOnClickListener(view -> onLock());
        mBinding.control.right.rotate.setOnClickListener(view -> onRotate());
        mBinding.control.action.text.setOnClickListener(this::onTrack);
        mBinding.control.action.audio.setOnClickListener(this::onTrack);
        mBinding.control.action.actionVideo.setOnClickListener(this::onTrack);
        mBinding.control.action.actionScale.setOnClickListener(view -> onScale());
        mBinding.control.action.speed.setOnClickListener(view -> onSpeed());
        mBinding.control.action.reset.setOnClickListener(view -> onReset());
        mBinding.control.action.replay.setOnClickListener(view -> onReplay());
        mBinding.control.action.parse.setOnClickListener(view -> onParse());
        mBinding.control.action.ending.setOnClickListener(view -> onEnding());
        mBinding.control.action.repeat.setOnClickListener(view -> onRepeat());
        mBinding.control.action.opening.setOnClickListener(view -> onOpening());
        mBinding.control.action.episodes.setOnClickListener(view -> onEpisodes());
        mBinding.control.action.speed.setOnLongClickListener(view -> onSpeedLong());
        mBinding.control.action.ending.setOnLongClickListener(view -> onEndingReset());
        mBinding.control.action.opening.setOnLongClickListener(view -> onOpeningReset());
        mBinding.video.setOnTouchListener((view, event) -> mInput.onTouchEvent(event));
        mBinding.control.action.getRoot().setOnTouchListener(this::onActionTouch);
        mBinding.control.action.together.setOnClickListener(view -> onTogether());
        mBinding.control.action.moreAction.setOnClickListener(view -> onMoreAction());
        mBinding.control.moreButton.setOnClickListener(view -> onMoreAction());
        mBinding.control.action.chatSend.setOnClickListener(view -> submitChat());
        mBinding.control.action.actionDanmaku.setOnClickListener(view -> onDanmaku());
        mBinding.control.danmaku.setOnClickListener(view -> onDanmakuShow());
        mBinding.control.action.chatInput.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEND && action != EditorInfo.IME_ACTION_DONE) return false;
            submitChat();
            return true;
        });
        mBinding.control.action.chatInput.setOnFocusChangeListener((view, focused) -> {
            if (!isVisible(mBinding.control.getRoot())) return;
            if (focused) App.removeCallbacks(mR1);
            else setR1Callback();
        });
        mBinding.swipeLayout.setOnRefreshListener(this::onSwipeRefresh);
    }

    private WindowInsetsCompat setStatusBar(WindowInsetsCompat insets) {
        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
        Insets cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
        lastBars = bars;
        lastCutout = cutout;
        applyStatusInsets(bars, cutout);
        checkIme(insets.isVisible(WindowInsetsCompat.Type.ime()));
        return insets;
    }

    /** statusBar 占位高度决定非全屏视频顶部位置；全屏时清零，避免把全屏视频顶下去。 */
    private void applyStatusInsets(Insets bars, Insets cutout) {
        int barsTop = Math.max(bars.top, cutout.top);
        int spacerTop = 0;
        if (!isFullscreen()) {
            spacerTop = barsTop > 0 ? barsTop : (getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT ? getSystemStatusBarHeight() : 0);
        }
        int bottom = Math.max(bars.bottom, cutout.bottom);
        int right = Math.max(bars.right, cutout.right);
        ViewGroup.LayoutParams lp = mBinding.statusBar.getLayoutParams();
        if (lp.height != spacerTop) {
            lp.height = spacerTop;
            mBinding.statusBar.setLayoutParams(lp);
        }
        applyPanelInsets(bottom, right);
        applyControlInsets(bars, cutout);
        if (syncHud != null) syncHud.setSafeInsets(isFullscreen() ? barsTop : 0, right);
    }

    private int getSystemStatusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /** 控制叠层内容避开系统栏与刘海；非全屏时视频已让出状态栏，不再重复叠加。 */
    private void applyControlInsets(Insets bars, Insets cutout) {
        boolean fullscreen = isFullscreen();
        int left = Math.max(bars.left, cutout.left);
        int right = Math.max(bars.right, cutout.right);
        int top = fullscreen ? Math.max(bars.top, cutout.top) : 0;
        int bottom = fullscreen ? Math.max(bars.bottom, cutout.bottom) : 0;
        View topBar = mBinding.control.top;
        int topPadLeft = ResUtil.dp2px(4) + left;
        int topPadRight = ResUtil.dp2px(4) + right;
        if (topBar.getPaddingLeft() != topPadLeft || topBar.getPaddingTop() != top || topBar.getPaddingRight() != topPadRight) {
            topBar.setPadding(topPadLeft, top, topPadRight, 0);
        }
        View bottomBar = mBinding.control.bottom;
        int bottomPadBottom = ResUtil.dp2px(8) + bottom;
        if (bottomBar.getPaddingLeft() != left || bottomBar.getPaddingRight() != right || bottomBar.getPaddingBottom() != bottomPadBottom) {
            bottomBar.setPadding(left, 0, right, bottomPadBottom);
        }
        applySideMargin(mBinding.control.left, left, true);
        applySideMargin(mBinding.control.right.getRoot(), right, false);
    }

    private void applySideMargin(View view, int inset, boolean start) {
        if (view == null) return;
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams params)) return;
        int margin = ResUtil.dp2px(4) + inset;
        if (start) {
            if (params.getMarginStart() == margin) return;
            params.setMarginStart(margin);
        } else {
            if (params.getMarginEnd() == margin) return;
            params.setMarginEnd(margin);
        }
        view.setLayoutParams(params);
    }

    private void applyTransportMode(boolean fullscreen) {
        mBinding.control.action.getRoot().setVisibility(fullscreen ? View.VISIBLE : View.GONE);
        mBinding.control.bottomRow.setVisibility(fullscreen ? View.VISIBLE : View.GONE);
        mBinding.control.moreButton.setVisibility(fullscreen ? View.VISIBLE : View.GONE);
        ControlOverlayAnimator.placeCenter(mBinding.control.getRoot(), mBinding.control.center, mBinding.control.centerSlot, fullscreen);
    }

    /** 非全屏视频高度较低时按比例缩小中部与两侧按钮，避免挤出画面。 */
    private float applyOverlayScale() {
        float scale = 1f;
        if (!isFullscreen()) {
            int height = mBinding.video.getHeight();
            if (height > 0) {
                scale = Math.max(0.8f, Math.min(1f, height / (float) ResUtil.dp2px(200)));
            }
        }
        mBinding.control.center.setScaleX(scale);
        mBinding.control.center.setScaleY(scale);
        mBinding.control.left.setScaleX(scale);
        mBinding.control.left.setScaleY(scale);
        View right = mBinding.control.right.getRoot();
        right.setScaleX(scale);
        right.setScaleY(scale);
        return scale;
    }

    /** 可滚动内容底部让出导航栏，顶部已由 statusBar 占位让出。 */
    private void applyPanelInsets(int bottom, int cutoutRight) {
        View panelContent = findViewById(R.id.panelContent);
        if (panelContent != null) {
            panelContent.setPadding(panelContent.getPaddingLeft(), ResUtil.dp2px(8), cutoutRight, ResUtil.dp2px(8) + bottom);
        }
        View infoContent = findViewById(R.id.infoContent);
        if (infoContent != null) {
            infoContent.setPadding(infoContent.getPaddingLeft(), infoContent.getPaddingTop(), infoContent.getPaddingRight(), ResUtil.dp2px(8) + bottom);
        }
        View infoPanel = findViewById(R.id.infoPanel);
        if (infoPanel != null) infoPanel.setPadding(0, 0, 0, bottom);
    }

    private void checkIme(boolean visible) {
        if (imeVisible == visible) return;
        imeVisible = visible;
        if (!visible && isVisible(mBinding.control.getRoot())) setR1Callback();
    }

    private boolean isTyping() {
        boolean known = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
        if (known && !imeVisible) return false;
        return mBinding.control.action.chatInput.hasFocus();
    }

    private void setRecyclerView() {
        mBinding.flag.setHasFixedSize(true);
        mBinding.flag.setItemAnimator(null);
        // 平板横屏线路较多，改为自动换行排列；手机仍保持单行横向滚动。
        if (isLand()) mBinding.flag.setLayoutManager(new FlexboxLayoutManager(this, FlexDirection.ROW));
        if (mBinding.flag.getLayoutManager() instanceof LinearLayoutManager) {
            mBinding.flag.addItemDecoration(new SpaceItemDecoration(8));
        }
        mBinding.flag.setAdapter(mFlagAdapter = new FlagAdapter(this));
        mBinding.quick.setAdapter(mQuickAdapter = new QuickAdapter(this));
        mBinding.episode.setItemAnimator(null);
        RecyclerView.LayoutManager episodeManager = mBinding.episode.getLayoutManager();
        if (episodeManager instanceof GridLayoutManager gridManager) {
            mEpisodeSpan = gridManager.getSpanCount();
            mEpisodeDecoration = new SpaceItemDecoration(mEpisodeSpan, 8);
            mBinding.episode.addItemDecoration(mEpisodeDecoration);
            if (mBinding.episode instanceof MaxHeightRecyclerView maxHeightRecycler) maxHeightRecycler.setMaxHeight(ResUtil.dp2px(188));
        } else {
            mBinding.episode.addItemDecoration(new SpaceItemDecoration(8));
        }
        mBinding.episode.setAdapter(mEpisodeAdapter = new EpisodeAdapter(this, ViewType.HORI));
        mBinding.quality.setHasFixedSize(true);
        mBinding.quality.setItemAnimator(null);
        mBinding.quality.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.quality.setAdapter(mQualityAdapter = new QualityAdapter(this));
        mBinding.metadata.genres.setHasFixedSize(true);
        mBinding.metadata.genres.setItemAnimator(null);
        mBinding.metadata.genres.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.metadata.genres.setAdapter(mGenreAdapter = new GenreAdapter());
        mBinding.metadata.castList.setHasFixedSize(true);
        mBinding.metadata.castList.setItemAnimator(null);
        RecyclerView.LayoutManager castManager = mBinding.metadata.castList.getLayoutManager();
        if (castManager instanceof GridLayoutManager) {
            mBinding.metadata.castList.addItemDecoration(new SpaceItemDecoration(((GridLayoutManager) castManager).getSpanCount(), 8));
        } else {
            mBinding.metadata.castList.addItemDecoration(new SpaceItemDecoration(8));
        }
        mBinding.metadata.castList.setAdapter(mCastAdapter = new CastAdapter());
        mBinding.metadata.comments.setHasFixedSize(true);
        mBinding.metadata.comments.setItemAnimator(null);
        mBinding.metadata.comments.setAdapter(mCommentAdapter = new CommentAdapter());
    }

    private void setVideoView() {
        mBinding.video.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            mPiP.update(this, view);
            if (isVisible(mBinding.control.getRoot())) applyOverlayScale();
        });
    }

    private void setVideoView(boolean expanded) {
        if (mAnimator.isRunning()) mAnimator.cancel();
        if (expanded) {
            mBinding.video.setLayoutParams(new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        } else {
            mBinding.video.setLayoutParams(mFrameParams);
            if (isNativePlaybackCurrent()) changeHeight(player().getPlayer().getVideoSize());
        }
    }

    private void setAnimator() {
        mAnimator = new ValueAnimator();
        mAnimator.setInterpolator(new DecelerateInterpolator());
        mAnimator.addUpdateListener(animation -> {
            if (isLand() || isFullscreen() || isInPictureInPictureMode()) return;
            mFrameParams.height = (int) animation.getAnimatedValue();
            mBinding.video.setLayoutParams(mFrameParams);
        });
    }

    private void setPlaybackMode() {
        if (isWebPlaybackActive()) return;
        PlaybackAction.setPlaybackMode(player(), mBinding.control.action.actionPlayer);
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(VideoViewModel.class);
        mVod = mViewModel.createPlaybackController(this);
        observeWhenServiceReady(mViewModel.getDetail(), this::onDetailObserved);
        observeWhenServiceReady(mViewModel.getSearch(), this::onSearchObserved);
        observeWhenServiceReady(mViewModel.getPreload(), this::onPreloadObserved);
        observeWhenServiceReady(mViewModel.getPlayback(), this::onPlaybackObserved);
    }

    private void onDetailObserved(VodDetailResult result) {
        ExternalPlayback.applyTitle(result.result(), getIntent());
        mVod.onDetailResult(result);
    }

    private void onPlaybackObserved(PlaybackResult<VodPlayRequest> result) {
        mVod.onPlaybackResult(result);
    }

    private void onPreloadObserved(PlaybackResult<VodPlayRequest> result) {
        mVod.onPreloadResult(result);
    }

    private void onSearchObserved(Result result) {
        mVod.onSearchResult(result);
    }

    @Override
    public String getVodKey() {
        return getKey();
    }

    @Override
    public String getVodId() {
        return getId();
    }

    @Override
    public void setVodId(String id) {
        String oldKey = getHistoryKey();
        boolean owned = isPlaybackCurrent();
        getIntent().putExtra("id", id);
        if (owned) player().updateKey(oldKey, getHistoryKey());
    }

    @Override
    public String getVodName() {
        return getName();
    }

    @Override
    public String getVodPic() {
        return getPic();
    }

    @Override
    public String getVodMark() {
        return getMark();
    }

    @Override
    public String getVodPlayId() {
        return Objects.toString(getIntent().getStringExtra("playId"), "");
    }

    @Override
    public void clearVodPlayId() {
        getIntent().removeExtra("playId");
    }

    @Override
    public boolean isSiteChangeable() {
        return getSite().isChangeable();
    }

    @Override
    public boolean isHostFinishing() {
        return isFinishing() || isDestroyed();
    }

    @Override
    public boolean isPlayerEmpty() {
        return !isWebPlaybackActive() && player().isEmpty();
    }

    @Override
    public boolean hasPlaybackSession() {
        return hasActivePlaybackSession();
    }

    @Override
    public boolean isLivePlayback() {
        return service() != null && isOwner() && player().isLive();
    }

    @Override
    public boolean canTrackPlaybackProgress() {
        return isWebPlaybackActive() ? canTrackActivePlaybackProgress() : isPlaybackCurrent() && player().isVod() && !isIsoNavigationPlayback();
    }

    @Override
    public boolean isIsoNavigationPlayback() {
        return super.isIsoNavigationPlayback();
    }

    @Override
    public boolean canPreloadNext() {
        return isNativePlaybackCurrent() && !ExternalPlayback.returnsResult(getIntent()) && player().canPreloadNext();
    }

    @Override
    public boolean usesResolvedEpisodeTransition() {
        return player().getEngine() == PlayerSetting.ENGINE_MPV;
    }

    @Override
    public boolean isPlayerPlaying() {
        return isPlaybackCurrent() && !isWebPlaybackActive() && player().isPlaying();
    }

    @Override
    public long getPlayerPosition() {
        return getActivePlaybackPosition();
    }

    @Override
    public long getPlayerDuration() {
        return getActivePlaybackDuration();
    }

    @Override
    public void usePushId(String id) {
        getIntent().putExtra("key", SiteApi.PUSH).putExtra("id", id);
    }

    @Override
    public void onPlaybackRequested() {
        showProgress();
    }

    @Override
    public void prepareSource(Vod item) {
        ExternalPlayback.clearOptions(getIntent());
        getIntent().putExtra("key", item.getSiteKey());
        getIntent().putExtra("id", item.getId());
        getIntent().putExtra("playId", item.getPlayId());
        if (!item.getPlayId().isEmpty()) getIntent().removeExtra("mark");
        mBinding.swipeLayout.setRefreshing(true);
        mBinding.swipeLayout.setEnabled(false);
        putPic(getIntent(), item.getPic());
        mBinding.scroll.scrollTo(0, 0);
        invalidateMetadata();
        mClock.setCallback(null);
        updateNavigationKey();
        player().reset();
        player().stop();
        checkControl();
    }

    @Override
    public void stopPlaybackForRefresh() {
        stopVideoPlayback(false);
    }

    @Override
    public void stopPlaybackForEpisodeTransition() {
        stopVideoPlayback(true);
    }

    private void stopVideoPlayback(boolean episodeTransition) {
        mInput.cancelSeek();
        if (!isBindingOwner()) return;
        stopPlaybackForRefresh(episodeTransition);
        mClock.setCallback(null);
        checkControl();
    }

    private void stopBackgroundAudio() {
        if (!isAudioOnly()) return;
        if (isBindingOwner()) stopPlaybackForRefresh();
        setAudioOnly(false);
    }

    @Override
    public void resetPlaybackForError(String msg, boolean resetTracks) {
        mBinding.swipeLayout.setEnabled(true);
        mClock.setCallback(null);
        PlaybackReset.afterError(player(), resetTracks);
        showError(msg);
    }

    @Override
    public void replay(long position) {
        if (replayWebPlayback(position)) return;
        player().replay(position);
    }

    @Override
    public void seekPlayback(long position) {
        long current = getPlayerPosition();
        if (current >= 0) seekTo(position - current);
    }

    @Override
    protected long endingDurationMs() {
        return mHistory == null ? 0 : mHistory.getEnding();
    }

    @Override
    protected Float initialPlaybackSpeed() {
        return mHistory == null ? null : mHistory.getSpeed();
    }

    @Override
    public void setPlaybackEnding(long endingMs) {
        if (!isWebPlaybackActive() && isPlaybackCurrent()) player().setEnding(endingMs);
    }

    @Override
    public boolean isPlaybackEndingManaged() {
        return !isWebPlaybackActive() && isPlaybackCurrent() && player().isEndingManaged();
    }

    @Override
    public void startPlayback(Result result, boolean useParse, long startPositionMs, MediaMetadata metadata) {
        ExternalPlayback.apply(result, getIntent());
        startPositionMs = ExternalPlayback.takePosition(getIntent(), startPositionMs);
        if (getSite().getDanmaku() == 0) result.getDanmaku().clear();
        if (startWebPlayback(mBinding.video, result, metadata)) return;
        startPlayer(getHistoryKey(), result, useParse, getSite().getTimeout(), startPositionMs, metadata);
        searchDanmaku(result, metadata);
        SyncPlayManager.get().onLocalMediaChanged(syncEpisodeHandler.getCurrentItem());
    }

    @Override
    public boolean preloadPlayback(Result result, long startPositionMs, MediaMetadata metadata, VodPlayRequest request) {
        return !isWebPlayback(result) && player().preload(PlaySpec.from(result, getHistoryKey(), metadata).setEnding(endingDurationMs()), startPositionMs, request);
    }

    @Override
    public boolean updatePreloadedStartPosition(VodPlayRequest request, long positionMs) {
        return isBindingOwner() && player().updatePreloadedStartPosition(request, positionMs);
    }

    @Override
    public boolean seekToPreloaded(VodPlayRequest request) {
        return isBindingOwner() && player().seekToPreloaded(request);
    }

    @Override
    public void clearPreload() {
        if (service() != null && isOwner() && isBindingOwner()) player().clearPreload();
    }

    @Override
    public void renderDetail(Vod item, History history) {
        detailSettled = true;
        restoreDetailRequested = false;
        mHistory = history;
        mBinding.swipeLayout.setRefreshing(false);
        mBinding.progressLayout.showContent();
        renderFallbackName(item.getName());
        App.removeCallbacks(mR4);
        renderArtwork(item.getPic());
        checkKeepImg();
        playbackDescription = "";
        mCurrentVod = item;
        mCurrentMetadata = null;
        mCommentsExpanded = false;
        mMetadataScrapeShown = false;
        metadataFinalized = false;
        stillsKey = "";
        MediaIdentity.of(item).prepare();
        renderDetailContent(item, null);
        startMetadataLoad(item);
        updateKeep();
    }

    @Override
    public void renderVodUpdate(Vod item) {
        if (!item.getId().isEmpty()) updateNavigationKey();
        renderVodMetadata(item.getName(), item.getPic());
        boolean same = isSameVod(mCurrentVod, item);
        if (!same) {
            mCurrentMetadata = null;
            mCommentsExpanded = false;
            mMetadataScrapeShown = false;
            playbackDescription = "";
            stillsKey = "";
        }
        mCurrentVod = item;
        MediaIdentity.of(item).prepare();
        renderDetailContent(item, mCurrentMetadata);
        if (mCurrentMetadata == null) {
            startMetadataLoad(item);
        } else {
            resetMetadataRequestState();
            updateMetadataStatus();
            loadMetadata(item);
        }
    }

    private void renderVodMetadata(String name, String pic) {
        if (name.isEmpty() && pic.isEmpty()) return;
        if (!name.isEmpty()) renderFallbackName(name);
        if (!pic.isEmpty()) renderArtwork(pic);
        updateKeep();
    }

    @Override
    public void renderEmptyDetail() {
        showEmpty();
    }

    @Override
    public void renderFallbackName(String name) {
        getIntent().putExtra("name", name);
        renderTitle(name, "", "");
    }

    /** 标题始终优先显示爬虫名，不因资料补全覆盖；原名对照缺失时回落资料标题，重复则不显示。 */
    private void renderTitle(@Nullable String siteTitle, @Nullable String metadataTitle, @Nullable String originalTitle) {
        String primary = siteTitle == null ? "" : siteTitle.trim();
        String meta = metadataTitle == null ? "" : metadataTitle.trim();
        String original = originalTitle == null ? "" : originalTitle.trim();
        if (primary.isEmpty()) primary = meta;
        if (original.isEmpty() && !meta.equalsIgnoreCase(primary)) original = meta;
        mPrimaryTitle = primary;
        mBinding.name.setText(primary);
        boolean showOriginal = !original.isEmpty() && !original.equalsIgnoreCase(primary) && mBinding.originalName != null;
        if (mBinding.originalName == null) return;
        mBinding.originalName.setText(showOriginal ? original : "");
        mBinding.originalName.setVisibility(showOriginal ? View.VISIBLE : View.GONE);
    }

    @Override
    public void renderFlags(List<Flag> items) {
        boolean visible = !items.isEmpty();
        mBinding.flagSection.setVisibility(visible ? View.VISIBLE : View.GONE);
        mBinding.flag.setVisibility(visible ? View.VISIBLE : View.GONE);
        mFlagAdapter.addAll(items);
    }

    @Override
    public void renderEpisodes(List<Episode> items) {
        syncSwitching = false;
        applyEpisodeInfo(items, mCurrentMetadata);
        setEpisodeAdapter(items);
        selectPendingEpisode(items);
        SyncPlayManager.get().flushPendingRemote();
    }

    private void selectPendingEpisode(List<Episode> items) {
        String name = pendingEpisode;
        if (name == null) return;
        Site site = getSite();
        if (site == null || !site.getKey().equals(pendingSite)) return;
        int index = pendingIndex;
        pendingEpisode = null;
        pendingSite = null;
        pendingIndex = -1;
        App.post(() -> {
            if (mVod != null && !mVod.selectEpisode(name, index)) Notify.show(ResUtil.getString(R.string.sync_play_switch_fail, name));
        });
    }

    @Override
    public void renderFlagSelection(Flag item) {
        notifyItemChanged(mBinding.flag, mFlagAdapter);
        scrollToPosition(mBinding.flag, mFlagAdapter.getPosition());
    }

    @Override
    public void renderEpisodeSelection(Episode item) {
        syncEpisode = item;
        notifyItemChanged(mBinding.episode, mEpisodeAdapter);
        scrollToPosition(mBinding.episode, mEpisodeAdapter.getPosition());
    }

    @Override
    public void renderReverseEpisodes(List<Episode> items, boolean scroll) {
        applyEpisodeInfo(items, mCurrentMetadata);
        setEpisodeAdapter(items);
        if (scroll) scrollToPosition(mBinding.episode, mEpisodeAdapter.getPosition());
    }

    @Override
    public void renderQuality(Result result, boolean visible) {
        mBinding.swipeLayout.setRefreshing(false);
        mQualityAdapter.addAll(result);
        setQualityVisible(visible);
        setTrackVisible();
    }

    @Nullable
    public VodPlaybackController getVodPlaybackController() {
        return mVod;
    }

    @Override
    public void renderQualityVisible(boolean visible) {
        setQualityVisible(visible);
    }

    @Override
    public void renderSources(List<Vod> items) {
        mQuickAdapter.addAll(items);
        boolean visible = !mQuickAdapter.isEmpty();
        mBinding.quickSection.setVisibility(visible ? View.VISIBLE : View.GONE);
        mBinding.quick.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override
    public void renderHistory(History history) {
        mHistory = history;
        mBinding.control.action.opening.setText(openingText(history.getOpening()));
        mBinding.control.action.ending.setText(endingText(history.getEnding()));
        setScale(getScale());
    }

    @Override
    public void renderUseParse(boolean useParse) {
        setUseParse(useParse);
        mBinding.control.action.parse.setVisibility(isUseParse() ? View.VISIBLE : View.GONE);
    }

    @Override
    public void renderArtwork(String url) {
        String value = url == null ? "" : url;
        if (!value.isEmpty() && Objects.equals(value, artworkUrl)) return;
        artworkUrl = value;
        ImgUtil.load(this, value, mArtworkTarget);
    }

    @Override
    public void renderDescription(String desc) {
        playbackDescription = desc == null ? "" : desc;
        if (mCurrentVod != null) renderContent(mCurrentVod, mCurrentMetadata);
        else setText(mBinding.content, 0, playbackDescription);
    }

    @Override
    public void renderPlaybackMetadata(MediaMetadata metadata) {
        if (isPlaybackCurrent()) player().setMetadata(metadata);
        mBinding.control.title.setText(MediaItemFactory.getDisplayTitle(metadata));
        mBinding.control.title.setSelected(true);
        mBinding.control.subtitle.setText(metadata.subtitle);
        mBinding.control.subtitle.setVisibility(TextUtils.isEmpty(metadata.subtitle) ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onDetailFallbackScheduled() {
        App.post(mR4, 10000);
    }

    @Override
    public void onDetailFallbackCancelled() {
        App.removeCallbacks(mR4);
    }

    @Override
    public void onSearchStarted(String keyword) {
        mQuickAdapter.clear();
    }

    @Override
    public void onSearchResult() {
        App.removeCallbacks(mR4);
    }

    @Override
    public void showDetailMessage(String msg) {
        Notify.show(msg);
    }

    @Override
    public void showSwitchLine(Flag flag) {
        Notify.show(getString(R.string.play_switch_flag, flag.getFlag()));
    }

    @Override
    public void showSwitchSource(Vod item) {
        Notify.show(getString(R.string.play_switch_site, item.getSiteName()));
    }

    @Override
    public void showNoNext(boolean reversed) {
        Notify.show(reversed ? R.string.error_play_prev : R.string.error_play_next);
    }

    @Override
    public void showNoPrev(boolean reversed) {
        Notify.show(reversed ? R.string.error_play_next : R.string.error_play_prev);
    }

    @Override
    public void finishVod() {
        if (syncSwitching && SystemClock.elapsedRealtime() - syncSwitchAt < 15000) {
            syncSwitching = false;
            Notify.show(ResUtil.getString(R.string.sync_play_switch_fail, syncSwitchName == null ? "" : syncSwitchName));
            return;
        }
        finish();
    }

    private void checkId() {
        mVod.checkId();
    }

    private void checkLand() {
        if (isPort() && isWindowLandscape()) enterFullscreen();
    }

    private void showEmpty() {
        detailSettled = true;
        restoreDetailRequested = false;
        showError(getString(R.string.error_detail));
        mBinding.swipeLayout.setEnabled(true);
        mBinding.progressLayout.showEmpty();
    }

    private void loadMetadata(Vod item) {
        if (item == null) return;
        final int token = ++metadataRequestToken;
        final Vod target = item;
        MediaMetadataService.get().load(item, metadataCallback(token, target), mMetadataTag);
    }

    private MediaMetadataService.Callback metadataCallback(int token, Vod target) {
        return new MediaMetadataService.Callback() {
            @Override
            public void onResult(@Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
                if (token != metadataRequestToken || isFinishing() || isDestroyed()) return;
                if (mCurrentVod != target) return;
                applyMetadataResult(target, metadata);
            }

            @Override
            public void onSupplementing() {
                if (token != metadataRequestToken || isFinishing() || isDestroyed()) return;
                if (mCurrentVod != target) return;
                metadataSupplementing = true;
                updateMetadataStatus();
            }

            @Override
            public void onSupplementFinished() {
                if (token != metadataRequestToken || isFinishing() || isDestroyed()) return;
                if (mCurrentVod != target) return;
                metadataSupplementing = false;
                updateMetadataStatus();
            }

            @Override
            public void onFailed(List<String> sources) {
                if (token != metadataRequestToken || isFinishing() || isDestroyed()) return;
                if (mCurrentVod != target) return;
                // 失败只更新状态与重试入口，已展示的资料保持不变
                metadataLoading = false;
                metadataNotFound = false;
                metadataFailed = true;
                metadataFailedText = failedStatusText(sources);
                updateMetadataStatus();
            }

            @Override
            public void onComplete() {
                if (token != metadataRequestToken || isFinishing() || isDestroyed()) return;
                if (mCurrentVod != target) return;
                metadataFinalized = true;
                renderDetailContent(target, mCurrentMetadata);
                updateMetadataStatus();
            }
        };
    }

    /** 失败来源非空时列出具体来源，否则只提示补全失败。 */
    private CharSequence failedStatusText(@Nullable List<String> sources) {
        if (sources == null || sources.isEmpty()) return getText(R.string.metadata_status_retry_failed);
        return getString(R.string.metadata_status_failed_sources, TextUtils.join(getString(R.string.metadata_list_separator), sources));
    }

    /** 首次进入详情时展示加载提示；百科关闭时不提示。 */
    private void startMetadataLoad(Vod item) {
        if (!MediaMetadataSetting.isEnrichEnabled()) {
            resetMetadataRequestState();
            updateMetadataStatus();
            loadMetadata(item);
            return;
        }
        beginMetadataRequest(R.string.metadata_status_loading);
        loadMetadata(item);
    }

    private void beginMetadataRequest(int loadingText) {
        metadataLoading = true;
        metadataLoadingText = loadingText;
        metadataSupplementing = false;
        metadataNotFound = false;
        metadataFailed = false;
        metadataFinalized = false;
        metadataFailedText = "";
        cancelStillsLoading();
        updateMetadataStatus();
    }

    private void resetMetadataRequestState() {
        metadataLoading = false;
        metadataLoadingText = 0;
        metadataSupplementing = false;
        metadataNotFound = false;
        metadataFailed = false;
        metadataFailedText = "";
        cancelStillsLoading();
    }

    /** 按集号把资料源的分集剧照与标题写入爬虫集对象，匹配不到保持原文字按钮。 */
    private void applyEpisodeInfo(List<Episode> items, @Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        if (items == null || items.isEmpty()) return;
        java.util.Map<Integer, com.fongmi.android.tv.metadata.EpisodeInfo> map = new java.util.HashMap<>();
        if (metadata != null) {
            for (com.fongmi.android.tv.metadata.EpisodeInfo info : metadata.getEpisodes()) {
                if (info.getNumber() > 0) map.putIfAbsent(info.getNumber(), info);
            }
        }
        for (Episode item : items) {
            com.fongmi.android.tv.metadata.EpisodeInfo info = item.getNumber() > 0 ? map.get(item.getNumber()) : null;
            item.setStill(info == null ? null : info.getStillUrl());
            item.setTitle(info == null ? null : info.getTitle());
        }
    }

    private void applyMetadataResult(Vod target, @Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        metadataLoading = false;
        metadataNotFound = metadata == null && MediaMetadataSetting.isEnrichEnabled();
        mCurrentMetadata = metadata;
        renderDetailContent(target, metadata);
        if (mEpisodeAdapter != null && !mEpisodeAdapter.isEmpty()) {
            List<Episode> items = mEpisodeAdapter.getItems();
            applyEpisodeInfo(items, metadata);
            mEpisodeAdapter.notifyItemRangeChanged(0, items.size());
            mBinding.episode.requestLayout();
        }
        if (metadata != null) prefetchEpisodeStills(metadata);
        else cancelStillsLoading();
        if (metadata == null && MediaMetadataSetting.isEnrichEnabled()) {
            // 自动匹配不到时弹一次刮削面板，避免用户只能反复刷新猜结果
            if (!mMetadataScrapeShown) {
                mMetadataScrapeShown = true;
                showMetadataScrape();
            }
        }
        updateMetadataStatus();
    }

    private void prefetchEpisodeStills(com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        List<String> urls = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (com.fongmi.android.tv.metadata.EpisodeInfo info : metadata.getEpisodes()) {
            String still = info.getStillUrl();
            if (still == null || still.isEmpty() || !seen.add(still)) continue;
            urls.add(still);
            if (urls.size() >= 6) break;
        }
        if (urls.isEmpty()) {
            if (metadataStillsLoading) cancelStillsLoading();
            return;
        }
        String key = TextUtils.join("|", urls);
        if (key.equals(stillsKey)) return;
        stillsKey = key;
        final int batch = ++stillsBatch;
        stillsPending = urls.size();
        metadataStillsLoading = true;
        App.post(mStillsWatchdog, STILLS_WATCHDOG_MS);
        updateMetadataStatus();
        for (String url : urls) ImgUtil.prefetch(url, () -> onStillPrefetched(batch));
    }

    private void onStillPrefetched(int batch) {
        if (batch != stillsBatch || !metadataStillsLoading) return;
        if (--stillsPending > 0) return;
        stillsPending = 0;
        metadataStillsLoading = false;
        App.removeCallbacks(mStillsWatchdog);
        updateMetadataStatus();
    }

    private void cancelStillsLoading() {
        stillsBatch++;
        stillsPending = 0;
        metadataStillsLoading = false;
        stillsKey = "";
        App.removeCallbacks(mStillsWatchdog);
    }

    private void showMetadataScrape() {
        if (mCurrentVod == null || !MediaMetadataSetting.isEnrichEnabled()) return;
        mMetadataScrapeShown = true;
        MetadataScrapeDialog.create().vod(mCurrentVod).show(this);
    }

    private boolean acceptScrapeEvent(@Nullable Vod vod) {
        return vod != null && mCurrentVod != null && isSameVod(vod, mCurrentVod) && !isFinishing() && !isDestroyed();
    }

    @Override
    public void onScrapeStarted(@Nullable Vod vod) {
        if (!acceptScrapeEvent(vod) || !MediaMetadataSetting.isEnrichEnabled()) return;
        metadataRequestToken++;
        beginMetadataRequest(R.string.metadata_status_loading);
    }

    @Override
    public void onScrapeResult(@Nullable Vod vod, @NonNull com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        if (!acceptScrapeEvent(vod)) return;
        applyMetadataResult(vod, metadata);
    }

    @Override
    public void onScrapeSupplementing(@Nullable Vod vod, boolean supplementing) {
        if (!acceptScrapeEvent(vod)) return;
        metadataSupplementing = supplementing;
        updateMetadataStatus();
    }

    @Override
    public void onScrapeFailed(@Nullable Vod vod, @Nullable List<String> sources) {
        if (!acceptScrapeEvent(vod)) return;
        metadataLoading = false;
        metadataSupplementing = false;
        metadataNotFound = false;
        metadataFailed = true;
        metadataFailedText = failedStatusText(sources);
        updateMetadataStatus();
    }

    @Override
    public void onScrapeCompleted(@Nullable Vod vod) {
        if (!acceptScrapeEvent(vod)) return;
        metadataLoading = false;
        metadataSupplementing = false;
        metadataFinalized = true;
        renderDetailContent(vod, mCurrentMetadata);
        updateMetadataStatus();
    }

    @Override
    public void openSubtitleSettings() {
        SubtitleSettingDialog.create().show(this);
    }

    @Override
    public boolean supportsSubtitleSettings() {
        return true;
    }

    private void onMetadataStatusClick() {
        if (!mBinding.metadata.statusRow.isClickable()) return;
        if (metadataUncertain) {
            showMetadataScrape();
            return;
        }
        refreshMetadata();
    }

    /** 手动刷新百科：按钮、长按资料区或点击重试提示均走此入口。 */
    private void refreshMetadata() {
        if (mCurrentVod == null || !MediaMetadataSetting.isEnrichEnabled()) return;
        if (mBinding.metadata.statusRow.getVisibility() == View.VISIBLE && mBinding.metadata.statusProgress.getVisibility() == View.VISIBLE) return;
        final int token = ++metadataRequestToken;
        final Vod target = mCurrentVod;
        mMetadataScrapeShown = false;
        beginMetadataRequest(R.string.metadata_status_refreshing);
        MediaMetadataService.get().refresh(target, metadataCallback(token, target), mMetadataTag);
    }

    private void updateMetadataStatus() {
        metadataUncertain = false;
        if (metadataLoading) {
            showMetadataStatus(loadingStatusText(), true, false);
            return;
        }
        if (metadataSupplementing) {
            showMetadataStatus(getText(R.string.metadata_status_supplementing), true, false);
            return;
        }
        if (metadataStillsLoading) {
            showMetadataStatus(getText(R.string.metadata_status_stills_loading), true, false);
            return;
        }
        if (metadataNotFound) {
            showMetadataStatus(getText(R.string.metadata_status_not_found_retry), false, true);
            return;
        }
        if (metadataFailed) {
            showMetadataStatus(metadataFailedText, false, true);
            return;
        }
        if (mCurrentMetadata != null && mCurrentMetadata.getMatchConfidence() == MatchConfidence.MEDIUM) {
            metadataUncertain = true;
            showMetadataStatus(getText(R.string.metadata_match_uncertain), false, true);
            return;
        }
        showMetadataStatus(null, false, false);
    }

    /** 加载文案固定为资源字符串，旧指定源重试的来源名分支已随入口移除。 */
    private CharSequence loadingStatusText() {
        if (metadataLoadingText == 0) return "";
        return getText(metadataLoadingText);
    }

    private void showMetadataStatus(@Nullable CharSequence text, boolean loading, boolean clickable) {
        if (text == null && !loading) {
            mBinding.metadata.statusRow.setVisibility(View.GONE);
            mBinding.metadata.statusRow.setClickable(false);
            // 进度圈必须一并隐藏，否则 refreshMetadata 的 guard 会一直拦掉刷新点击
            mBinding.metadata.statusProgress.setVisibility(View.GONE);
            return;
        }
        mBinding.metadata.statusRow.setVisibility(View.VISIBLE);
        mBinding.metadata.statusProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        mBinding.metadata.statusText.setText(text);
        mBinding.metadata.statusRow.setClickable(clickable);
    }

    private void invalidateMetadata() {
        metadataRequestToken++;
        resetMetadataRequestState();
        updateMetadataStatus();
    }

    private static boolean isSameVod(Vod first, Vod second) {
        if (first == null || second == null) return first == second;
        return Objects.equals(vodIdentity(first), vodIdentity(second));
    }

    private static String vodIdentity(Vod item) {
        return item.getSiteKey() + "|" + item.getId() + "|" + item.getName();
    }

    private void renderDetailContent(Vod item, @Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        if (item == null) return;
        boolean override = MediaMetadataSetting.isOverride();
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        int placeholderColor = placeholderColor();
        renderTitle(item.getName(), metadata == null ? "" : metadata.getTitle(), metadata == null ? "" : metadata.getOriginalTitle());
        String siteName = getSite() == null ? "" : getSite().getName();
        setText(mBinding.site, R.string.detail_site, siteName);
        setText(mBinding.remark, 0, item.getRemarks());
        setOther(mBinding.other, item, metadata, override);
        setDetailField(mBinding.metadata.director, R.string.detail_director, pick(item.getDirector(), join(metadata == null ? null : metadata.getDirectors()), override), enrich, placeholderColor);
        setDetailField(mBinding.metadata.writers, R.string.detail_writers, join(metadata == null ? null : metadata.getWriters()), enrich, placeholderColor);
        setDetailField(mBinding.metadata.companies, R.string.detail_companies, join(metadata == null ? null : metadata.getProductionCompanies()), enrich, placeholderColor);
        // 站点演员字段可能是纯年份垃圾值，回退前先清洗
        String siteActor = sanitizeActor(item.getActor());
        boolean useCast = metadata != null && !metadata.getCast().isEmpty() && (override || TextUtils.isEmpty(siteActor));
        boolean loading = enrich && !metadataFinalized;
        if (mCastAdapter != null) {
            mBinding.metadata.castSkeleton.setVisibility(View.GONE);
            if (useCast) {
                mBinding.metadata.actor.setText("");
                mBinding.metadata.actor.setVisibility(View.GONE);
                List<CastMember> castItems = metadata.getCast();
                RecyclerView.LayoutManager castManager = mBinding.metadata.castList.getLayoutManager();
                if (castManager instanceof GridLayoutManager) {
                    int max = ((GridLayoutManager) castManager).getSpanCount() * 2;
                    if (castItems.size() > max) castItems = castItems.subList(0, max);
                }
                mCastAdapter.addAll(castItems);
                mBinding.metadata.castList.setVisibility(View.VISIBLE);
                mBinding.metadata.castEmpty.setVisibility(View.GONE);
                mBinding.metadata.castSection.setVisibility(View.VISIBLE);
            } else if (loading) {
                mBinding.metadata.actor.setText("");
                mBinding.metadata.actor.setVisibility(View.GONE);
                mCastAdapter.addAll(null);
                mBinding.metadata.castList.setVisibility(View.GONE);
                mBinding.metadata.castEmpty.setVisibility(View.GONE);
                mBinding.metadata.castSkeleton.setVisibility(View.VISIBLE);
                mBinding.metadata.castSection.setVisibility(View.VISIBLE);
            } else if (!siteActor.isEmpty()) {
                mBinding.metadata.castSection.setVisibility(View.GONE);
                mBinding.metadata.castEmpty.setVisibility(View.GONE);
                mBinding.metadata.castList.setVisibility(View.VISIBLE);
                mCastAdapter.addAll(null);
                setText(mBinding.metadata.actor, R.string.detail_actor, siteActor);
            } else if (enrich) {
                // 补全开启时保留演员区并展示空占位，避免元数据到达前后布局跳动
                mBinding.metadata.actor.setText("");
                mBinding.metadata.actor.setVisibility(View.GONE);
                mCastAdapter.addAll(null);
                mBinding.metadata.castList.setVisibility(View.GONE);
                mBinding.metadata.castEmpty.setVisibility(View.VISIBLE);
                mBinding.metadata.castSection.setVisibility(View.VISIBLE);
            } else {
                mBinding.metadata.castSection.setVisibility(View.GONE);
                mBinding.metadata.castEmpty.setVisibility(View.GONE);
                mBinding.metadata.castList.setVisibility(View.VISIBLE);
                mCastAdapter.addAll(null);
                setText(mBinding.metadata.actor, R.string.detail_actor, "");
            }
        }
        List<String> genres = metadata == null ? null : metadata.getGenres();
        if (mGenreAdapter != null) {
            mGenreAdapter.addAll(genres);
            boolean hasGenres = !mGenreAdapter.isEmpty();
            mBinding.metadata.genres.setVisibility(hasGenres ? View.VISIBLE : View.GONE);
            mBinding.metadata.genresEmpty.setVisibility(!hasGenres && enrich ? View.VISIBLE : View.GONE);
        }
        renderRating(metadata);
        renderComments(metadata);
        updateMetadataFields();
        String attribution = metadata == null ? "" : metadata.getAttribution();
        boolean showAttribution = !TextUtils.isEmpty(attribution);
        mBinding.metadata.attribution.setText(attribution);
        mBinding.metadata.attribution.setVisibility(showAttribution ? View.VISIBLE : View.GONE);
        // 补全关闭时刮削与刷新均不生效，隐藏两个操作，仅保留仍需要的署名
        mBinding.metadata.select.setVisibility(enrich ? View.VISIBLE : View.GONE);
        mBinding.metadata.refresh.setVisibility(enrich ? View.VISIBLE : View.GONE);
        mBinding.metadata.footerRow.setVisibility(metadata != null && (enrich || showAttribution) ? View.VISIBLE : View.GONE);
        String poster = metadata == null || metadata.getPosterUrl() == null ? "" : metadata.getPosterUrl();
        poster = pick(item.getPic(), poster, override);
        if (poster.isEmpty() && metadata != null && metadata.getBackdropUrl() != null) poster = metadata.getBackdropUrl();
        if (!poster.isEmpty()) renderArtwork(poster);
        renderContent(item, metadata);
        updateSkeletonAnimation();
    }

    private void renderRating(@Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        Double rating = metadata == null ? null : metadata.getRating();
        int placeholderColor = placeholderColor();
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        if (rating == null) {
            mBinding.metadata.ratingCard.setVisibility(View.GONE);
            if (enrich && !metadataFinalized) {
                mBinding.metadata.ratingSkeleton.setVisibility(View.VISIBLE);
                updateMetadataHead();
                return;
            }
            mBinding.metadata.ratingSkeleton.setVisibility(View.GONE);
            if (!enrich) {
                updateMetadataHead();
                return;
            }
            mBinding.metadata.ratingValue.setText("—");
            mBinding.metadata.ratingValue.setTextColor(placeholderColor);
            mBinding.metadata.ratingSource.setText(R.string.metadata_no_rating);
            mBinding.metadata.ratingSource.setTextColor(placeholderColor);
            mBinding.metadata.ratingSource.setVisibility(View.VISIBLE);
            mBinding.metadata.ratingCard.setVisibility(View.VISIBLE);
            updateMetadataHead();
            return;
        }
        mBinding.metadata.ratingSkeleton.setVisibility(View.GONE);
        mBinding.metadata.ratingValue.setText(String.format(Locale.US, "%.1f", rating));
        mBinding.metadata.ratingValue.setTextColor(Color.WHITE);
        String source = metadata.getRatingSource();
        if (TextUtils.isEmpty(source)) source = metadata.getProvider();
        if (metadata.getRatingCount() > 0) {
            String count = getString(R.string.detail_rating_count, java.text.NumberFormat.getIntegerInstance().format(metadata.getRatingCount()));
            source = TextUtils.isEmpty(source) ? count : source + " · " + count;
        }
        mBinding.metadata.ratingSource.setText(source);
        mBinding.metadata.ratingSource.setTextColor(ContextCompat.getColor(this, R.color.white_90));
        mBinding.metadata.ratingSource.setVisibility(TextUtils.isEmpty(source) ? View.GONE : View.VISIBLE);
        mBinding.metadata.ratingCard.setVisibility(View.VISIBLE);
        updateMetadataHead();
    }

    /** 短评默认只显示前几条；加载中显示闪动占位卡片，加载结束无数据则隐藏短评分区。 */
    private void renderComments(@Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        if (mCommentAdapter == null) return;
        List<MediaComment> comments = metadata == null ? null : metadata.getComments();
        mCommentAdapter.addAll(comments);
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        boolean hasComments = !mCommentAdapter.isEmpty();
        boolean loading = enrich && !metadataFinalized;
        if (hasComments) {
            mBinding.metadata.commentsSection.setVisibility(View.VISIBLE);
            mBinding.metadata.comments.setVisibility(View.VISIBLE);
            mBinding.metadata.commentsSkeleton.setVisibility(View.GONE);
            mBinding.metadata.commentsEmpty.setVisibility(View.GONE);
            boolean collapsible = mCommentAdapter.total() > COMMENT_PREVIEW;
            if (!collapsible) mCommentsExpanded = false;
            mCommentAdapter.setLimit(mCommentsExpanded ? 0 : COMMENT_PREVIEW);
            mBinding.metadata.commentsToggle.setVisibility(collapsible ? View.VISIBLE : View.GONE);
            mBinding.metadata.commentsToggle.setText(mCommentsExpanded ? R.string.detail_comments_collapse : R.string.detail_comments_expand);
            return;
        }
        mBinding.metadata.comments.setVisibility(View.GONE);
        mBinding.metadata.commentsToggle.setVisibility(View.GONE);
        mBinding.metadata.commentsSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        mBinding.metadata.commentsEmpty.setVisibility(!loading && enrich ? View.VISIBLE : View.GONE);
        mBinding.metadata.commentsSection.setVisibility(loading || enrich ? View.VISIBLE : View.GONE);
    }

    /** 评分卡与类型标签共处一行，整行随两者（含占位）可见性切换。 */
    private void updateMetadataHead() {
        boolean rating = mBinding.metadata.ratingCard.getVisibility() == View.VISIBLE
                || mBinding.metadata.ratingSkeleton.getVisibility() == View.VISIBLE;
        boolean genres = mBinding.metadata.genres.getVisibility() == View.VISIBLE
                || mBinding.metadata.genresEmpty.getVisibility() == View.VISIBLE;
        mBinding.metadata.headRow.setVisibility(rating || genres ? View.VISIBLE : View.GONE);
    }

    /** 加载中的评分、演员与短评占位统一做呼吸式闪动，离开加载态即停止动画。 */
    private void updateSkeletonAnimation() {
        boolean visible = mBinding.metadata.ratingSkeleton.getVisibility() == View.VISIBLE
                || mBinding.metadata.castSkeleton.getVisibility() == View.VISIBLE
                || mBinding.metadata.commentsSkeleton.getVisibility() == View.VISIBLE;
        if (!visible) {
            if (skeletonAnimator != null) skeletonAnimator.cancel();
            return;
        }
        if (skeletonAnimator == null) {
            skeletonAnimator = ValueAnimator.ofFloat(0.35f, 0.9f);
            skeletonAnimator.setDuration(850);
            skeletonAnimator.setRepeatCount(ValueAnimator.INFINITE);
            skeletonAnimator.setRepeatMode(ValueAnimator.REVERSE);
            skeletonAnimator.setInterpolator(new DecelerateInterpolator());
            skeletonAnimator.addUpdateListener(animation -> {
                float alpha = (float) animation.getAnimatedValue();
                mBinding.metadata.ratingSkeleton.setAlpha(alpha);
                mBinding.metadata.castSkeleton.setAlpha(alpha);
                mBinding.metadata.commentsSkeleton.setAlpha(alpha);
            });
        }
        if (!skeletonAnimator.isRunning()) skeletonAnimator.start();
    }

    /** 导演/编剧/公司/演员全为空时整块字段区隐藏，避免占据空白。 */
    private void updateMetadataFields() {
        boolean visible = mBinding.metadata.director.getVisibility() == View.VISIBLE
                || mBinding.metadata.writers.getVisibility() == View.VISIBLE
                || mBinding.metadata.companies.getVisibility() == View.VISIBLE
                || mBinding.metadata.actor.getVisibility() == View.VISIBLE;
        mBinding.metadata.fieldsRow.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** 宽屏单栏时把详情内容限制在 840dp 内并居中，双栏布局无需处理。 */
    private void applyInfoWidthCap() {
        View content = findViewById(R.id.infoContent);
        if (content == null) return;
        int width = mBinding.getRoot().getWidth();
        int max = ResUtil.dp2px(840);
        int padding = width > max ? (width - max) / 2 : 0;
        if (content.getPaddingStart() == padding && content.getPaddingEnd() == padding) return;
        content.setPaddingRelative(padding, content.getPaddingTop(), padding, content.getPaddingBottom());
    }

    private void renderContent(Vod item, @Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata) {
        if (item == null) return;
        String fallback = TextUtils.isEmpty(playbackDescription) ? item.getContent() : playbackDescription;
        String overview = metadata == null ? "" : metadata.getOverview();
        String text = pick(fallback, overview, MediaMetadataSetting.isOverride());
        boolean placeholder = text.isEmpty() && MediaMetadataSetting.isEnrichEnabled();
        if (placeholder) text = getString(R.string.metadata_no_overview);
        setText(mBinding.content, 0, text);
        mBinding.content.setTextColor(placeholder ? placeholderColor() : Color.WHITE);
    }

    private int placeholderColor() {
        return ContextCompat.getColor(this, R.color.white_50);
    }

    /** 详情字段为空且开启补全时统一显示灰色「暂无」占位，有值时恢复白字。 */
    private void setDetailField(TextView view, int resId, String value, boolean enrich, int placeholderColor) {
        boolean empty = value == null || value.trim().isEmpty();
        setText(view, resId, empty ? (enrich ? getString(R.string.metadata_none) : "") : value);
        if (view.getVisibility() == View.VISIBLE) view.setTextColor(empty && enrich ? placeholderColor : Color.WHITE);
    }

    /** 站点演员字段偶有纯四位年份垃圾值（如「2026」），按 / 切分后丢弃纯年份 token。 */
    private static String sanitizeActor(String raw) {
        if (raw == null) return "";
        StringBuilder builder = new StringBuilder();
        for (String token : raw.split("/")) {
            String value = token.trim();
            if (value.isEmpty() || value.matches("\\d{4}")) continue;
            if (builder.length() > 0) builder.append(" / ");
            builder.append(value);
        }
        return builder.toString();
    }

    private static String pick(String vodValue, String metadataValue, boolean override) {
        String vod = vodValue == null ? "" : vodValue.trim();
        String metadata = metadataValue == null ? "" : metadataValue.trim();
        if (metadata.isEmpty()) return vod;
        if (vod.isEmpty()) return metadata;
        return override ? metadata : vod;
    }

    private static String join(List<String> items) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (item == null) continue;
            String value = item.trim();
            if (value.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(value);
        }
        return sb.toString();
    }

    private void setText(TextView view, int resId, String text) {
        String value = text == null ? "" : text;
        if (value.isEmpty()) {
            view.setText("");
            view.setVisibility(View.GONE);
        } else {
            view.setText(Sniffer.buildClickable(resId > 0 ? getString(resId, value) : value, this::clickableSpan), TextView.BufferType.SPANNABLE);
            view.setVisibility(View.VISIBLE);
        }
        if (view == mBinding.content) setContentVisible();
        view.setLinkTextColor(Color.WHITE);
        CustomMovement.bind(view);
    }

    private void setContentVisible() {
        mBinding.contentLayout.setVisibility(mBinding.content.getVisibility());
    }

    private ClickableSpan clickableSpan(Result result) {
        return new ClickableSpan() {
            @Override
            public void onClick(@NonNull View view) {
                FolderActivity.start(getActivity(), getKey(), result);
                ((TextView) view).setMaxLines(Integer.MAX_VALUE);
                setRedirect(true);
            }
        };
    }

    private void setOther(TextView view, Vod item, @Nullable com.fongmi.android.tv.metadata.MediaMetadata metadata, boolean override) {
        String year = pick(item.getYear(), metadata == null ? "" : metadata.getYear(), override);
        String area = pick(item.getArea(), metadata == null ? "" : metadata.getArea(), override);
        boolean hasGenreBadges = metadata != null && !metadata.getGenres().isEmpty();
        String type = hasGenreBadges ? "" : pick(item.getTypeName(), join(metadata == null ? null : metadata.getGenres()), override);
        String runtime = metadata != null && metadata.getRuntimeMinutes() > 0 ? getString(R.string.detail_runtime, metadata.getRuntimeMinutes()) : "";
        String rated = metadata == null || metadata.getContentRating().isEmpty() ? "" : getString(R.string.detail_rated, metadata.getContentRating());
        StringBuilder sb = new StringBuilder();
        if (!year.isEmpty()) sb.append(getString(R.string.detail_year, year)).append("  ");
        if (!area.isEmpty()) sb.append(getString(R.string.detail_area, area)).append("  ");
        if (!type.isEmpty()) sb.append(getString(R.string.detail_type, type)).append("  ");
        if (!runtime.isEmpty()) sb.append(runtime).append("  ");
        if (!rated.isEmpty()) sb.append(rated).append("  ");
        view.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        view.setText(sb.length() == 0 ? "" : substring(sb.toString(), 2));
    }

    @Override
    public void onItemClick(Flag item) {
        mVod.selectFlag(item);
    }

    @Override
    public void onItemClick(Episode item) {
        if (shouldEnterFullscreen(item)) return;
        mVod.selectEpisode(item);
    }

    @Override
    public void onItemClick(Result result) {
        mVod.selectQuality(result);
    }

    @Override
    public void onItemClick(Vod item) {
        mVod.selectSource(item);
    }

    private void setEpisodeAdapter(List<Episode> items) {
        mBinding.control.action.episodes.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.control.next.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.control.prev.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.reverse.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.episodeSection.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.episode.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.more.setVisibility(items.size() < 10 ? View.GONE : View.VISIBLE);
        mEpisodeAdapter.addAll(items);
    }

    private void setQualityVisible(boolean visible) {
        mBinding.qualitySection.setVisibility(visible ? View.VISIBLE : View.GONE);
        mBinding.qualityText.setVisibility(visible ? View.VISIBLE : View.GONE);
        mBinding.quality.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void onName() {
        String name = mPrimaryTitle.isEmpty() ? getName() : mPrimaryTitle;
        Notify.show(getString(R.string.detail_search, name));
        mVod.search(name);
    }

    private void onMore() {
        EpisodeGridDialog.create().reverse(mHistory.isRevSort()).episodes(mEpisodeAdapter.getItems()).show(this);
    }

    private void onActor() {
        toggleFieldLines(mBinding.metadata.actor);
    }

    private void onDirector() {
        toggleFieldLines(mBinding.metadata.director);
    }

    /** 首次点击时记住当前布局的默认行数，宽屏两行与手机一行都能正确展开/收起。 */
    private static void toggleFieldLines(TextView view) {
        Object tag = view.getTag();
        int base = tag instanceof Integer ? (Integer) tag : view.getMaxLines();
        view.setTag(base);
        view.setMaxLines(view.getMaxLines() == base ? Integer.MAX_VALUE : base);
    }

    private void onContent() {
        int base = contentCollapsedLines();
        mBinding.content.setMaxLines(mBinding.content.getMaxLines() == base ? Integer.MAX_VALUE : base);
    }

    /** 平板/宽屏默认多展示几行简介，手机保持三行。 */
    private int contentCollapsedLines() {
        return isLand() || isWindowAtLeastMedium() ? 6 : 3;
    }

    private void onReverse() {
        mVod.setRevSort(!mHistory.isRevSort());
        mVod.reverseEpisode(false);
    }

    private boolean onChange() {
        mVod.manualSwitchSource();
        return true;
    }

    private boolean onCopy() {
        Util.copy(mBinding.content.getText().toString());
        return true;
    }

    private void onBack() {
        if (isFullscreen()) exitFullscreen();
        else finish();
    }

    private void onCast() {
        CastDialog.create(player()).history(mHistory).show(this);
    }

    private void onInfo() {
        InfoDialog.create(player()).show(this);
    }

    private void onKeep() {
        Keep keep = Keep.find(getHistoryKey());
        Notify.show(keep != null ? R.string.keep_del : R.string.keep_add);
        if (keep != null) keep.delete();
        else createKeep();
        checkKeepImg();
        RefreshEvent.keep();
    }

    private void checkPlay() {
        setR1Callback();
        if (isPlayingForControls()) onPaused();
        else if (!isWebPlaybackActive() && player().isEmpty()) onRefresh();
        else onPlay();
    }

    private boolean isPlayingForControls() {
        if (isWebPlaybackActive()) return isWebPlaybackPlaying();
        return player().isPlaying() || ((isDiscMenuActive() || (isEnded() && isIsoPlaybackOngoing())) && controller().getPlayWhenReady());
    }

    private void checkNext() {
        checkNext(true);
    }

    private void checkNext(boolean notify) {
        setR1Callback();
        mVod.nextEpisode(notify);
    }

    private void checkPrev() {
        setR1Callback();
        mVod.prevEpisode(true);
    }

    private void onSetting() {
        ControlDialog.create().parent(mBinding).parse(isUseParse()).player(player()).show(this);
    }

    private void onLock() {
        setLock(!isLock());
        setRequestedOrientation(getLockOrient());
        mInput.setLock(isLock());
        checkLockImg();
        showControl();
    }

    private void onRotate() {
        setR1Callback();
        setRotate(!isRotate());
        setRequestedOrientation(PlaybackOrientation.getRotateOrientation(this));
    }

    private void onTrack(View view) {
        TrackDialog.create().type(Integer.parseInt(view.getTag().toString())).show(this);
        hideControl();
    }

    private void onRepeat() {
        player().setRepeatOne(!player().isRepeatOne());
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    @Override
    public void onRepeatModeChanged(int repeatMode) {
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    private void onScale() {
        setScale((getScale() + 1) % ResUtil.getStringArray(R.array.select_scale).length);
        setR1Callback();
    }

    private void onSpeed() {
        if (SyncPlayManager.get().isSpeedLocked()) {
            Notify.show(R.string.sync_play_speed_locked);
            return;
        }
        SpeedSettingDialog.create().show(this);
        hideControl();
    }

    private boolean onSpeedLong() {
        if (SyncPlayManager.get().isSpeedLocked()) {
            Notify.show(R.string.sync_play_speed_locked);
            return true;
        }
        PlaybackAction.toggleSpeed(player(), mBinding.widget.message);
        setR1Callback();
        return true;
    }

    private void onReset() {
        onRefresh();
    }

    private void onParse() {
        ParseDialog.create().show(this);
        hideControl();
    }

    private void onReplay() {
        mVod.replay();
    }

    @Override
    protected boolean onRefresh() {
        mVod.refresh();
        return true;
    }

    private void onEnding() {
        long position = player().getPosition();
        long duration = player().getDuration();
        if (player().canSetEnding(position, duration)) setEnding(duration - position);
        setR1Callback();
    }

    private boolean onEndingReset() {
        setR1Callback();
        setEnding(History.AUTO_SKIP);
        return true;
    }

    private void setEnding(long ending) {
        mVod.setEnding(ending);
        mBinding.control.action.ending.setText(endingText(ending));
    }

    private String endingText(long ending) {
        return ending <= 0 ? getString(R.string.play_ed) : Util.timeMs(ending);
    }

    private void onOpening() {
        long position = player().getPosition();
        long duration = player().getDuration();
        if (player().canSetOpening(position, duration)) setOpening(position);
        setR1Callback();
    }

    private boolean onOpeningReset() {
        setR1Callback();
        setOpening(History.AUTO_SKIP);
        return true;
    }

    private void setOpening(long opening) {
        mVod.setOpening(opening);
        mBinding.control.action.opening.setText(openingText(opening));
    }

    private String openingText(long opening) {
        return opening <= 0 ? getString(R.string.play_op) : Util.timeMs(opening);
    }

    private void onEpisodes() {
        EpisodeListDialog.create().episodes(mEpisodeAdapter.getItems()).show(this);
    }

    private void onTogether() {
        hideControl();
        SyncPlayDialog.create().show(this);
    }

    private void onMoreAction() {
        onSetting();
        setR1Callback();
    }

    private void submitChat() {
        if (!SyncPlayManager.get().isConnected()) return;
        CharSequence text = mBinding.control.action.chatInput.getText();
        if (text == null || text.toString().trim().isEmpty()) return;
        if (!SyncPlayManager.get().sendChat(text.toString())) return;
        mBinding.control.action.chatInput.setText("");
        Util.hideKeyboard(mBinding.control.action.chatInput);
        mBinding.control.action.chatInput.clearFocus();
        setR1Callback();
    }

    @Override
    public void onSessionChanged() {
        updateSyncIndicators();
        if (isVisible(mBinding.control.getRoot())) updateChatBar();
    }

    @Override
    public void onChat(String sender, String message) {
        if (danmakuPlayer != null) danmakuPlayer.showRoomDanmaku(sender, message);
    }

    @Override
    public void onRttChanged() {
        updateSyncIndicators();
    }

    private boolean onActionTouch(View v, MotionEvent e) {
        setR1Callback();
        return false;
    }

    private void onSwipeRefresh() {
        if (mBinding.progressLayout.isEmpty()) mVod.requestDetail();
        else mVod.refresh();
    }

    private boolean shouldEnterFullscreen(Episode item) {
        boolean enter = !isFullscreen() && item.isSelected();
        if (enter) enterFullscreen();
        return enter;
    }

    private void enterFullscreen() {
        if (isFullscreen()) return;
        boolean portrait = service() != null && player().isPortrait();
        setFullscreen(true);
        if (isLand() && !portrait) setTransition();
        setVideoView(true);
        updateTabletChrome();
        setRequestedOrientation(PlaybackOrientation.getEnterFullscreenOrientation(portrait));
        mBinding.control.heading.setVisibility(View.VISIBLE);
        setRotate(portrait);
        App.post(mR3, 2000);
        hideControl();
    }

    private void exitFullscreen() {
        if (!isFullscreen()) return;
        setFullscreen(false);
        mInput.cancelSeekTaps();
        mSeekFeedback.clear();
        if (isLand() && service() != null && !player().isPortrait()) setTransition();
        setRequestedOrientation(PlaybackOrientation.getExitFullscreenOrientation(isPort()));
        mBinding.episode.postDelayed(() -> mBinding.episode.scrollToPosition(mEpisodeAdapter.getPosition()), 100);
        mBinding.control.heading.setVisibility(View.INVISIBLE);
        setVideoView(false);
        updateTabletChrome();
        resizeTablet();
        App.post(mR3, 2000);
        setRotate(false);
        hideControl();
    }

    private void setTransition() {
        ChangeBounds transition = new ChangeBounds();
        transition.setDuration(150);
        ViewGroup parent = (ViewGroup) mBinding.video.getParent();
        TransitionManager.beginDelayedTransition(parent, transition);
    }

    private int getLockOrient() {
        return PlaybackOrientation.getLockOrientation(this, isLock(), isRotate(), isPort() && isAutoRotate());
    }

    private void showProgress() {
        mBinding.progress.getRoot().setVisibility(View.VISIBLE);
        App.post(mR2, 0);
        hideError();
    }

    private void hideProgress() {
        mBinding.progress.getRoot().setVisibility(View.GONE);
        App.removeCallbacks(mR2);
        Traffic.reset();
    }

    private void showError(String text) {
        PlaybackAction.hideSpeedHint(mBinding.widget.message);
        mBinding.widget.error.setVisibility(View.VISIBLE);
        mBinding.widget.error.setText(text);
        hideProgress();
    }

    private void hideError() {
        mBinding.widget.error.setVisibility(View.GONE);
        mBinding.widget.error.setText("");
    }

    private void syncDanmakuEnabled() {
        boolean enabled = DanmakuSetting.isShow();
        if (player() != null && !player().isReleased()) player().setDanmakuEnabled(enabled);
        if (danmakuPlayer != null) danmakuPlayer.setEnabled(enabled);
        updateDanmakuControl();
    }

    private void hideDanmaku() {
        if (danmakuPlayer != null) danmakuPlayer.setLayerVisible(false);
    }

    private void onDanmaku() {
        if (player() == null) return;
        DanmakuDialog.create().player(player()).show(this);
    }

    private void onDanmakuShow() {
        DanmakuSetting.putShow(!DanmakuSetting.isShow());
        checkDanmakuImg();
        syncDanmakuEnabled();
    }

    private void checkDanmakuImg() {
        mBinding.control.danmaku.setImageResource(DanmakuSetting.isShow() ? R.drawable.ic_control_danmaku_on : R.drawable.ic_control_danmaku_off);
    }

    private void updateDanmakuControl() {
        boolean load = DanmakuSetting.isLoad() && !isWebPlaybackActive();
        mBinding.control.action.actionDanmaku.setVisibility(load ? View.VISIBLE : View.GONE);
        boolean mini = !isLock() && player() != null && !player().isReleased() && player().haveDanmaku();
        mBinding.control.danmaku.setVisibility(mini ? View.VISIBLE : View.GONE);
        checkDanmakuImg();
    }

    private void applyDanmakuSource(@Nullable Uri uri) {
        if (danmakuPlayer == null) return;
        danmakuPlayer.setSource(uri);
        updateDanmakuControl();
    }

    private void bindDanmakuPlayer() {
        if (danmakuPlayer == null || player() == null || player().isReleased()) return;
        danmakuPlayer.bind(player().getPlayer());
    }

    private void syncDanmakuState() {
        if (danmakuPlayer == null) return;
        if (player() == null || player().isReleased()) return;
        bindDanmakuPlayer();
        danmakuPlayer.setConfig(player().getDanmakuConfig());
        danmakuPlayer.setEnabled(DanmakuSetting.isShow());
        applyDanmakuSource(player().getSelectedDanmakuUri());
    }

    private void searchDanmaku(Result result, MediaMetadata metadata) {
        if (isWebPlaybackActive() || metadata == null || !DanmakuApi.canSearch() || !DanmakuApi.isValidApiUrl()) return;
        PlayerManager currentPlayer = getPlaybackPlayer();
        if (currentPlayer == null) return;
        MediaIdentity identity = VodPlaybackMedia.identity(metadata).prepare();
        String title = identity.getTitle();
        if (title.isEmpty()) return;
        String keyword = identity.getSeason() > 0 ? title + " 第" + identity.getSeason() + "季" : title;
        String episode = danmakuEpisode(identity, title);
        boolean spiderFirst = DanmakuSetting.isSpiderFirst() && !result.getDanmaku().isEmpty();
        String key = getHistoryKey();
        String playbackId = currentPlayer.getPlaybackId();
        DanmakuApi.search(keyword, episode, item -> {
            if (isFinishing() || isDestroyed()) return;
            PlayerManager target = getPlaybackPlayer();
            if (target == null || !Objects.equals(key, getHistoryKey())) return;
            if (playbackId != null && !Objects.equals(playbackId, target.getPlaybackId())) return;
            MediaMetadata current = target.getMetadata();
            if (current == null) return;
            MediaIdentity currentIdentity = VodPlaybackMedia.identity(current);
            String currentTitle = currentIdentity.getTitle();
            String currentKeyword = currentIdentity.getSeason() > 0 ? currentTitle + " 第" + currentIdentity.getSeason() + "季" : currentTitle;
            if (!Objects.equals(keyword, currentKeyword)) return;
            String currentEpisode = danmakuEpisode(currentIdentity, currentTitle);
            if (!Objects.equals(episode, currentEpisode)) return;
            if (spiderFirst) target.addDanmaku(item);
            else target.setDanmaku(item);
        });
    }

    /** 弹幕集参数：优先集名，其次季集标记，电影或单集没有集号时回落到片名。 */
    private static String danmakuEpisode(MediaIdentity identity, String title) {
        String label = identity.getEpisodeLabel();
        if (!label.isEmpty()) return label;
        String tag = identity.getEpisodeTag();
        return tag.isEmpty() ? title : tag;
    }

    @Override
    protected void onDanmakuSourceChanged(Uri uri) {
        applyDanmakuSource(uri);
    }

    @Override
    protected void onDanmakuConfigChanged(DanmakuConfig config) {
        if (danmakuPlayer != null) danmakuPlayer.setConfig(config);
    }

    @Override
    protected void onDanmakuEnabledChanged(boolean enabled) {
        if (danmakuPlayer != null) danmakuPlayer.setEnabled(enabled);
    }

    @Override
    protected void onDanmakuSent(String text) {
        if (danmakuPlayer != null) danmakuPlayer.sendNow(text);
        else AppLog.i("TV-Danmaku", "send ignored: player detached");
    }

    @Override
    protected void onPlaybackPlayerChanged(@Nullable Player player) {
        if (danmakuPlayer != null) danmakuPlayer.bind(player);
    }

    private void showControl() {
        if (service() == null || isInPictureInPictureMode()) return;
        if (isDiscMenuActive()) updatePlayControl(isPlayingForControls());
        mBinding.control.setting.setVisibility(mHistory == null || isFullscreen() ? View.GONE : View.VISIBLE);
        mBinding.control.right.rotate.setVisibility(isFullscreen() && !isLock() ? View.VISIBLE : View.GONE);
        mBinding.control.keep.setVisibility(mHistory == null || isFullscreen() ? View.GONE : View.VISIBLE);
        boolean fullscreen = isFullscreen();
        applyTransportMode(fullscreen);
        mBinding.control.right.lock.setVisibility(isFullscreen() ? View.VISIBLE : View.GONE);
        mBinding.control.action.parse.setVisibility(isUseParse() ? View.VISIBLE : View.GONE);
        updateDanmakuControl();
        mBinding.control.info.setVisibility(player().isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.control.cast.setVisibility(player().isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.control.center.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.bottom.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.back.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.top.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        updateChatBar();
        float centerScale = applyOverlayScale();
        ControlOverlayAnimator.show(mBinding.control.getRoot(), mBinding.control.top, mBinding.control.bottom, mBinding.control.left, mBinding.control.right.getRoot(), mBinding.control.center, centerScale);
        if (syncHud != null) syncHud.setSuppressed(true);
        updateSyncIndicators();
        setR1Callback();
    }

    /** 顶部左侧房间胶囊：双人图标 + 按延迟着色的 RTT，仅加入房间后展示。 */
    private void updateSyncIndicators() {
        SyncPlayManager manager = SyncPlayManager.get();
        boolean visible = manager.isSyncing() && !isInPictureInPictureMode();
        if (mBinding.control.syncPill.getVisibility() != (visible ? View.VISIBLE : View.GONE)) {
            mBinding.control.syncPill.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (!visible) return;
        int rtt = manager.getRtt();
        if (rtt < 0) {
            mBinding.control.syncPillLatency.setText(R.string.sync_play_pill_pending);
            applySyncPillColor(getColor(R.color.white_60));
            return;
        }
        mBinding.control.syncPillLatency.setText(getString(R.string.sync_play_pill_latency, rtt));
        int colorRes = rtt <= 80 ? R.color.sync_rtt_good : rtt <= 160 ? R.color.sync_rtt_fair : R.color.sync_rtt_poor;
        applySyncPillColor(getColor(colorRes));
    }

    private void applySyncPillColor(int color) {
        mBinding.control.syncPillLatency.setTextColor(color);
        mBinding.control.syncPillIcon.setImageTintList(ColorStateList.valueOf(color));
    }

    private void updateChatBar() {
        boolean chat = isFullscreen() && !isLock() && SyncPlayManager.get().isSyncing();
        mBinding.control.action.chat.setVisibility(chat ? View.VISIBLE : View.GONE);
        applyActionCrowded(chat);
    }

    private void applyActionCrowded(boolean crowded) {
        boolean changed = actionCrowded != crowded;
        actionCrowded = crowded;
        if (crowded) {
            View[] hidden = {mBinding.control.action.actionPlayer, mBinding.control.action.decoder, mBinding.control.action.repeat, mBinding.control.action.actionScale, mBinding.control.action.opening, mBinding.control.action.ending, mBinding.control.action.speed, mBinding.control.action.actionDanmaku, mBinding.control.action.edition, mBinding.control.action.chapter};
            for (View view : hidden) view.setVisibility(View.GONE);
            mBinding.control.action.moreAction.setVisibility(View.VISIBLE);
            return;
        }
        if (!changed) return;
        View[] shown = {mBinding.control.action.actionPlayer, mBinding.control.action.decoder, mBinding.control.action.repeat, mBinding.control.action.actionScale, mBinding.control.action.opening, mBinding.control.action.ending, mBinding.control.action.speed, mBinding.control.action.actionDanmaku};
        for (View view : shown) view.setVisibility(View.VISIBLE);
        mBinding.control.action.moreAction.setVisibility(View.GONE);
        setMediaOptionVisible();
        updateDanmakuControl();
    }

    private void hideControl() {
        if (mBinding.control.action.chatInput.hasFocus()) {
            Util.hideKeyboard(mBinding.control.action.chatInput);
            mBinding.control.action.chatInput.clearFocus();
        }
        App.removeCallbacks(mR1);
        ControlOverlayAnimator.hide(mBinding.control.getRoot(), mBinding.control.top, mBinding.control.bottom, mBinding.control.left, mBinding.control.right.getRoot(), mBinding.control.center);
        if (syncHud != null) syncHud.setSuppressed(false);
    }

    private void hideControlOnTimeout() {
        if (isTyping()) return;
        hideControl();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (dispatchDiscMenuKey(event, true)) {
            hideControl();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void dismissDialogs() {
        for (Fragment fragment : getSupportFragmentManager().getFragments()) if (fragment instanceof DialogFragment dialog) dialog.dismiss();
    }

    private void setTraffic() {
        Traffic.setSpeed(mBinding.progress.traffic);
        App.post(mR2, 1000);
    }

    private void setOrient() {
        if (isPort() && isAutoRotate()) setRequestedOrientation(PlaybackOrientation.getPortAutoRotateOrientation());
        if (isLand() && isAutoRotate()) setRequestedOrientation(PlaybackOrientation.getLandAutoRotateOrientation());
    }

    private void setR1Callback() {
        if (isScrubbing() || isTyping()) return;
        App.post(mR1, Constant.INTERVAL_HIDE);
    }

    @Override
    protected void onScrubbingChanged(boolean scrubbing) {
        if (scrubbing) App.removeCallbacks(mR1);
        else if (isVisible(mBinding.control.getRoot())) setR1Callback();
    }

    private final CustomTarget<Drawable> mArtworkTarget = new CustomTarget<>() {
        @Override
        public void onResourceReady(@NonNull Drawable resource, @Nullable Transition<? super Drawable> transition) {
            mBinding.player.setDefaultArtwork(resource);
        }

        @Override
        public void onLoadFailed(@Nullable Drawable errorDrawable) {
            mBinding.player.setDefaultArtwork(errorDrawable);
        }

        @Override
        public void onLoadCleared(@Nullable Drawable placeholder) {
            mBinding.player.setDefaultArtwork(null);
        }
    };

    private void saveHistory(boolean exit) {
        if (!isWebPlaybackActive() && !isPlaybackCurrent()) return;
        long position = getActivePlaybackPosition();
        long duration = getActivePlaybackDuration();
        if (mVod != null) mVod.saveHistory(exit, System.currentTimeMillis(), position, duration);
    }

    private void checkControl() {
        if (isVisible(mBinding.control.getRoot())) showControl();
    }

    private void checkKeepImg() {
        mBinding.control.keep.setImageResource(Keep.find(getHistoryKey()) == null ? R.drawable.ic_control_keep_off : R.drawable.ic_control_keep_on);
    }

    private void checkLockImg() {
        mBinding.control.right.lock.setImageResource(isLock() ? R.drawable.ic_control_lock_on : R.drawable.ic_control_lock_off);
    }

    private void createKeep() {
        Keep keep = new Keep();
        keep.setKey(getHistoryKey());
        keep.setCid(VodConfig.getCid());
        keep.setVodPic(mHistory.getVodPic());
        keep.setVodName(mHistory.getVodName());
        keep.setSiteName(getSite().getName());
        keep.setCreateTime(System.currentTimeMillis());
        keep.save();
    }

    private void updateKeep() {
        Keep keep = Keep.find(getHistoryKey());
        if (keep != null) {
            keep.setVodName(mHistory.getVodName());
            keep.setVodPic(mHistory.getVodPic());
            keep.save();
        }
    }

    private final PlaybackService.NavigationCallback mNavigationCallback = new PlaybackService.NavigationCallback() {

        @Override
        public Boolean isKept() {
            return mHistory == null ? null : Keep.find(getHistoryKey()) != null;
        }

        @Override
        public boolean onKeep() {
            if (mHistory == null) return false;
            VideoActivity.this.onKeep();
            return true;
        }

        @Override
        public void onSaveProgress() {
            saveHistory(true);
        }

        @Override
        public void onSpeedChanged(float speed) {
            if (isNativePlaybackCurrent()) mVod.setSpeed(speed);
        }

        @Override
        public boolean onPush(String url) {
            if (isFinishing() || isDestroyed()) return false;
            mVod.redirectPush(url);
            return true;
        }

        @Override
        public void onPlay() {
            VideoActivity.this.onPlay();
        }

        @Override
        public void onPause() {
            VideoActivity.this.onPaused();
        }

        @Override
        public void onNext() {
            checkNext();
        }

        @Override
        public void onPrev() {
            checkPrev();
        }

        @Override
        public void onStop() {
            finish();
        }

        @Override
        public void onReplay() {
            VideoActivity.this.onReplay();
        }

        @Override
        public void onAudio() {
            setAudioOnly(true);
            Util.moveToBackground(VideoActivity.this);
        }
    };

    @Override
    protected String getPlaybackKey() {
        return getHistoryKey();
    }

    @Override
    protected void onPrepare() {
        setPlaybackMode();
        checkControl();
        syncDanmakuState();
    }

    @Override
    protected void onDecodeChanged() {
        setPlaybackMode();
    }

    @Override
    protected void onTracksChanged() {
        setTrackVisible();
    }

    @Override
    protected void onMediaOptionsChanged() {
        setMediaOptionVisible();
    }

    @Override
    protected void onError(String msg) {
        mVod.playbackError(msg);
    }

    @Override
    protected void onReclaim() {
        mVod.refresh();
    }

    @Override
    protected void onStateChanged(int state) {
        switch (state) {
            case Player.STATE_BUFFERING:
                if (isDiscMenuTransition()) hideProgress();
                else showProgress();
                mClock.setCallback(null);
                break;
            case Player.STATE_READY:
                hideProgress();
                checkControl();
                player().reset();
                mVod.bindNativeSkip();
                mClock.setCallback(this);
                break;
            case Player.STATE_ENDED:
                hideProgress();
                mClock.setCallback(null);
                if (isWebPlaybackActive()) onPlaybackEnded();
                break;
        }
    }

    @Override
    protected void onPreloadError(Object tag) {
        if (tag instanceof VodPlayRequest request) mVod.onPreloadError(request);
    }

    @Override
    protected void onPreloadTransition(Object tag, long oldPositionMs, long oldDurationMs) {
        mInput.cancelSeek();
        if (tag instanceof VodPlayRequest request) mVod.onPreloadTransition(request, oldPositionMs, oldDurationMs);
    }

    @Override
    protected void onPlaybackEnded() {
        if (ExternalPlayback.returnsResult(getIntent())) {
            externalPlaybackCompleted = true;
            finish();
            return;
        }
        setR1Callback();
        mVod.playbackEnded();
        updatePlayControl(false);
    }

    @Override
    public void finish() {
        if (ExternalPlayback.returnsResult(getIntent())) ExternalPlayback.setResult(this, externalPlaybackCompleted ? getActivePlaybackDuration() : getActivePlaybackPosition(), externalPlaybackCompleted);
        super.finish();
    }

    @Override
    protected void onPlayingChanged(boolean isPlaying) {
        mVod.onPlayingChanged(isPlaying && isPlayerPlaying());
        boolean playingForControls = isPlaying || (!isWebPlaybackActive() && (isDiscMenuActive() || (isEnded() && isIsoPlaybackOngoing())) && controller().getPlayWhenReady());
        if (playingForControls || isPaused() || isWebPlaybackActive()) updatePlayControl(playingForControls);
    }

    @Override
    public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
        if (isPlaybackCurrent()) mVod.onPositionDiscontinuity(oldPosition, newPosition, reason);
    }

    private void updatePlayControl(boolean isPlaying) {
        mBinding.control.play.setImageResource(isPlaying ? androidx.media3.ui.R.drawable.exo_icon_pause : androidx.media3.ui.R.drawable.exo_icon_play);
        mPiP.update(this, isPlaying, getPlaybackControlId());
    }

    @Override
    protected void onSizeChanged(VideoSize size) {
        changeHeight(size);
        checkOrientation(size);
        if (danmakuPlayer != null) danmakuPlayer.setVideoSize(size);
    }

    @Override
    public void onTimeChanged(long time) {
        if (!canTrackPlaybackProgress()) return;
        long position = getPlayerPosition();
        long duration = getPlayerDuration();
        if (position < 0) return;
        mVod.onTimeChanged(time, position, duration);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onCastEvent(CastEvent event) {
        if (isRedirect()) return;
        ReceiveDialog.create().event(event).show(this);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (isRedirect()) return;
        if (event.getType() == RefreshEvent.Type.DETAIL) mVod.requestDetail();
        else if (event.getType() == RefreshEvent.Type.PLAYER) mVod.refresh();
        else if (event.getType() == RefreshEvent.Type.KEEP) checkKeepImg();
        else if (event.getType() == RefreshEvent.Type.SUBTITLE) player().setSub(Sub.from(event.getPath()));
        else if (event.getType() == RefreshEvent.Type.DANMAKU) player().setDanmaku(Danmaku.from(event.getPath()));
    }

    @Override
    protected long startPositionMs() {
        return mVod == null ? C.TIME_UNSET : mVod.startPositionMs();
    }

    private void checkOrientation(VideoSize size) {
        if (isFullscreen() && !isRotate() && size.height > size.width) {
            setRequestedOrientation(PlaybackOrientation.getPortraitVideoSizeOrientation());
            setRotate(true);
        } else if (isFullscreen() && isRotate() && size.width > size.height) {
            setRequestedOrientation(PlaybackOrientation.getLandscapeVideoSizeOrientation());
            setRotate(false);
        }
    }

    private void changeHeight(VideoSize size) {
        if (isLand()) {
            updateTabletHeight();
            return;
        }
        if (isFullscreen() || isInPictureInPictureMode()) return;
        int videoWidth = size.width;
        int videoHeight = size.height;
        int finalHeight = getPortHeight(videoWidth, videoHeight);
        if (mAnimator.isRunning()) mAnimator.cancel();
        if (finalHeight == mFrameParams.height) return;
        mAnimator.setIntValues(mFrameParams.height, finalHeight);
        mAnimator.setDuration(300);
        mAnimator.start();
    }

    private int getPortHeight(int videoWidth, int videoHeight) {
        int width = getWindowWidthPx();
        int minHeight = ResUtil.dp2px(this, 150);
        int maxHeight = Math.max(minHeight, getWindowHeightPx() / 2);
        int calculated = videoWidth > 0 && videoHeight > 0 ? Math.round(width * (float) videoHeight / videoWidth) : Math.round(width * 9f / 16f);
        return Math.clamp(calculated, minHeight, maxHeight);
    }

    private int getWindowWidthPx() {
        int widthDp = getWindowWidthDp();
        if (widthDp <= 0) widthDp = getResources().getConfiguration().screenWidthDp;
        return ResUtil.dp2px(this, widthDp);
    }

    private int getWindowHeightPx() {
        return ResUtil.dp2px(this, getResources().getConfiguration().screenHeightDp);
    }

    private void initPortHeight() {
        if (!isPort()) return;
        int height = getPortHeight(0, 0);
        if (height == mFrameParams.height) return;
        mFrameParams.height = height;
        mBinding.video.setLayoutParams(mFrameParams);
    }

    private void updatePortHeight() {
        if (!isPort() || isFullscreen() || isInPictureInPictureMode()) return;
        if (isNativePlaybackCurrent()) changeHeight(player().getPlayer().getVideoSize());
        else initPortHeight();
    }

    @Override
    protected boolean supportsWebSeek() {
        return true;
    }

    @Override
    protected void onWebProgressChanged(boolean visible) {
        if (visible) showProgress();
        else hideProgress();
    }

    @Override
    protected void onWebPlaybackChanged(boolean active) {
        PlaybackAction.setWebPlaybackMode(active, mBinding.control.action.reset, mBinding.control.action.replay, mBinding.control.action.repeat, mBinding.control.action.speed, mBinding.control.action.actionScale, mBinding.control.action.text, mBinding.control.action.audio, mBinding.control.action.actionVideo, mBinding.control.action.opening, mBinding.control.action.ending);
        if (danmakuPlayer != null) danmakuPlayer.onWebPlaybackChanged(active);
        mBinding.control.action.actionDanmaku.setVisibility(!active && DanmakuSetting.isLoad() ? View.VISIBLE : View.GONE);
        if (!active) {
            setPlaybackMode();
            setTrackVisible();
            setMediaOptionVisible();
        }
    }

    @Override
    protected void onWebFullscreenChanged(boolean fullscreen) {
        if (fullscreen) {
            webFullscreen = !isFullscreen();
            if (webFullscreen) enterFullscreen();
        } else if (webFullscreen) {
            webFullscreen = false;
            if (isFullscreen()) exitFullscreen();
        }
    }

    private void setTrackVisible() {
        if (isWebPlaybackActive()) return;
        boolean hasVideoQualities = mVod != null && mVod.getYouTubeVideoQualities() != null;
        PlaybackAction.setTracks(getPlaybackPlayer(), mBinding.control.action.text, mBinding.control.action.audio, mBinding.control.action.actionVideo, hasVideoQualities);
        applyActionCrowded(actionCrowded);
    }

    private void setMediaOptionVisible() {
        if (isWebPlaybackActive()) return;
        PlaybackAction.setMediaOptions(player(), mBinding.control.action.edition, mBinding.control.action.chapter);
        applyActionCrowded(actionCrowded);
    }

    private void onPaused() {
        if (pauseWebPlayback()) return;
        controller().pause();
        if (isDiscMenuActive() || (isEnded() && isIsoPlaybackOngoing())) updatePlayControl(isPlayingForControls());
    }

    private void onPlay() {
        if (resumeWebPlayback()) return;
        if (isBindingOwner() && player().hasPlaySpec() && player().getCurrentMediaItem() == null) {
            mVod.refresh();
            return;
        }
        if (mHistory != null && isEnded() && !isDiscMenuActive() && !isIsoPlaybackOngoing()) controller().seekTo(mVod.openingPositionMs());
        if (!player().isEmpty() && isIdle()) controller().prepare();
        if (isEnded() && isIsoPlaybackOngoing()) controller().setPlayWhenReady(true);
        else controller().play();
        if (isDiscMenuActive() || (isEnded() && isIsoPlaybackOngoing())) updatePlayControl(isPlayingForControls());
    }

    private boolean isFullscreen() {
        return fullscreen;
    }

    private void setFullscreen(boolean fullscreen) {
        Util.toggleFullscreen(this, this.fullscreen = fullscreen);
        if (danmakuPlayer != null) danmakuPlayer.setFullscreen(fullscreen);
        SyncPlayManager.get().setHudEnabled(fullscreen && !isInPictureInPictureMode());
        if (!fullscreen) applyTransportMode(false);
        if (lastBars != null) applyStatusInsets(lastBars, lastCutout);
        ViewCompat.requestApplyInsets(mBinding.getRoot());
    }

    public boolean isUseParse() {
        return useParse;
    }

    public void setUseParse(boolean useParse) {
        this.useParse = useParse;
    }

    public boolean isRotate() {
        return rotate;
    }

    public void setRotate(boolean rotate) {
        this.rotate = rotate;
        ViewCompat.requestApplyInsets(mBinding.getRoot());
    }

    private void notifyItemChanged(RecyclerView view, RecyclerView.Adapter<?> adapter) {
        view.post(() -> adapter.notifyItemRangeChanged(0, adapter.getItemCount()));
    }

    private void scrollToPosition(RecyclerView view, int position) {
        view.post(() -> view.scrollToPosition(position));
    }

    @Override
    public void onCasted() {
        completeCast();
    }

    @Override
    public void onParse(Parse item) {
        mVod.selectParse(item);
    }

    @Override
    public boolean onSpeedPressStart() {
        if (SyncPlayManager.get().isSpeedLocked()) return false;
        if (!player().isPlaying()) return false;
        return PlaybackAction.startSpeedPress(player(), mBinding.widget.message);
    }

    @Override
    public void onSpeedPressEnd() {
        if (SyncPlayManager.get().isSpeedLocked()) return;
        PlaybackAction.endSpeedPress(player(), mBinding.widget.message);
    }

    @Override
    public void onBright(int progress) {
        mBinding.widget.bright.setVisibility(View.VISIBLE);
        mBinding.widget.brightProgress.setProgress(progress);
        if (progress < 35) mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_low);
        else if (progress < 70) mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_medium);
        else mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_high);
    }

    @Override
    public void onVolume(int progress) {
        mBinding.widget.volume.setVisibility(View.VISIBLE);
        mBinding.widget.volumeProgress.setProgress(progress);
        if (progress < 35) mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_low);
        else if (progress < 70) mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_medium);
        else mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_high);
    }

    @Override
    public void onFlingUp() {
        if (mEpisodeAdapter.getItemCount() == 1) onRefresh();
        else mVod.nextEpisode(true);
    }

    @Override
    public void onFlingDown() {
        if (mEpisodeAdapter.getItemCount() == 1) onRefresh();
        else mVod.prevEpisode(true);
    }

    @Override
    public void onSeeking(long time) {
        mBinding.widget.statusIcon.setImageResource(time > 0 ? R.drawable.ic_widget_forward : R.drawable.ic_widget_rewind);
        setSeekPreviewTime(mBinding.widget.time, time);
        mBinding.widget.widgetSeek.setVisibility(View.VISIBLE);
        hideProgress();
    }

    @Override
    public void onSeekEnd(long time) {
        seekTo(time);
    }

    @Override
    public void onSingleTap() {
        if (isVisible(mBinding.control.getRoot())) hideControl();
        else showControl();
    }

    @Override
    public void onDoubleTap() {
        if (isLock()) return;
        if (!isFullscreen()) {
            enterFullscreen();
        } else if (isPlayingForControls()) {
            showControl();
            onPaused();
        } else {
            hideControl();
            onPlay();
        }
    }

    @Override
    public boolean isSeekTapArea(float x) {
        return PlayerSetting.isSeekTapSwitch() && isFullscreen() && !isLock() && mSeekFeedback.directionAt(x) != 0;
    }

    @Override
    public boolean onSeekTap(float x) {
        if (!isSeekTapArea(x) || !canTrackActivePlaybackProgress() || isDiscMenuActive()) return false;
        hideControl();
        long delta = mSeekFeedback.show(x);
        seekTo(delta);
        return true;
    }

    @Override
    public void onTouchEnd() {
        mBinding.widget.widgetSeek.setVisibility(View.GONE);
        mBinding.widget.bright.setVisibility(View.GONE);
        mBinding.widget.volume.setVisibility(View.GONE);
        PlaybackAction.hideSpeedHint(mBinding.widget.message);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode == RESULT_OK && requestCode == 1001) PlaybackIntent.onExternalResult(data, service()::dispatchNext, controller()::seekTo);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (isRedirect()) return;
        if (isLock()) App.post(this::onLock, 500);
        if (!isBindingOwner() || !isWebPlaybackActive() && !isPlaybackCurrent()) return;
        mPiP.update(this, isPlayingForControls(), getPlaybackControlId());
        if (hasWebMediaTarget()) mPiP.enter(this, getWebVideoWidth(), getWebVideoHeight());
        else if (!isWebPlaybackActive() && player().haveTrack(C.TRACK_TYPE_VIDEO)) mPiP.enter(this, player().getVideoWidth(), player().getVideoHeight());
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPictureInPictureMode, @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig);
        if (!isBindingOwner()) return;
        if (inPictureInPictureMode) onEnterPictureInPicture();
        else onExitPictureInPicture();
    }

    private void onEnterPictureInPicture() {
        setAudioOnly(false);
        if (!isFullscreen()) setVideoView(true);
        dismissDialogs();
        hideControl();
        updateTabletChrome();
        SyncPlayManager.get().setHudEnabled(false);
        updateSyncIndicators();
        if (danmakuPlayer != null) danmakuPlayer.setLayerVisible(false);
    }

    private void onExitPictureInPicture() {
        if (!isFullscreen()) setVideoView(false);
        SyncPlayManager.get().setHudEnabled(isFullscreen());
        updateTabletChrome();
        resizeTablet();
        updateSyncIndicators();
        if (danmakuPlayer != null) danmakuPlayer.setLayerVisible(!isInPictureInPictureMode());
        if (isStop()) finish();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (updateAdaptiveLayout(newConfig)) return;
        if (isWebPlaybackActive()) return;
        if (isAutoRotate() && isPort() && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT && !isRotate() && !isLock()) exitFullscreen();
        if (isAutoRotate() && isPort() && newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) enterFullscreen();
        if (isFullscreen()) Util.hideSystemUI(this);
        ViewCompat.requestApplyInsets(mBinding.getRoot());
        updatePortHeight();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (isFullscreen() && hasFocus && !Util.isFullscreen(this)) Util.hideSystemUI(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingLayoutRecreate) {
            pendingLayoutRecreate = false;
            updateAdaptiveLayout(getResources().getConfiguration());
        }
        restoreAfterRecreate();
    }

    /** 兜底刷新详情与播放界面：重建/小窗尺寸切换后旧回调可能丢失，不能停在加载态。 */
    private void restoreAfterRecreate() {
        if (!detailSettled && mViewModel != null && mVod != null) {
            VodDetailResult cached = mViewModel.getDetail().getValue();
            if (cached != null && cached.matches(getKey(), getId())) {
                onDetailObserved(cached);
            } else if (!mViewModel.isLoadingDetail() && !restoreDetailRequested) {
                restoreDetailRequested = true;
                mVod.requestDetail();
            }
        } else if (detailSettled && mCurrentVod != null && mBinding.progressLayout.isProgress()) {
            mBinding.progressLayout.showContent();
        }
        if (service() == null || !isNativePlaybackCurrent()) return;
        Player current = player().getPlayer();
        if (current == null) return;
        int state = current.getPlaybackState();
        if (state == Player.STATE_READY) {
            onStateChanged(state);
            onTracksChanged();
            onDecodeChanged();
            onMediaOptionsChanged();
            if (current.getVideoSize().width > 0) changeHeight(current.getVideoSize());
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        SyncPlayManager.get().setEpisodeHandler(syncEpisodeHandler);
        SyncPlayManager.get().addListener(this);
        SyncPlayManager.get().setHudEnabled(isFullscreen() && !isInPictureInPictureMode());
        if (syncOverlay != null) syncOverlay.render();
        if (syncHud != null) syncHud.render();
        updateSyncIndicators();
        mClock.stop().start();
        setStop(false);
        if (danmakuPlayer != null) danmakuPlayer.setLayerVisible(!isInPictureInPictureMode());
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (danmakuPlayer != null) danmakuPlayer.setLayerVisible(false);
        SyncPlayManager.get().clearEpisodeHandler(syncEpisodeHandler);
        SyncPlayManager.get().removeListener(this);
        SyncPlayManager.get().setHudEnabled(false);
        mInput.cancelSeekTaps();
        mSeekFeedback.clear();
        saveHistory(false);
        if (PlayerSetting.isBackgroundOff()) mClock.stop();
        if (!isAudioOnly()) setStop(true);
    }

    @Override
    protected void onBackInvoked() {
        if (handleWebViewNavigation()) {
            return;
        } else if (handleDiscMenuBack() || isVisible(mBinding.control.getRoot())) {
            hideControl();
        } else if (isFullscreen() && !isLock()) {
            exitFullscreen();
        } else if (!isLock()) {
            mViewModel.stopSearch();
            if (isTaskRoot()) startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        metadataRequestToken++;
        MediaMetadataService.get().cancel(mMetadataTag);
        cancelStillsLoading();
        mCurrentVod = null;
        mCurrentMetadata = null;
        if (isFinishing()) SyncPlayManager.get().leave();
        SyncPlayManager.get().setHudEnabled(false);
        if (syncOverlay != null) syncOverlay.detach();
        if (syncHud != null) syncHud.detach();
        DanmakuApi.cancel();
        if (danmakuPlayer != null) {
            danmakuPlayer.release();
            danmakuPlayer = null;
        }
        if (mVod != null) mVod.releaseNativeSkip();
        if (skeletonAnimator != null) skeletonAnimator.cancel();
        mClock.release();
        saveHistory(true);
        Timer.get().reset(getPlaybackControlId());
        RefreshEvent.keep();
        App.removeCallbacks(mR1, mR2, mR3, mR4);
        super.onDestroy();
    }
}
