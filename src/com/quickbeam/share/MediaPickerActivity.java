package com.quickbeam.share;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Modern tabbed media & file picker for «أبو هيبة سندر»:
 *   - 3-column rounded thumbnail GridView for Photos & Videos tabs
 *   - Smooth ViewHolder ListView for All / Audio / Docs / APK
 *   - IBM Plex Sans Arabic typography & cohesive Teal light/dark theme
 *   - Embedded search bar with clear button, Select All, Full-Folder picker, System fallback
 */
public class MediaPickerActivity extends Activity {

    public static final String EXTRA_SELECTED_URIS = "selected_uris";
    public static final String EXTRA_INITIAL_TAB = "initial_tab";

    public static final int TAB_ALL = 0;
    public static final int TAB_IMAGES = 1;
    public static final int TAB_VIDEOS = 2;
    public static final int TAB_AUDIO = 3;
    public static final int TAB_DOCS = 4;
    public static final int TAB_APK = 5;

    private static final int REQ_MEDIA_PERM = 501;
    private static final int REQ_PICK_FOLDER = 502;
    private static final int REQ_SYS_PICKER = 503;

    private static final String[] TAB_LABELS = {"الكل", "صور", "فيديو", "صوت", "مستندات", "APK"};
    private static final int[] TAB_ICONS = {
            R.drawable.ic_folder, R.drawable.ic_photo, R.drawable.ic_video,
            R.drawable.ic_audio, R.drawable.ic_doc, R.drawable.ic_apps
    };

    private static final class MediaItem {
        final Uri uri;
        final String name;
        final long size;
        final String mime;
        final int category;
        final long dateMs;

        MediaItem(Uri uri, String name, long size, String mime, int category, long dateMs) {
            this.uri = uri;
            this.name = name != null ? name : "file";
            this.size = Math.max(0L, size);
            this.mime = mime != null ? mime : "application/octet-stream";
            this.category = category;
            this.dateMs = dateMs;
        }
    }

    private boolean isDarkTheme;
    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder, cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimaryDeep, cPrimarySoft, cBlue, cBlueSoft, cWarning, cDanger;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService loadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(90);

    private int currentTab = TAB_ALL;
    private String searchQuery = "";
    private final List<MediaItem> allItems = new ArrayList<>();
    private final List<MediaItem> visibleItems = new ArrayList<>();
    private final Set<Uri> selectedUris = new LinkedHashSet<>();

    private LinearLayout tabsRow;
    private ListView listView;
    private GridView gridView;
    private ProgressBar loadingBar;
    private TextView emptyTv;
    private TextView confirmBtn;
    private TextView selectedSummaryTv;
    private TextView selectAllBtn;
    private MediaListAdapter listAdapter;
    private MediaGridAdapter gridAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentTab = getIntent().getIntExtra(EXTRA_INITIAL_TAB, TAB_ALL);
        loadThemeColors();
        buildUi();
        getWindow().getDecorView().post(() ->
                UiHelper.applySystemBars(MediaPickerActivity.this, cBgSurface, cBgSurface, isDarkTheme));
        if (hasMediaPermission()) {
            loadAllMediaAsync();
        } else {
            requestMediaPermissions();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        loadExec.shutdownNow();
        thumbExec.shutdownNow();
    }

    private void loadThemeColors() {
        int themeMode = getSharedPreferences("quickbeam_prefs", MODE_PRIVATE).getInt("theme_mode", 0);
        if (themeMode == 1) isDarkTheme = false;
        else if (themeMode == 2) isDarkTheme = true;
        else isDarkTheme = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;

        if (isDarkTheme) {
            cBgScreen = Color.parseColor("#070D14");
            cBgSurface = Color.parseColor("#101924");
            cBgSurfaceAlt = Color.parseColor("#182534");
            cBorder = Color.parseColor("#1E2E40");
            cTextPrimary = Color.parseColor("#F1F5F9");
            cTextSecondary = Color.parseColor("#CBD5E1");
            cTextMuted = Color.parseColor("#94A3B8");
            cPrimary = Color.parseColor("#2DD4BF");
            cPrimaryDeep = Color.parseColor("#0D9488");
            cPrimarySoft = Color.parseColor("#0B3433");
            cBlue = Color.parseColor("#38BDF8");
            cBlueSoft = Color.parseColor("#0E2D45");
            cWarning = Color.parseColor("#FBBF24");
            cDanger = Color.parseColor("#FB7185");
        } else {
            cBgScreen = Color.parseColor("#F4F7F8");
            cBgSurface = Color.parseColor("#FFFFFF");
            cBgSurfaceAlt = Color.parseColor("#EBF1F2");
            cBorder = Color.parseColor("#E2E8F0");
            cTextPrimary = Color.parseColor("#0F172A");
            cTextSecondary = Color.parseColor("#334155");
            cTextMuted = Color.parseColor("#64748B");
            cPrimary = Color.parseColor("#0D9488");
            cPrimaryDeep = Color.parseColor("#0F766E");
            cPrimarySoft = Color.parseColor("#CCFBF1");
            cBlue = Color.parseColor("#0284C7");
            cBlueSoft = Color.parseColor("#E0F2FE");
            cWarning = Color.parseColor("#D97706");
            cDanger = Color.parseColor("#E11D48");
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBgScreen);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int t, b, l, r;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sb = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                t = sb.top; b = sb.bottom; l = sb.left; r = sb.right;
            } else {
                t = insets.getSystemWindowInsetTop();
                b = insets.getSystemWindowInsetBottom();
                l = insets.getSystemWindowInsetLeft();
                r = insets.getSystemWindowInsetRight();
            }
            v.setPadding(l, t, r, b);
            return insets;
        });

        // Header
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setBackgroundColor(cBgSurface);
        hdr.setPadding(dp(14), dp(12), dp(14), dp(10));

        ImageView closeBtn = UiHelper.makeIconButton(this, R.drawable.ic_close, cTextPrimary, cBgSurfaceAlt, 38, v -> finish());
        hdr.addView(closeBtn);

        TextView title = UiHelper.makeText(this, "اختيار الملفات", cTextPrimary, 18, UiHelper.WEIGHT_BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.setMarginStart(dp(10));
        hdr.addView(title, tLp);

        LinearLayout folderBtn = makeMiniActionChip("مجلد", R.drawable.ic_folder, cPrimarySoft, cPrimary);
        folderBtn.setOnClickListener(v -> launchFolderPicker());
        hdr.addView(folderBtn);

        LinearLayout sysBtn = makeMiniActionChip("متصفح", R.drawable.ic_doc, cBlueSoft, cBlue);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.setMarginStart(dp(6));
        sysBtn.setOnClickListener(v -> launchSystemFilePicker());
        hdr.addView(sysBtn, sLp);

        root.addView(hdr);

        // Category tabs (horizontal scroll)
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setBackgroundColor(cBgSurface);
        tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setPadding(dp(14), dp(2), dp(14), dp(12));
        hsv.addView(tabsRow);
        root.addView(hsv);
        renderTabs();

        View hdrDiv = new View(this);
        hdrDiv.setBackgroundColor(cBorder);
        root.addView(hdrDiv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Embedded search + Select All row
        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setGravity(Gravity.CENTER_VERTICAL);
        toolRow.setPadding(dp(14), dp(10), dp(14), dp(8));

        LinearLayout searchBar = UiHelper.makeSearchBar(
                this, "بحث في أسماء الملفات...",
                cBgSurface, cBorder, cTextPrimary, cTextMuted, cPrimary,
                q -> {
                    searchQuery = q.trim().toLowerCase(Locale.US);
                    applyFilter();
                });
        toolRow.addView(searchBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selectAllBtn = UiHelper.makeText(this, "تحديد الكل", cPrimary, 12, UiHelper.WEIGHT_SEMIBOLD);
        selectAllBtn.setGravity(Gravity.CENTER);
        selectAllBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        selectAllBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 45), dp(12)));
        LinearLayout.LayoutParams saLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saLp.setMarginStart(dp(8));
        selectAllBtn.setOnClickListener(v -> toggleSelectAllVisible());
        toolRow.addView(selectAllBtn, saLp);

        root.addView(toolRow);

        loadingBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loadingBar.setIndeterminate(true);
        loadingBar.setIndeterminateTintList(ColorStateList.valueOf(cPrimary));
        loadingBar.setVisibility(View.VISIBLE);
        root.addView(loadingBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Main content container (swaps smoothly between GridView and ListView)
        FrameLayout contentBox = new FrameLayout(this);

        emptyTv = UiHelper.makeText(this, "", cTextMuted, 13.5f, UiHelper.WEIGHT_REGULAR);
        emptyTv.setGravity(Gravity.CENTER);
        emptyTv.setLineSpacing(dp(4), 1f);
        emptyTv.setPadding(dp(28), dp(48), dp(28), dp(48));
        emptyTv.setVisibility(View.GONE);
        contentBox.addView(emptyTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        listAdapter = new MediaListAdapter();
        listView = new ListView(this);
        listView.setAdapter(listAdapter);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setPadding(dp(14), dp(2), dp(14), dp(12));
        listView.setClipToPadding(false);
        listView.setSelector(android.R.color.transparent);
        listView.setOnItemClickListener((parent, view, position, id) -> togglePosition(position));
        contentBox.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        gridAdapter = new MediaGridAdapter();
        gridView = new GridView(this);
        gridView.setNumColumns(3);
        gridView.setHorizontalSpacing(dp(6));
        gridView.setVerticalSpacing(dp(6));
        gridView.setPadding(dp(14), dp(4), dp(14), dp(14));
        gridView.setClipToPadding(false);
        gridView.setSelector(android.R.color.transparent);
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setAdapter(gridAdapter);
        gridView.setVisibility(View.GONE);
        gridView.setOnItemClickListener((parent, view, position, id) -> togglePosition(position));
        contentBox.addView(gridView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(contentBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Sticky bottom confirm bar
        View botDiv = new View(this);
        botDiv.setBackgroundColor(cBorder);
        root.addView(botDiv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundColor(cBgSurface);
        bottom.setPadding(dp(14), dp(10), dp(14), dp(12));
        UiHelper.applySoftElevation(bottom, this, 6f, isDarkTheme);

        LinearLayout summaryCol = new LinearLayout(this);
        summaryCol.setOrientation(LinearLayout.VERTICAL);
        selectedSummaryTv = UiHelper.makeText(this, "لم يتم تحديد ملفات", cTextMuted, 12, UiHelper.WEIGHT_MEDIUM);
        summaryCol.addView(selectedSummaryTv);

        TextView clearBtn = UiHelper.makeText(this, "مسح التحديد", cDanger, 12, UiHelper.WEIGHT_SEMIBOLD);
        clearBtn.setPadding(0, dp(3), dp(8), dp(2));
        clearBtn.setOnClickListener(v -> {
            selectedUris.clear();
            refreshAdapters();
            updateBottomBar();
            updateSelectAllLabel();
        });
        summaryCol.addView(clearBtn);
        bottom.addView(summaryCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        confirmBtn = UiHelper.makeText(this, "اختر ملفات", Color.WHITE, 14, UiHelper.WEIGHT_BOLD);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setPadding(dp(22), dp(12), dp(22), dp(12));
        confirmBtn.setBackground(UiHelper.rippleGradientRoundRect(
                isDarkTheme ? cPrimaryDeep : cPrimary,
                isDarkTheme ? cPrimary : cPrimaryDeep,
                UiHelper.withAlpha(Color.WHITE, 55), dp(14),
                GradientDrawable.Orientation.TL_BR));
        confirmBtn.setOnClickListener(v -> returnSelectedAndFinish());
        bottom.addView(confirmBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(bottom);
        setContentView(root);
        updateBottomBar();
    }

    private LinearLayout makeMiniActionChip(String label, int iconRes, int bg, int fg) {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(10), dp(7), dp(10), dp(7));
        chip.setBackground(UiHelper.rippleRoundRect(bg, UiHelper.withAlpha(fg, 40), dp(12)));
        ImageView iv = UiHelper.makeIcon(this, iconRes, fg, 15);
        chip.addView(iv);
        TextView tv = UiHelper.makeText(this, label, fg, 12, UiHelper.WEIGHT_SEMIBOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(5));
        chip.addView(tv, lp);
        return chip;
    }

    private boolean isGridMode() {
        return currentTab == TAB_IMAGES || currentTab == TAB_VIDEOS;
    }

    private void togglePosition(int position) {
        if (position < 0 || position >= visibleItems.size()) return;
        MediaItem mi = visibleItems.get(position);
        if (selectedUris.contains(mi.uri)) selectedUris.remove(mi.uri);
        else selectedUris.add(mi.uri);
        refreshAdapters();
        updateBottomBar();
        updateSelectAllLabel();
    }

    private void refreshAdapters() {
        if (isGridMode()) gridAdapter.notifyDataSetChanged();
        else listAdapter.notifyDataSetChanged();
    }

    private void renderTabs() {
        tabsRow.removeAllViews();
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            boolean active = currentTab == idx;
            LinearLayout pill = new LinearLayout(this);
            pill.setOrientation(LinearLayout.HORIZONTAL);
            pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setPadding(dp(12), dp(7), dp(12), dp(7));
            int fg = active ? Color.WHITE : cTextSecondary;
            pill.setBackground(UiHelper.rippleRoundRectBorder(
                    active ? (isDarkTheme ? cPrimaryDeep : cPrimary) : cBgSurfaceAlt,
                    active ? (isDarkTheme ? cPrimary : cPrimary) : cBorder,
                    dp(1), UiHelper.withAlpha(cPrimary, 45), dp(99)));
            pill.addView(UiHelper.makeIcon(this, TAB_ICONS[i], fg, 15));
            TextView tv = UiHelper.makeText(this, TAB_LABELS[i], fg, 12.5f,
                    active ? UiHelper.WEIGHT_BOLD : UiHelper.WEIGHT_MEDIUM);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.setMarginStart(dp(5));
            pill.addView(tv, tLp);
            pill.setOnClickListener(v -> {
                if (currentTab == idx) return;
                currentTab = idx;
                renderTabs();
                applyFilter();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < TAB_LABELS.length - 1) lp.setMarginEnd(dp(8));
            tabsRow.addView(pill, lp);
        }
    }

    private boolean hasMediaPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMediaPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO
            }, REQ_MEDIA_PERM);
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_MEDIA_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA_PERM) {
            if (hasMediaPermission()) {
                loadAllMediaAsync();
            } else {
                loadingBar.setVisibility(View.GONE);
                emptyTv.setVisibility(View.VISIBLE);
                emptyTv.setText("اسمح بصلاحية الوصول للملفات لعرض التبويبات،\nأو اضغط «مجلد» / «متصفح» بالأعلى.");
            }
        }
    }

    private void loadAllMediaAsync() {
        loadingBar.setVisibility(View.VISIBLE);
        emptyTv.setVisibility(View.GONE);
        loadExec.execute(() -> {
            List<MediaItem> gathered = new ArrayList<>();
            queryMediaStore(gathered, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, TAB_IMAGES, "image/*", 360);
            queryMediaStore(gathered, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, TAB_VIDEOS, "video/*", 210);
            queryMediaStore(gathered, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, TAB_AUDIO, "audio/*", 250);
            queryNonMediaFiles(gathered, 300);

            gathered.sort((a, b) -> Long.compare(b.dateMs, a.dateMs));

            mainHandler.post(() -> {
                allItems.clear();
                allItems.addAll(gathered);
                loadingBar.setVisibility(View.GONE);
                applyFilter();
            });
        });
    }

    private void queryMediaStore(List<MediaItem> out, Uri collection, int category, String defaultMime, int limit) {
        String[] proj = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_MODIFIED
        };
        try (Cursor c = getContentResolver().query(collection, proj, null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return;
            int idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID);
            int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE);
            int dateIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
            int count = 0;
            while (c.moveToNext() && count < limit) {
                long id = idIdx >= 0 ? c.getLong(idIdx) : -1L;
                if (id < 0) continue;
                String name = nameIdx >= 0 ? c.getString(nameIdx) : "file";
                long size = sizeIdx >= 0 ? c.getLong(sizeIdx) : 0L;
                if (size <= 0L) continue;
                String mime = mimeIdx >= 0 ? c.getString(mimeIdx) : defaultMime;
                long dateMs = dateIdx >= 0 ? c.getLong(dateIdx) * 1000L : 0L;
                Uri itemUri = ContentUris.withAppendedId(collection, id);
                out.add(new MediaItem(itemUri, name, size, mime, category, dateMs));
                count++;
            }
        } catch (Exception ignored) {}
    }

    private void queryNonMediaFiles(List<MediaItem> out, int limit) {
        Uri filesUri = MediaStore.Files.getContentUri("external");
        String[] proj = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_MODIFIED
        };
        try (Cursor c = getContentResolver().query(filesUri, proj,
                MediaStore.MediaColumns.SIZE + " > 0", null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return;
            int idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID);
            int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE);
            int dateIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
            int count = 0;
            while (c.moveToNext() && count < limit) {
                String name = nameIdx >= 0 ? c.getString(nameIdx) : null;
                if (name == null || name.isEmpty()) continue;
                String lower = name.toLowerCase(Locale.US);
                int cat = -1;
                if (lower.endsWith(".apk") || lower.endsWith(".apks") || lower.endsWith(".xapk")) {
                    cat = TAB_APK;
                } else if (lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx")
                        || lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt")
                        || lower.endsWith(".pptx") || lower.endsWith(".txt") || lower.endsWith(".csv")
                        || lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")) {
                    cat = TAB_DOCS;
                }
                if (cat < 0) continue;
                long id = idIdx >= 0 ? c.getLong(idIdx) : -1L;
                if (id < 0) continue;
                long size = sizeIdx >= 0 ? c.getLong(sizeIdx) : 0L;
                String mime = mimeIdx >= 0 ? c.getString(mimeIdx) : (cat == TAB_APK ? "application/vnd.android.package-archive" : "application/octet-stream");
                long dateMs = dateIdx >= 0 ? c.getLong(dateIdx) * 1000L : 0L;
                Uri itemUri = ContentUris.withAppendedId(filesUri, id);
                out.add(new MediaItem(itemUri, name, size, mime, cat, dateMs));
                count++;
            }
        } catch (Exception ignored) {}
    }

    private void applyFilter() {
        visibleItems.clear();
        for (MediaItem m : allItems) {
            if (currentTab != TAB_ALL && m.category != currentTab) continue;
            if (!searchQuery.isEmpty() && !m.name.toLowerCase(Locale.US).contains(searchQuery)) continue;
            visibleItems.add(m);
        }

        boolean grid = isGridMode();
        gridView.setVisibility(grid ? View.VISIBLE : View.GONE);
        listView.setVisibility(grid ? View.GONE : View.VISIBLE);
        gridAdapter.notifyDataSetChanged();
        listAdapter.notifyDataSetChanged();

        if (visibleItems.isEmpty() && loadingBar.getVisibility() != View.VISIBLE) {
            emptyTv.setVisibility(View.VISIBLE);
            emptyTv.setText("لا توجد ملفات في تبويب «" + TAB_LABELS[currentTab] + "».\nيمكنك الضغط على «مجلد» أو «متصفح» بالأعلى.");
        } else {
            emptyTv.setVisibility(View.GONE);
        }
        updateSelectAllLabel();
    }

    private void toggleSelectAllVisible() {
        if (visibleItems.isEmpty()) return;
        boolean allSelected = true;
        for (MediaItem m : visibleItems) {
            if (!selectedUris.contains(m.uri)) { allSelected = false; break; }
        }
        if (allSelected) {
            for (MediaItem m : visibleItems) selectedUris.remove(m.uri);
        } else {
            for (MediaItem m : visibleItems) selectedUris.add(m.uri);
        }
        refreshAdapters();
        updateBottomBar();
        updateSelectAllLabel();
    }

    private void updateSelectAllLabel() {
        if (selectAllBtn == null) return;
        boolean allSelected = !visibleItems.isEmpty();
        for (MediaItem m : visibleItems) {
            if (!selectedUris.contains(m.uri)) { allSelected = false; break; }
        }
        selectAllBtn.setText(allSelected ? "إلغاء الكل" : "تحديد الكل");
    }

    private void updateBottomBar() {
        int n = selectedUris.size();
        if (n == 0) {
            selectedSummaryTv.setText("لم يتم تحديد ملفات");
            selectedSummaryTv.setTextColor(cTextMuted);
            confirmBtn.setText("اختر ملفات");
            confirmBtn.setAlpha(0.55f);
            confirmBtn.setEnabled(false);
        } else {
            long total = 0L;
            for (MediaItem m : allItems) {
                if (selectedUris.contains(m.uri)) total += m.size;
            }
            selectedSummaryTv.setText("محدد: " + n + " ملف" + (total > 0 ? (" • " + TransferFile.formatBytes(total)) : ""));
            selectedSummaryTv.setTextColor(cTextPrimary);
            confirmBtn.setText("إضافة (" + n + ")");
            confirmBtn.setAlpha(1f);
            confirmBtn.setEnabled(true);
        }
    }

    private void launchFolderPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_FOLDER);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح منتقي المجلدات", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchSystemFilePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        if (currentTab == TAB_IMAGES) i.setType("image/*");
        else if (currentTab == TAB_VIDEOS) i.setType("video/*");
        else if (currentTab == TAB_AUDIO) i.setType("audio/*");
        else i.setType("*/*");
        try {
            startActivityForResult(i, REQ_SYS_PICKER);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح مدير الملفات", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_SYS_PICKER) {
            if (data.getClipData() != null) {
                ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) selectedUris.add(u);
                }
            } else if (data.getData() != null) {
                selectedUris.add(data.getData());
            }
            if (!selectedUris.isEmpty()) returnSelectedAndFinish();
        } else if (requestCode == REQ_PICK_FOLDER && data.getData() != null) {
            final Uri treeUri = data.getData();
            loadingBar.setVisibility(View.VISIBLE);
            Toast.makeText(this, "جارٍ جمع ملفات المجلد بالكامل...", Toast.LENGTH_SHORT).show();
            loadExec.execute(() -> {
                List<Uri> found = new ArrayList<>();
                try {
                    String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                    collectTreeFiles(getContentResolver(), treeUri, rootDocId, found, 0, 200);
                } catch (Exception ignored) {}
                mainHandler.post(() -> {
                    loadingBar.setVisibility(View.GONE);
                    if (found.isEmpty()) {
                        Toast.makeText(this, "المجلد فارغ أو تعذر قراءته", Toast.LENGTH_LONG).show();
                    } else {
                        selectedUris.addAll(found);
                        Toast.makeText(this, "تم اختيار " + found.size() + " ملف من المجلد", Toast.LENGTH_SHORT).show();
                        returnSelectedAndFinish();
                    }
                });
            });
        }
    }

    private void collectTreeFiles(ContentResolver cr, Uri treeUri, String parentDocId,
                                  List<Uri> out, int depth, int maxFiles) {
        if (depth > 5 || out.size() >= maxFiles) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] proj = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor c = cr.query(childrenUri, proj, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext() && out.size() < maxFiles) {
                String docId = c.getString(0);
                String mime = c.getString(1);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    collectTreeFiles(cr, treeUri, docId, out, depth + 1, maxFiles);
                } else {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    out.add(fileUri);
                }
            }
        } catch (Exception ignored) {}
    }

    private void returnSelectedAndFinish() {
        ArrayList<Uri> out = new ArrayList<>(selectedUris);
        Intent res = new Intent();
        res.putParcelableArrayListExtra(EXTRA_SELECTED_URIS, out);
        if (!out.isEmpty()) {
            ClipData cd = new ClipData("AbuHaibaSender", new String[]{"*/*"}, new ClipData.Item(out.get(0)));
            for (int i = 1; i < out.size(); i++) cd.addItem(new ClipData.Item(out.get(i)));
            res.setClipData(cd);
            res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        setResult(RESULT_OK, res);
        finish();
    }

    private static final class SquareFrameLayout extends FrameLayout {
        SquareFrameLayout(Activity a) { super(a); }
        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec);
        }
    }

    private static final class GridHolder {
        SquareFrameLayout cell;
        ImageView thumb;
        View scrim;
        ImageView videoBadge;
        TextView sizeBadge;
        ImageView check;
    }

    private class MediaGridAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleItems.size(); }
        @Override public Object getItem(int pos) { return visibleItems.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            GridHolder h;
            if (convertView == null) {
                h = new GridHolder();
                SquareFrameLayout cell = new SquareFrameLayout(MediaPickerActivity.this);
                cell.setBackground(UiHelper.roundRect(cBgSurfaceAlt, dp(12)));
                cell.setClipToOutline(true);
                cell.setOutlineProvider(ViewOutlineProvider.BACKGROUND);

                ImageView thumb = new ImageView(MediaPickerActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(thumb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                View scrim = new View(MediaPickerActivity.this);
                cell.addView(scrim, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // Video badge (bottom-start)
                ImageView vidBadge = new ImageView(MediaPickerActivity.this);
                vidBadge.setImageResource(R.drawable.ic_video);
                vidBadge.setColorFilter(Color.WHITE);
                int vp = dp(4);
                vidBadge.setPadding(vp, vp, vp, vp);
                vidBadge.setBackground(UiHelper.roundRect(UiHelper.withAlpha(Color.BLACK, 145), dp(8)));
                FrameLayout.LayoutParams vLp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM | Gravity.START);
                vLp.setMargins(dp(6), dp(6), dp(6), dp(6));
                cell.addView(vidBadge, vLp);

                // Size badge (bottom-end)
                TextView sizeBadge = UiHelper.makeText(MediaPickerActivity.this, "", Color.WHITE, 9.5f, UiHelper.WEIGHT_MEDIUM);
                sizeBadge.setPadding(dp(6), dp(2), dp(6), dp(2));
                sizeBadge.setBackground(UiHelper.roundRect(UiHelper.withAlpha(Color.BLACK, 140), dp(7)));
                FrameLayout.LayoutParams szLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
                szLp.setMargins(dp(6), dp(6), dp(6), dp(6));
                cell.addView(sizeBadge, szLp);

                // Selection checkmark (top-end)
                ImageView check = new ImageView(MediaPickerActivity.this);
                FrameLayout.LayoutParams ckLp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                ckLp.setMargins(dp(6), dp(6), dp(6), dp(6));
                cell.addView(check, ckLp);

                h.cell = cell;
                h.thumb = thumb;
                h.scrim = scrim;
                h.videoBadge = vidBadge;
                h.sizeBadge = sizeBadge;
                h.check = check;
                cell.setTag(h);
                convertView = cell;
            } else {
                h = (GridHolder) convertView.getTag();
            }

            final MediaItem mi = visibleItems.get(pos);
            final boolean isSel = selectedUris.contains(mi.uri);
            h.thumb.setTag(mi.uri.toString());

            Bitmap cached = thumbCache.get(mi.uri.toString());
            if (cached != null) {
                h.thumb.clearColorFilter();
                h.thumb.setPadding(0, 0, 0, 0);
                h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                h.thumb.setImageBitmap(cached);
            } else {
                int p = dp(28);
                h.thumb.setPadding(p, p, p, p);
                h.thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                h.thumb.setImageResource(mi.category == TAB_IMAGES ? R.drawable.ic_photo : R.drawable.ic_video);
                h.thumb.setColorFilter(cTextMuted);
                loadThumbnailAsync(mi, h.thumb, true);
            }

            h.videoBadge.setVisibility(mi.category == TAB_VIDEOS ? View.VISIBLE : View.GONE);
            h.sizeBadge.setText(TransferFile.formatBytes(mi.size));

            if (isSel) {
                h.scrim.setBackground(UiHelper.roundRectBorder(
                        UiHelper.withAlpha(cPrimary, 55), cPrimary, dp(3), dp(12)));
                h.check.setPadding(dp(4), dp(4), dp(4), dp(4));
                h.check.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
                h.check.setImageResource(R.drawable.ic_check);
                h.check.setColorFilter(isDarkTheme ? Color.parseColor("#042F2E") : Color.WHITE);
            } else {
                h.scrim.setBackground(null);
                h.check.setPadding(0, 0, 0, 0);
                h.check.setImageDrawable(null);
                h.check.setBackground(UiHelper.roundRectBorder(
                        UiHelper.withAlpha(Color.BLACK, 70), Color.WHITE, dp(1.5f), dp(99)));
            }

            return convertView;
        }
    }

    private static final class ListHolder {
        LinearLayout row;
        ImageView thumb;
        TextView nameTv;
        TextView metaTv;
        ImageView check;
    }

    private class MediaListAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleItems.size(); }
        @Override public Object getItem(int pos) { return visibleItems.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            ListHolder h;
            if (convertView == null) {
                h = new ListHolder();
                LinearLayout outer = new LinearLayout(MediaPickerActivity.this);
                outer.setOrientation(LinearLayout.VERTICAL);
                outer.setPadding(0, dp(3), 0, dp(3));

                LinearLayout row = new LinearLayout(MediaPickerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(9), dp(12), dp(9));

                ImageView thumb = new ImageView(MediaPickerActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setClipToOutline(true);
                thumb.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                thumb.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
                row.addView(thumb);

                LinearLayout info = new LinearLayout(MediaPickerActivity.this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(dp(11), 0, dp(8), 0);
                TextView nameTv = UiHelper.makeText(MediaPickerActivity.this, "", cTextPrimary, 13.5f, UiHelper.WEIGHT_SEMIBOLD);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                info.addView(nameTv);
                TextView metaTv = UiHelper.makeText(MediaPickerActivity.this, "", cTextMuted, 11.5f, UiHelper.WEIGHT_REGULAR);
                LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mtLp.topMargin = dp(2);
                info.addView(metaTv, mtLp);
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                ImageView check = new ImageView(MediaPickerActivity.this);
                row.addView(check, new LinearLayout.LayoutParams(dp(24), dp(24)));

                outer.addView(row);
                h.row = row;
                h.thumb = thumb;
                h.nameTv = nameTv;
                h.metaTv = metaTv;
                h.check = check;
                outer.setTag(h);
                convertView = outer;
            } else {
                h = (ListHolder) convertView.getTag();
            }

            final MediaItem mi = visibleItems.get(pos);
            final boolean isSel = selectedUris.contains(mi.uri);

            h.row.setBackground(UiHelper.roundRectBorder(
                    isSel ? cPrimarySoft : cBgSurface,
                    isSel ? cPrimary : cBorder,
                    dp(isSel ? 1.5f : 1f), dp(14)));

            h.thumb.setTag(mi.uri.toString());
            if (mi.category == TAB_IMAGES || mi.category == TAB_VIDEOS) {
                h.thumb.setBackground(UiHelper.roundRect(cBgSurfaceAlt, dp(10)));
                Bitmap cached = thumbCache.get(mi.uri.toString());
                if (cached != null) {
                    h.thumb.clearColorFilter();
                    h.thumb.setPadding(0, 0, 0, 0);
                    h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    h.thumb.setImageBitmap(cached);
                } else {
                    int p = dp(11);
                    h.thumb.setPadding(p, p, p, p);
                    h.thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    h.thumb.setImageResource(mi.category == TAB_IMAGES ? R.drawable.ic_photo : R.drawable.ic_video);
                    h.thumb.setColorFilter(cTextMuted);
                    loadThumbnailAsync(mi, h.thumb, false);
                }
            } else {
                int iconRes = R.drawable.ic_doc;
                int tint = cBlue;
                if (mi.category == TAB_AUDIO) { iconRes = R.drawable.ic_audio; tint = cWarning; }
                else if (mi.category == TAB_APK) { iconRes = R.drawable.ic_apps; tint = cPrimary; }
                h.thumb.setPadding(dp(11), dp(11), dp(11), dp(11));
                h.thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                h.thumb.setBackground(UiHelper.roundRect(UiHelper.withAlpha(tint, 32), dp(10)));
                h.thumb.setImageResource(iconRes);
                h.thumb.setColorFilter(tint);
            }

            h.nameTv.setText(mi.name);
            String catLabel = (mi.category >= 0 && mi.category < TAB_LABELS.length) ? TAB_LABELS[mi.category] : "ملف";
            h.metaTv.setText(TransferFile.formatBytes(mi.size) + "  •  " + catLabel);

            if (isSel) {
                h.check.setPadding(dp(4), dp(4), dp(4), dp(4));
                h.check.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
                h.check.setImageResource(R.drawable.ic_check);
                h.check.setColorFilter(isDarkTheme ? Color.parseColor("#042F2E") : Color.WHITE);
            } else {
                h.check.setPadding(0, 0, 0, 0);
                h.check.setImageDrawable(null);
                GradientDrawable ring = UiHelper.roundRectBorder(Color.TRANSPARENT, cBorder, dp(1.8f), dp(99));
                h.check.setBackground(ring);
            }

            return convertView;
        }
    }

    private void loadThumbnailAsync(final MediaItem mi, final ImageView iv, final boolean large) {
        final String key = mi.uri.toString();
        final int dim = large ? 256 : 128;
        thumbExec.execute(() -> {
            Bitmap bm = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bm = getContentResolver().loadThumbnail(mi.uri, new Size(dim, dim), null);
                }
            } catch (Exception ignored) {}
            if (bm == null) return;
            final Bitmap finalBm = bm;
            thumbCache.put(key, finalBm);
            mainHandler.post(() -> {
                if (key.equals(iv.getTag())) {
                    iv.clearColorFilter();
                    iv.setPadding(0, 0, 0, 0);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setImageBitmap(finalBm);
                }
            });
        });
    }

    private int dp(float v) { return UiHelper.dp(this, v); }
}
