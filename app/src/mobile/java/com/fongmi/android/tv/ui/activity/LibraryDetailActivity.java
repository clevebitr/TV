package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.StaticLayout;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.bumptech.glide.Glide;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityLibraryDetailBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.library.LibraryItem;
import com.fongmi.android.tv.library.LibraryRepository;
import com.fongmi.android.tv.metadata.CastMember;
import com.fongmi.android.tv.metadata.EpisodeInfo;
import com.fongmi.android.tv.metadata.MatchConfidence;
import com.fongmi.android.tv.metadata.MediaMetadata;
import com.fongmi.android.tv.metadata.MediaMetadataService;
import com.github.catvod.utils.Task;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.fongmi.android.tv.ui.adapter.CastAdapter;
import com.fongmi.android.tv.ui.adapter.CommentAdapter;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.adapter.GenreAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.base.ViewType;
import com.fongmi.android.tv.ui.custom.MaxHeightRecyclerView;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.ui.dialog.MetadataScrapeDialog;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Infuse 风格影视库详情页：资料元数据、站点分集与现有播放器之间的独立展示层。 */
public class LibraryDetailActivity extends BaseActivity implements MetadataScrapeDialog.Listener {

    private static final int COMMENT_PREVIEW = 2;

    private ActivityLibraryDetailBinding mBinding;
    private SiteViewModel mViewModel;
    private GenreAdapter mGenreAdapter;
    private CastAdapter mCastAdapter;
    private EpisodeAdapter mEpisodeAdapter;
    private CommentAdapter mCommentAdapter;
    private final Object mMetadataTag = new Object();

    @Nullable
    private MediaMetadata mMetadata;
    @Nullable
    private History mHistory;
    @Nullable
    private Vod mDetailVod;
    private String mSiteKey = "";
    private String mVodId = "";
    private String mFallbackName = "";
    private String mFallbackPic = "";
    private String mSavedSitePic = "";
    private boolean mDetailLoading;
    private boolean mDetailFailed;
    private boolean mMetadataLoading;
    private boolean mMetadataSupplementing;
    private boolean mMetadataFailed;
    private boolean mMetadataUncertain;
    /** 用户在本页通过刮削面板改选过资料，站点分集晚到时不再触发自动补全覆盖选择结果。 */
    private boolean mMetadataManuallySelected;
    /** 是否已为本站点详情发起过元数据请求，避免站点结果与手动刷新各自触发重复加载。 */
    private boolean mMetadataRequested;
    @Nullable
    private List<String> mMetadataFailedSources;
    private int mMetadataToken;
    private int mEpisodeColumns = 3;
    private String mEpisodeSignature = "";
    private int mCastColumns;
    private String mSelectedFlagName = "";
    private boolean mOverviewExpanded;
    private boolean mOverviewCollapsible;
    private boolean mCommentsExpanded;
    private int mRestoreScrollY;
    private int mRestoreLeftScrollY;
    private boolean mScrollRestored;
    private int mToolbarHeight;
    private boolean mToolbarScrolled;

    public static void start(Activity activity, LibraryItem item) {
        Intent intent = new Intent(activity, LibraryDetailActivity.class);
        intent.putExtra("key", item.getSiteKey());
        intent.putExtra("id", item.getVodId());
        intent.putExtra("name", item.getTitle());
        intent.putExtra("pic", item.getPoster());
        activity.startActivity(intent);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityLibraryDetailBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        Intent intent = getIntent();
        mSiteKey = text(intent.getStringExtra("key"));
        mVodId = text(intent.getStringExtra("id"));
        mFallbackName = text(intent.getStringExtra("name"));
        mFallbackPic = text(intent.getStringExtra("pic"));
        if (savedInstanceState != null) {
            mOverviewExpanded = savedInstanceState.getBoolean("overview_expanded");
            mRestoreScrollY = savedInstanceState.getInt("scroll_y");
            mRestoreLeftScrollY = savedInstanceState.getInt("left_scroll_y");
            mSelectedFlagName = savedInstanceState.getString("selected_flag", "");
            mSavedSitePic = text(savedInstanceState.getString("site_pic"));
        }
        mHistory = History.find(getHistoryKey());
        mToolbarHeight = mBinding.toolbar.getLayoutParams().height;
        if (mToolbarHeight <= 0) mToolbarHeight = ResUtil.dp2px(56);
        setSupportActionBar(mBinding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("");
        }
        setRecyclerViews();
        bindSystemBars();
        bindScrollListeners();
        mBinding.play.setOnClickListener(view -> playCurrent());
        mBinding.metadataSelect.setOnClickListener(view -> showMetadataScrape());
        mBinding.refresh.setOnClickListener(view -> refresh());
        mBinding.posterStatus.setOnClickListener(view -> onMetadataStatusClick());
        mBinding.metadataStatusRow.setOnClickListener(view -> onMetadataStatusClick());
        mBinding.episodesStatus.setOnClickListener(view -> {
            if (!mDetailLoading) refresh();
        });
        mBinding.flagSelector.setOnClickListener(view -> showFlagDialog());
        mBinding.overviewToggle.setOnClickListener(view -> {
            mOverviewExpanded = !mOverviewExpanded;
            renderOverview();
        });
        mBinding.commentsToggle.setOnClickListener(view -> {
            mCommentsExpanded = !mCommentsExpanded;
            renderComments();
        });
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(this, this::onSiteResult);
        mMetadata = LibraryRepository.rememberedMetadata(getHistoryKey());
        if (mMetadata == null) {
            String peekKey = getHistoryKey();
            Vod peekVod = buildMetadataVod();
            // 本地资料缓存可能命中 Room，放到后台读取，避免首屏在主线程同步查库
            Task.execute(() -> {
                MediaMetadata cached = LibraryRepository.peekMetadata(peekKey, peekVod);
                App.post(() -> {
                    if (isFinishing() || isDestroyed() || cached == null || mMetadata != null || mMetadataRequested) return;
                    mMetadata = cached;
                    mMetadataLoading = false;
                    renderAll();
                    renderEpisodes();
                });
            });
        }
        mDetailLoading = true;
        // 站点详情返回前不发元数据请求，仅置加载态等待完整 Vod 后再加载，保证与播放页同口径
        mMetadataLoading = mMetadata == null && MediaMetadataSetting.isEnrichEnabled();
        renderAll();
        renderEpisodes();
        mViewModel.detailContent(mSiteKey, mVodId);
    }

    private void setRecyclerViews() {
        mBinding.genres.setLayoutManager(new LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
        mBinding.genres.setItemAnimator(null);
        mBinding.genres.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.genres.setAdapter(mGenreAdapter = new GenreAdapter());
        mBinding.castList.setItemAnimator(null);
        if (isWindowAtLeastMedium()) {
            mCastColumns = estimateCastColumns();
            mBinding.castList.setLayoutManager(new GridLayoutManager(this, mCastColumns));
            mBinding.castList.addItemDecoration(new SpaceItemDecoration(mCastColumns, 8));
        } else {
            mCastColumns = 0;
            mBinding.castList.setLayoutManager(new LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
            mBinding.castList.addItemDecoration(new SpaceItemDecoration(8));
        }
        mBinding.castList.setAdapter(mCastAdapter = new CastAdapter());
        mBinding.comments.setLayoutManager(new LinearLayoutManager(this));
        mBinding.comments.setItemAnimator(null);
        mBinding.comments.setAdapter(mCommentAdapter = new CommentAdapter());
        mEpisodeColumns = estimateEpisodeColumns();
        mBinding.episodes.setLayoutManager(new GridLayoutManager(this, mEpisodeColumns));
        mBinding.episodes.setAdapter(mEpisodeAdapter = new EpisodeAdapter(this::playEpisode, ViewType.GRID));
        if (mBinding.episodes instanceof MaxHeightRecyclerView maxHeight) maxHeight.setMaxHeight(ResUtil.dp2px(360));
        mBinding.episodes.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) updateEpisodeColumns();
        });
    }

    private void bindSystemBars() {
        ViewCompat.setOnApplyWindowInsetsListener(mBinding.getRoot(), (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            applySystemBars(bars);
            return insets;
        });
        ViewCompat.requestApplyInsets(mBinding.getRoot());
    }

    private void applySystemBars(Insets bars) {
        ViewGroup.LayoutParams toolbarParams = mBinding.toolbar.getLayoutParams();
        int toolbarHeight = mToolbarHeight + bars.top;
        if (toolbarParams.height != toolbarHeight) {
            toolbarParams.height = toolbarHeight;
            mBinding.toolbar.setLayoutParams(toolbarParams);
        }
        mBinding.toolbar.setPadding(bars.left, bars.top, bars.right, 0);
        if (mBinding.scroll.getPaddingBottom() != bars.bottom) mBinding.scroll.setPadding(0, 0, 0, bars.bottom);
        View leftScroll = findViewById(R.id.leftScroll);
        if (leftScroll != null && leftScroll.getPaddingBottom() != bars.bottom) leftScroll.setPadding(0, 0, 0, bars.bottom);
        View split = findViewById(R.id.split);
        if (split != null) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) split.getLayoutParams();
            int top = mToolbarHeight + bars.top;
            if (params.topMargin != top) {
                params.topMargin = top;
                split.setLayoutParams(params);
            }
        }
        View topSpacer = findViewById(R.id.topSpacer);
        if (topSpacer != null) {
            ViewGroup.LayoutParams params = topSpacer.getLayoutParams();
            int height = mToolbarHeight + bars.top + ResUtil.dp2px(32);
            if (params.height != height) {
                params.height = height;
                topSpacer.setLayoutParams(params);
            }
        }
    }

    private void bindScrollListeners() {
        mBinding.scroll.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (view, scrollX, scrollY, oldScrollX, oldScrollY) -> updateToolbarBackground(scrollY));
        View leftScroll = findViewById(R.id.leftScroll);
        if (leftScroll instanceof NestedScrollView scroll) {
            scroll.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (view, scrollX, scrollY, oldScrollX, oldScrollY) -> updateToolbarBackground(scrollY));
        }
    }

    private void updateToolbarBackground(int scrollY) {
        boolean scrolled = scrollY > ResUtil.dp2px(24);
        if (scrolled == mToolbarScrolled) return;
        mToolbarScrolled = scrolled;
        if (scrolled) mBinding.toolbar.setBackgroundResource(R.drawable.bg_library_toolbar);
        else mBinding.toolbar.setBackgroundColor(0x00000000);
        mBinding.toolbar.setElevation(scrolled ? ResUtil.dp2px(3) : 0f);
    }

    private String getHistoryKey() {
        return mSiteKey + AppDatabase.SYMBOL + mVodId + AppDatabase.SYMBOL + VodConfig.getCid();
    }

    @Override
    protected void onResume() {
        super.onResume();
        String before = historyState();
        History history = History.find(getHistoryKey());
        if (history != null) mHistory = history;
        boolean changed = !before.equals(historyState());
        renderAll();
        if (changed) renderEpisodes();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("overview_expanded", mOverviewExpanded);
        outState.putString("selected_flag", mSelectedFlagName);
        outState.putString("site_pic", mDetailVod == null ? mSavedSitePic : mDetailVod.getPic());
        if (mBinding != null) outState.putInt("scroll_y", mBinding.scroll.getScrollY());
        View leftScroll = findViewById(R.id.leftScroll);
        if (leftScroll != null) outState.putInt("left_scroll_y", leftScroll.getScrollY());
    }

    @Override
    protected void onDestroy() {
        mMetadataToken++;
        MediaMetadataService.get().cancel(mMetadataTag);
        super.onDestroy();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackInvoked();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void refresh() {
        mDetailLoading = true;
        mDetailFailed = false;
        renderEpisodes();
        mViewModel.detailContent(mSiteKey, mVodId);
        loadMetadata(true);
    }

    private void onSiteResult(@Nullable Result result) {
        mDetailLoading = false;
        if (result == null || result.getList().isEmpty()) {
            mDetailFailed = true;
            mDetailVod = null;
        } else {
            Vod vod = result.getVod();
            if (vod == null || vod.getId().isEmpty()) {
                mDetailFailed = true;
                mDetailVod = null;
            } else {
                try {
                    if (vod.getFlags().isEmpty()) vod.setFlags();
                } catch (Throwable ignored) {
                }
                mDetailVod = vod;
                mDetailFailed = false;
            }
        }
        renderAll();
        renderEpisodes();
        // 已有缓存资料时不再自动请求，避免重复调用接口与封面刷新；未命中时站点详情返回后用完整 Vod 加载一次，
        // 失败或无有效 Vod 时由 buildMetadataVod 回退弱 Vod
        if (mMetadata == null && !mMetadataManuallySelected && !mMetadataRequested && MediaMetadataSetting.isEnrichEnabled()) loadMetadata(false);
        restoreScrollIfNeeded();
    }

    private void loadMetadata(boolean forceRefresh) {
        if (!MediaMetadataSetting.isEnrichEnabled()) {
            mMetadataLoading = false;
            mMetadataFailed = false;
            updateMetadataStatus();
            return;
        }
        if (getDisplayTitle().isEmpty()) {
            mMetadataLoading = false;
            mMetadataFailed = false;
            updateMetadataStatus();
            return;
        }
        final int token = ++mMetadataToken;
        mMetadataRequested = true;
        mMetadataLoading = true;
        mMetadataSupplementing = false;
        mMetadataFailed = false;
        mMetadataFailedSources = null;
        updateMetadataStatus();
        Vod vod = buildMetadataVod();
        MediaMetadataService.Callback callback = new MediaMetadataService.Callback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata) {
                if (token != mMetadataToken || isFinishing() || isDestroyed()) return;
                if (metadata == null) return;
                mMetadata = metadata;
                mMetadataFailed = false;
                mMetadataFailedSources = null;
                LibraryRepository.rememberMetadata(getHistoryKey(), metadata);
                renderAll();
                renderEpisodes();
            }

            @Override
            public void onFailed(List<String> sources) {
                if (token != mMetadataToken || isFinishing() || isDestroyed()) return;
                mMetadataFailed = true;
                mMetadataFailedSources = sources == null ? null : new ArrayList<>(sources);
                mMetadataSupplementing = false;
                updateMetadataStatus();
            }

            @Override
            public void onSupplementing() {
                if (token != mMetadataToken || isFinishing() || isDestroyed()) return;
                mMetadataSupplementing = true;
                updateMetadataStatus();
            }

            @Override
            public void onSupplementFinished() {
                if (token != mMetadataToken || isFinishing() || isDestroyed()) return;
                mMetadataSupplementing = false;
                updateMetadataStatus();
            }

            @Override
            public void onComplete() {
                if (token != mMetadataToken || isFinishing() || isDestroyed()) return;
                mMetadataLoading = false;
                mMetadataSupplementing = false;
                renderAll();
                renderEpisodes();
                restoreScrollIfNeeded();
            }
        };
        if (forceRefresh) MediaMetadataService.get().refresh(vod, callback, mMetadataTag);
        else MediaMetadataService.get().load(vod, callback, mMetadataTag);
    }

    private Vod buildMetadataVod() {
        // 元数据查询备注使用历史原始内容，保留剧集信号；展示层仍用 cleanEpisode 清洗后的集名
        String historyRemarks = mHistory == null ? "" : text(mHistory.getVodRemarks());
        if (mDetailVod != null && !mDetailVod.getId().isEmpty()) {
            if (mDetailVod.getSite() == null) mDetailVod.setSite(VodConfig.get().getSite(mSiteKey));
            if (mDetailVod.getName().isEmpty()) mDetailVod.setName(getDisplayTitle());
            if (mDetailVod.getPic().isEmpty()) mDetailVod.setPic(getPlaybackPic());
            if (mDetailVod.getRemarks().isEmpty() && !historyRemarks.isEmpty()) mDetailVod.setRemarks(historyRemarks);
            return mDetailVod;
        }
        Vod vod = new Vod();
        vod.setId(mVodId);
        vod.setName(getDisplayTitle());
        vod.setPic(getPlaybackPic());
        if (!historyRemarks.isEmpty()) vod.setRemarks(historyRemarks);
        vod.setSite(VodConfig.get().getSite(mSiteKey));
        return vod;
    }

    private void onMetadataStatusClick() {
        if (mMetadataLoading || mMetadataSupplementing) return;
        if (mMetadataUncertain) {
            showMetadataScrape();
            return;
        }
        loadMetadata(true);
    }

    /** 刮削面板入口只在用户点击按钮时打开，不自动弹出打断当前展示。 */
    private void showMetadataScrape() {
        if (!MediaMetadataSetting.isEnrichEnabled()) return;
        MetadataScrapeDialog.create().vod(buildMetadataVod()).show(this);
    }

    private boolean acceptScrapeEvent(@Nullable Vod vod) {
        return vod != null && !isFinishing() && !isDestroyed();
    }

    @Override
    public void onScrapeStarted(@Nullable Vod vod) {
        if (!acceptScrapeEvent(vod) || !MediaMetadataSetting.isEnrichEnabled()) return;
        mMetadataToken++;
        MediaMetadataService.get().cancel(mMetadataTag);
        mMetadataManuallySelected = true;
        mMetadataRequested = true;
        mMetadataLoading = true;
        mMetadataSupplementing = false;
        mMetadataFailed = false;
        mMetadataFailedSources = null;
        updateMetadataStatus();
    }

    @Override
    public void onScrapeResult(@Nullable Vod vod, @NonNull MediaMetadata metadata) {
        if (!acceptScrapeEvent(vod)) return;
        mMetadata = metadata;
        mMetadataFailed = false;
        mMetadataFailedSources = null;
        String key = getHistoryKey();
        LibraryRepository.forgetMetadata(key);
        LibraryRepository.rememberMetadata(key, metadata);
        // 海报墙据新资料刷新卡片封面与标题，旧预取晚到时按仓库内最新资料丢弃
        RefreshEvent.history();
        renderAll();
        renderEpisodes();
    }

    @Override
    public void onScrapeSupplementing(@Nullable Vod vod, boolean supplementing) {
        if (!acceptScrapeEvent(vod)) return;
        mMetadataSupplementing = supplementing;
        updateMetadataStatus();
    }

    @Override
    public void onScrapeFailed(@Nullable Vod vod, @Nullable List<String> sources) {
        if (!acceptScrapeEvent(vod)) return;
        // 失败只更新提示，保留已展示的旧资料供再次刮削或刷新
        mMetadataLoading = false;
        mMetadataSupplementing = false;
        mMetadataFailed = true;
        mMetadataFailedSources = sources == null ? null : new ArrayList<>(sources);
        updateMetadataStatus();
    }

    @Override
    public void onScrapeCompleted(@Nullable Vod vod) {
        if (!acceptScrapeEvent(vod)) return;
        mMetadataLoading = false;
        mMetadataSupplementing = false;
        renderAll();
        renderEpisodes();
        restoreScrollIfNeeded();
    }

    private void playCurrent() {
        VideoActivity.start(this, mSiteKey, mVodId, getDisplayTitle(), getPlaybackPic());
    }

    private void playEpisode(Episode episode) {
        if (episode == null || episode.getName().isEmpty()) return;
        VideoActivity.start(this, mSiteKey, mVodId, getDisplayTitle(), getPlaybackPic(), episode.getName());
    }

    private String getPlaybackPic() {
        if (mHistory != null && !mHistory.getVodPic().isEmpty()) return mHistory.getVodPic();
        if (mDetailVod != null && !mDetailVod.getPic().isEmpty()) return mDetailVod.getPic();
        if (!mSavedSitePic.isEmpty()) return mSavedSitePic;
        return mFallbackPic;
    }

    private String getDisplayTitle() {
        String name = mHistory == null ? "" : text(mHistory.getVodName());
        if (!name.isEmpty()) return name;
        if (!mFallbackName.isEmpty()) return mFallbackName;
        if (mDetailVod != null && !mDetailVod.getName().isEmpty()) return mDetailVod.getName();
        return mMetadata == null ? "" : mMetadata.getTitle();
    }

    private void renderAll() {
        if (mBinding == null) return;
        String title = getDisplayTitle();
        String original = originalTitle(title);
        mBinding.title.setText(title);
        mBinding.originalTitle.setText(original);
        mBinding.originalTitle.setVisibility(TextUtils.isEmpty(original) ? View.GONE : View.VISIBLE);
        renderMetaLine();
        renderRating();
        renderPosterAndBackdrop(title);
        renderGenres();
        renderOverview();
        renderPeople();
        renderCast();
        renderComments();
        renderAttribution();
        renderPlayButton();
        updateMetadataStatus();
    }

    private void renderPlayButton() {
        if (mHistory == null) {
            mBinding.play.setText(R.string.play);
            return;
        }
        String episode = LibraryItem.cleanEpisode(mHistory.getVodRemarks());
        if (episode.isEmpty()) mBinding.play.setText(R.string.library_play_continue);
        else mBinding.play.setText(getString(R.string.library_play_continue_episode, episode));
    }

    private String originalTitle(String primary) {
        if (mMetadata == null) return "";
        String original = mMetadata.getOriginalTitle();
        if (original.isEmpty() || original.equalsIgnoreCase(primary)) return "";
        return original;
    }

    private void renderMetaLine() {
        boolean override = MediaMetadataSetting.isOverride();
        String year = pick(mDetailVod == null ? "" : mDetailVod.getYear(), mMetadata == null ? "" : mMetadata.getYear(), override);
        String area = pick(mDetailVod == null ? "" : mDetailVod.getArea(), mMetadata == null ? "" : mMetadata.getArea(), override);
        List<String> parts = new ArrayList<>();
        add(parts, year);
        add(parts, area);
        if (mMetadata != null) {
            if (mMetadata.getRuntimeMinutes() > 0) parts.add(getString(R.string.detail_runtime, mMetadata.getRuntimeMinutes()));
            add(parts, mMetadata.getContentRating());
        }
        String line = TextUtils.join(getString(R.string.metadata_candidate_separator), parts);
        mBinding.metaLine.setText(line);
        mBinding.metaLine.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        updateMetaSkeleton();
    }

    private void updateMetaSkeleton() {
        if (mBinding == null) return;
        boolean show = mMetadataLoading && MediaMetadataSetting.isEnrichEnabled()
                && text(mBinding.metaLine.getText().toString()).isEmpty();
        mBinding.metaSkeleton.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void renderRating() {
        Double rating = mMetadata == null ? null : mMetadata.getRating();
        if (rating == null) {
            mBinding.ratingRow.setVisibility(View.GONE);
            return;
        }
        mBinding.ratingValue.setText(String.format(Locale.US, "%.1f", rating));
        String source = text(mMetadata.getRatingSource());
        if (source.isEmpty()) source = text(mMetadata.getProvider());
        if (mMetadata.getRatingCount() > 0) {
            String count = getString(R.string.detail_rating_count, NumberFormat.getIntegerInstance().format(mMetadata.getRatingCount()));
            source = source.isEmpty() ? count : source + " · " + count;
        }
        mBinding.ratingSource.setText(source);
        mBinding.ratingSource.setVisibility(source.isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.ratingRow.setVisibility(View.VISIBLE);
    }

    private void renderPosterAndBackdrop(String title) {
        List<String> candidates = resolvePosterCandidates();
        ImgUtil.loadCandidates(title, candidates, mBinding.poster);
        String poster = candidates.isEmpty() ? "" : candidates.get(0);
        String backdrop = mMetadata != null && mMetadata.getBackdropUrl() != null ? mMetadata.getBackdropUrl() : poster;
        if (backdrop.isEmpty() || ImgUtil.getUrl(backdrop) == null) {
            Glide.with(this).clear(mBinding.backdrop);
            mBinding.backdrop.setImageDrawable(null);
        } else {
            Glide.with(this).load(ImgUtil.getUrl(backdrop)).centerCrop().into(mBinding.backdrop);
        }
    }

    private List<String> resolvePosterCandidates() {
        String sitePic = first(mDetailVod == null ? "" : mDetailVod.getPic(), mSavedSitePic, mFallbackPic, mHistory == null ? "" : text(mHistory.getVodPic()));
        String metadataPoster = mMetadata == null || mMetadata.getPosterUrl() == null ? "" : text(mMetadata.getPosterUrl());
        String backdrop = mMetadata == null || mMetadata.getBackdropUrl() == null ? "" : text(mMetadata.getBackdropUrl());
        List<String> result = new ArrayList<>(3);
        if (MediaMetadataSetting.isOverride()) {
            addCandidate(result, metadataPoster);
            addCandidate(result, sitePic);
            addCandidate(result, backdrop);
        } else {
            addCandidate(result, sitePic);
            addCandidate(result, metadataPoster);
            addCandidate(result, backdrop);
        }
        return result;
    }

    private String resolvePoster() {
        List<String> candidates = resolvePosterCandidates();
        return candidates.isEmpty() ? "" : candidates.get(0);
    }

    private static void addCandidate(List<String> result, String url) {
        if (url != null && !url.trim().isEmpty() && !result.contains(url.trim())) result.add(url.trim());
    }

    private void renderGenres() {
        mGenreAdapter.addAll(mMetadata == null ? null : mMetadata.getGenres());
        mBinding.genresSection.setVisibility(mGenreAdapter.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void renderOverview() {
        boolean override = MediaMetadataSetting.isOverride();
        String overview = pick(mDetailVod == null ? "" : text(mDetailVod.getContent()), mMetadata == null ? "" : text(mMetadata.getOverview()), override);
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        boolean hasOverview = !overview.isEmpty();
        boolean loading = mMetadataLoading && enrich && !hasOverview;
        mBinding.overview.setText(overview);
        mBinding.overview.setMaxLines(mOverviewExpanded ? Integer.MAX_VALUE : 4);
        mBinding.overview.setVisibility(hasOverview ? View.VISIBLE : View.GONE);
        mBinding.overviewSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        mBinding.overviewEmpty.setVisibility(!hasOverview && !loading && enrich ? View.VISIBLE : View.GONE);
        mBinding.overviewSection.setVisibility(hasOverview || loading || enrich ? View.VISIBLE : View.GONE);
        mBinding.overview.setTag(overview);
        if (hasOverview) {
            mBinding.overview.post(() -> updateOverviewToggle(overview));
        } else {
            mOverviewCollapsible = false;
            mBinding.overviewToggle.setVisibility(View.GONE);
        }
    }

    private void updateOverviewToggle(String overview) {
        if (mBinding == null || !TextUtils.equals(overview, String.valueOf(mBinding.overview.getTag()))) return;
        if (TextUtils.isEmpty(overview)) return;
        int width = mBinding.overview.getWidth() - mBinding.overview.getTotalPaddingLeft() - mBinding.overview.getTotalPaddingRight();
        boolean collapsible = width > 0 && isOverviewCollapsible(overview, width);
        mOverviewCollapsible = collapsible;
        mBinding.overview.setMaxLines(mOverviewExpanded ? Integer.MAX_VALUE : 4);
        mBinding.overviewToggle.setVisibility(collapsible ? View.VISIBLE : View.GONE);
        mBinding.overviewToggle.setText(mOverviewExpanded ? R.string.library_collapse : R.string.library_expand);
    }

    private boolean isOverviewCollapsible(String overview, int width) {
        if (overview.isEmpty()) return false;
        StaticLayout layout = StaticLayout.Builder.obtain(overview, 0, overview.length(), mBinding.overview.getPaint(), width)
                .setIncludePad(mBinding.overview.getIncludeFontPadding())
                .setLineSpacing(mBinding.overview.getLineSpacingExtra(), mBinding.overview.getLineSpacingMultiplier())
                .build();
        return layout.getLineCount() > 4;
    }

    private void renderPeople() {
        boolean override = MediaMetadataSetting.isOverride();
        String director = pick(mDetailVod == null ? "" : text(mDetailVod.getDirector()), mMetadata == null ? "" : join(mMetadata.getDirectors()), override);
        boolean hasDirector = !director.isEmpty();
        if (hasDirector) mBinding.director.setText(getString(R.string.detail_director, director));
        mBinding.director.setVisibility(hasDirector ? View.VISIBLE : View.GONE);

        boolean useCast = shouldUseCastList();
        String actor = useCast ? "" : sanitizeActor(mDetailVod == null ? "" : mDetailVod.getActor());
        boolean hasActor = !actor.isEmpty();
        if (hasActor) mBinding.actor.setText(getString(R.string.detail_actor, actor));
        mBinding.actor.setVisibility(hasActor ? View.VISIBLE : View.GONE);
        mBinding.infoSection.setVisibility(hasDirector || hasActor ? View.VISIBLE : View.GONE);
    }

    private boolean shouldUseCastList() {
        if (mMetadata == null || mMetadata.getCast().isEmpty()) return false;
        String siteActor = sanitizeActor(mDetailVod == null ? "" : mDetailVod.getActor());
        return MediaMetadataSetting.isOverride() || siteActor.isEmpty();
    }

    private void renderCast() {
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        boolean loading = mMetadataLoading && enrich;
        boolean hasSiteActor = !sanitizeActor(mDetailVod == null ? "" : mDetailVod.getActor()).isEmpty();
        if (!shouldUseCastList()) {
            mCastAdapter.addAll(null);
            mBinding.castList.setVisibility(View.GONE);
            mBinding.castSkeleton.setVisibility(View.GONE);
            mBinding.castEmpty.setVisibility(View.GONE);
            if (hasSiteActor) {
                mBinding.castSection.setVisibility(View.GONE);
            } else if (loading) {
                mBinding.castSkeleton.setVisibility(View.VISIBLE);
                mBinding.castSection.setVisibility(View.VISIBLE);
            } else if (enrich) {
                mBinding.castEmpty.setVisibility(View.VISIBLE);
                mBinding.castSection.setVisibility(View.VISIBLE);
            } else {
                mBinding.castSection.setVisibility(View.GONE);
            }
            return;
        }
        List<CastMember> cast = mMetadata.getCast();
        int max = mCastColumns > 0 ? mCastColumns * 2 : 12;
        mCastAdapter.addAll(cast.size() > max ? cast.subList(0, max) : cast);
        mBinding.castList.setVisibility(View.VISIBLE);
        mBinding.castSkeleton.setVisibility(View.GONE);
        mBinding.castEmpty.setVisibility(View.GONE);
        mBinding.castSection.setVisibility(View.VISIBLE);
    }

    private void renderComments() {
        mCommentAdapter.addAll(mMetadata == null ? null : mMetadata.getComments());
        boolean enrich = MediaMetadataSetting.isEnrichEnabled();
        boolean loading = mMetadataLoading && enrich;
        boolean hasComments = !mCommentAdapter.isEmpty();
        if (hasComments) {
            mBinding.commentsSection.setVisibility(View.VISIBLE);
            mBinding.comments.setVisibility(View.VISIBLE);
            mBinding.commentsSkeleton.setVisibility(View.GONE);
            mBinding.commentsEmpty.setVisibility(View.GONE);
            boolean collapsible = mCommentAdapter.total() > COMMENT_PREVIEW;
            if (!collapsible) mCommentsExpanded = false;
            mCommentAdapter.setLimit(mCommentsExpanded ? 0 : COMMENT_PREVIEW);
            mBinding.commentsToggle.setVisibility(collapsible ? View.VISIBLE : View.GONE);
            mBinding.commentsToggle.setText(mCommentsExpanded ? R.string.detail_comments_collapse : R.string.detail_comments_expand);
            return;
        }
        mBinding.comments.setVisibility(View.GONE);
        mBinding.commentsToggle.setVisibility(View.GONE);
        mBinding.commentsSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        mBinding.commentsEmpty.setVisibility(!loading && enrich ? View.VISIBLE : View.GONE);
        mBinding.commentsSection.setVisibility(loading || enrich ? View.VISIBLE : View.GONE);
    }

    private void renderAttribution() {
        String attribution = mMetadata == null ? "" : text(mMetadata.getAttribution());
        mBinding.attribution.setText(attribution);
        mBinding.attribution.setVisibility(attribution.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateMetadataStatus() {
        updateMetaSkeleton();
        boolean enrichEnabled = MediaMetadataSetting.isEnrichEnabled();
        mMetadataUncertain = false;
        // 补全关闭时数据层 select 不会生效，改选入口随之隐藏，避免无效点击
        mBinding.metadataSelect.setVisibility(enrichEnabled ? View.VISIBLE : View.GONE);
        if (!enrichEnabled) {
            mBinding.posterStatus.setVisibility(View.GONE);
            mBinding.metadataStatusRow.setVisibility(View.GONE);
            return;
        }
        if (mMetadata == null) {
            if (mMetadataLoading) {
                mBinding.posterStatus.setVisibility(View.VISIBLE);
                mBinding.posterStatusProgress.setVisibility(View.VISIBLE);
                mBinding.posterStatusText.setText(R.string.metadata_status_loading);
                mBinding.posterStatus.setClickable(false);
                mBinding.metadataStatusRow.setVisibility(View.GONE);
                return;
            }
            CharSequence text = mMetadataFailed ? metadataFailureText() : getText(R.string.metadata_status_not_found_retry);
            if (!resolvePosterCandidates().isEmpty()) {
                mBinding.posterStatus.setVisibility(View.GONE);
                showMetadataStatusRow(text, false, true);
            } else {
                mBinding.metadataStatusRow.setVisibility(View.GONE);
                mBinding.posterStatus.setVisibility(View.VISIBLE);
                mBinding.posterStatusProgress.setVisibility(View.GONE);
                mBinding.posterStatusText.setText(text);
                mBinding.posterStatus.setClickable(true);
            }
            return;
        }
        if (mMetadataLoading || mMetadataSupplementing) {
            mBinding.posterStatus.setVisibility(View.VISIBLE);
            mBinding.posterStatusProgress.setVisibility(View.VISIBLE);
            mBinding.posterStatusText.setText(mMetadataSupplementing ? R.string.metadata_status_supplementing : R.string.metadata_status_refreshing);
            mBinding.posterStatus.setClickable(false);
        } else {
            mBinding.posterStatus.setVisibility(View.GONE);
        }
        if (mMetadataLoading) {
            showMetadataStatusRow(mMetadataSupplementing ? R.string.metadata_status_supplementing : R.string.metadata_status_refreshing, true, false);
        } else if (mMetadataSupplementing) {
            showMetadataStatusRow(R.string.metadata_status_supplementing, true, false);
        } else if (mMetadataFailed) {
            showMetadataStatusRow(metadataFailureText(), false, true);
        } else if (mMetadata != null && mMetadata.getMatchConfidence() == MatchConfidence.MEDIUM) {
            mMetadataUncertain = true;
            showMetadataStatusRow(R.string.metadata_match_uncertain, false, true);
        } else {
            mBinding.metadataStatusRow.setVisibility(View.GONE);
        }
    }

    /** 失败来源非空时列出具体来源，否则只提示补全失败，与播放页失败文案一致。 */
    private CharSequence metadataFailureText() {
        if (mMetadataFailedSources == null || mMetadataFailedSources.isEmpty()) return getText(R.string.metadata_status_retry_failed);
        return getString(R.string.metadata_status_failed_sources, TextUtils.join(getString(R.string.metadata_list_separator), mMetadataFailedSources));
    }

    private void showMetadataStatusRow(int textRes, boolean progress, boolean clickable) {
        showMetadataStatusRow(getText(textRes), progress, clickable);
    }

    private void showMetadataStatusRow(CharSequence text, boolean progress, boolean clickable) {
        mBinding.metadataStatusRow.setVisibility(View.VISIBLE);
        mBinding.metadataStatusProgress.setVisibility(progress ? View.VISIBLE : View.GONE);
        mBinding.metadataStatus.setText(text);
        mBinding.metadataStatusRow.setClickable(clickable);
    }

    private void renderEpisodes() {
        if (mBinding == null) return;
        if (mDetailVod == null) {
            mEpisodeSignature = "";
            mBinding.episodes.setVisibility(View.GONE);
            mBinding.episodesStatus.setVisibility(View.VISIBLE);
            mBinding.episodesStatus.setText(mDetailLoading ? R.string.library_episodes_loading : R.string.library_episodes_failed);
            mBinding.flagSelector.setVisibility(View.GONE);
            mBinding.episodesStatus.setClickable(!mDetailLoading);
            return;
        }
        Flag flag = pickFlag(mDetailVod.getFlags());
        if (flag == null || flag.getEpisodes().isEmpty()) {
            mEpisodeSignature = "";
            mBinding.episodes.setVisibility(View.GONE);
            mBinding.episodesStatus.setVisibility(View.VISIBLE);
            mBinding.episodesStatus.setText(mDetailFailed ? R.string.library_episodes_failed : R.string.library_episodes_empty);
            mBinding.episodesStatus.setClickable(!mDetailLoading);
            mBinding.flagSelector.setVisibility(View.GONE);
            return;
        }
        List<Flag> validFlags = validFlags(mDetailVod.getFlags());
        mBinding.flagSelector.setVisibility(validFlags.size() > 1 ? View.VISIBLE : View.GONE);
        mBinding.flagSelector.setText(flag.getShow() + " ▾");
        List<Episode> episodes = flag.getEpisodes();
        Map<Integer, EpisodeInfo> stills = new HashMap<>();
        if (mMetadata != null) for (EpisodeInfo info : mMetadata.getEpisodes()) stills.put(info.getNumber(), info);
        String currentFlag = mHistory == null ? "" : mHistory.getVodFlag();
        String currentName = mHistory == null ? "" : mHistory.getVodRemarks();
        String currentUrl = mHistory == null ? "" : mHistory.getEpisodeUrl();
        boolean sameFlag = currentFlag.isEmpty() || currentFlag.equals(flag.getFlag());
        int selectedIndex = sameFlag ? findSelectedEpisode(flag, episodes, currentName, currentUrl) : -1;
        for (int i = 0; i < episodes.size(); i++) {
            Episode episode = episodes.get(i);
            int number = episode.getNumber() > 0 ? episode.getNumber() : i + 1;
            EpisodeInfo info = stills.get(number);
            episode.setStill(info == null ? null : info.getStillUrl());
            episode.setTitle(info == null ? "" : info.getTitle());
            episode.setSelected(i == selectedIndex);
        }
        mBinding.episodesStatus.setVisibility(View.GONE);
        mBinding.episodesStatus.setClickable(false);
        mBinding.episodes.setVisibility(View.VISIBLE);
        String signature = episodeSignature(flag, episodes, selectedIndex);
        if (!signature.equals(mEpisodeSignature)) {
            mEpisodeSignature = signature;
            mEpisodeAdapter.addAll(episodes);
        }
        updateEpisodeColumns();
    }

    /** 元数据多个回调会重复触发刷新，内容未变时跳过重建列表，避免已显示的剧照被清掉重排。 */
    private static String episodeSignature(Flag flag, List<Episode> episodes, int selectedIndex) {
        StringBuilder builder = new StringBuilder(flag.getFlag()).append('|').append(selectedIndex).append('|').append(episodes.size());
        for (Episode episode : episodes) {
            builder.append('\u0002').append(episode.getName()).append('\u0001').append(episode.getStill()).append('\u0001').append(episode.getTitle()).append('\u0001').append(episode.isSelected());
        }
        return builder.toString();
    }

    private int findSelectedEpisode(Flag flag, List<Episode> episodes, String currentName, String currentUrl) {
        if (!currentUrl.isEmpty()) {
            for (int i = 0; i < episodes.size(); i++) if (currentUrl.equals(episodes.get(i).getUrl())) return i;
        }
        if (!currentName.isEmpty()) {
            Episode found = flag.findByName(currentName);
            if (found != null) return episodes.indexOf(found);
        }
        return -1;
    }

    private List<Flag> validFlags(List<Flag> flags) {
        List<Flag> result = new ArrayList<>();
        for (Flag flag : flags) if (!flag.getEpisodes().isEmpty()) result.add(flag);
        return result;
    }

    @Nullable
    private Flag pickFlag(List<Flag> flags) {
        Flag first = null;
        Flag historyFlag = null;
        for (Flag flag : flags) {
            if (flag.getEpisodes().isEmpty()) continue;
            if (!mSelectedFlagName.isEmpty() && flag.getFlag().equals(mSelectedFlagName)) return flag;
            if (mHistory != null && flag.getFlag().equals(mHistory.getVodFlag())) historyFlag = flag;
            if (first == null) first = flag;
        }
        return historyFlag != null ? historyFlag : first;
    }

    private void showFlagDialog() {
        if (mDetailVod == null) return;
        List<Flag> flags = validFlags(mDetailVod.getFlags());
        if (flags.size() <= 1) return;
        String[] names = new String[flags.size()];
        int selected = 0;
        Flag current = pickFlag(mDetailVod.getFlags());
        for (int i = 0; i < flags.size(); i++) {
            names[i] = flags.get(i).getShow();
            if (current != null && flags.get(i).getFlag().equals(current.getFlag())) selected = i;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.detail_flag)
                .setSingleChoiceItems(names, selected, (dialog, which) -> {
                    mSelectedFlagName = flags.get(which).getFlag();
                    dialog.dismiss();
                    renderEpisodes();
                })
                .show();
    }

    private boolean isSplitLayout() {
        return findViewById(R.id.leftScroll) != null;
    }

    private int estimateEpisodeColumns() {
        int widthDp = Math.max(1, getWindowWidthDp());
        int availableDp = isSplitLayout() ? Math.round(widthDp * 0.58f) - 32 : widthDp - 24;
        int widthPx = Math.round(Math.max(1, availableDp) * getResources().getDisplayMetrics().density);
        return calculateEpisodeColumns(widthPx);
    }

    private int estimateCastColumns() {
        int widthDp = Math.max(1, getWindowWidthDp());
        float availableDp = isSplitLayout() ? widthDp * 0.58f - 32f : widthDp - 32f;
        return Math.max(4, Math.min(6, Math.round(availableDp / 96f)));
    }

    private int calculateEpisodeColumns(int widthPx) {
        return Math.max(2, Math.min(6, Math.round(widthPx / (float) ResUtil.dp2px(118))));
    }

    private void updateEpisodeColumns() {
        int width = mBinding.episodes.getWidth();
        if (width <= 0) return;
        int columns = calculateEpisodeColumns(width);
        if (columns == mEpisodeColumns) return;
        mEpisodeColumns = columns;
        if (mBinding.episodes.getLayoutManager() instanceof GridLayoutManager manager) manager.setSpanCount(columns);
    }

    private void restoreScrollIfNeeded() {
        if (mScrollRestored || mBinding == null || mDetailLoading) return;
        mScrollRestored = true;
        if (mRestoreScrollY > 0) mBinding.scroll.post(() -> {
            if (mBinding != null) mBinding.scroll.scrollTo(0, mRestoreScrollY);
        });
        View leftScroll = findViewById(R.id.leftScroll);
        if (leftScroll != null && mRestoreLeftScrollY > 0) leftScroll.post(() -> leftScroll.scrollTo(0, mRestoreLeftScrollY));
    }

    private String historyState() {
        if (mHistory == null) return "";
        return text(mHistory.getVodFlag()) + "|" + text(mHistory.getVodRemarks()) + "|" + text(mHistory.getEpisodeUrl());
    }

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

    private static String pick(String siteValue, String metadataValue, boolean override) {
        String site = text(siteValue);
        String meta = text(metadataValue);
        if (meta.isEmpty()) return site;
        if (site.isEmpty()) return meta;
        return override ? meta : site;
    }

    private static void add(List<String> parts, String value) {
        if (value != null && !value.trim().isEmpty()) parts.add(value.trim());
    }

    private static String join(List<String> values) {
        if (values == null || values.isEmpty()) return "";
        List<String> items = new ArrayList<>();
        for (String value : values) add(items, value);
        return TextUtils.join(" / ", items);
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
