package com.quickbeam.share;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.EditText;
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
 * Built-in tabbed media & file picker for QuickBeam:
 *   Tabs: الكل | صور | فيديو | صوت | مستندات | APK
 *   Plus: Live search, Select All in tab, Full-Folder picking (ACTION_OPEN_DOCUMENT_TREE),
 *         and System File Manager fallback (ACTION_OPEN_DOCUMENT).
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

    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder, cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimarySoft, cBlue, cBlueSoft, cWarning, cDanger;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService loadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(60);

    private int currentTab = TAB_ALL;
    private String searchQuery = "";
    private final List<MediaItem> allItems = new ArrayList<>();
    private final List<MediaItem> visibleItems = new ArrayList<>();
    private final Set<Uri> selectedUris = new LinkedHashSet<>();

    private LinearLayout tabsRow;
    private ListView listView;
    private ProgressBar loadingBar;
    private TextView emptyTv;
    private TextView confirmBtn;
    private TextView selectAllBtn;
    private MediaAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentTab = getIntent().getIntExtra(EXTRA_INITIAL_TAB, TAB_ALL);
        loadThemeColors();
        buildUi();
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
        boolean dark;
        if (themeMode == 1) dark = false;
        else if (themeMode == 2) dark = true;
        else dark = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;

        if (dark) {
            cBgScreen = Color.parseColor("#08101C");
            cBgSurface = Color.parseColor("#111C2D");
            cBgSurfaceAlt = Color.parseColor("#1A283E");
            cBorder = Color.parseColor("#25364F");
            cTextPrimary = Color.parseColor("#F8FAFC");
            cTextSecondary = Color.parseColor("#CBD5E1");
            cTextMuted = Color.parseColor("#94A3B8");
            cPrimary = Color.parseColor("#10B981");
            cPrimarySoft = Color.parseColor("#063F2E");
            cBlue = Color.parseColor("#3B82F6");
            cBlueSoft = Color.parseColor("#172E54");
            cWarning = Color.parseColor("#F59E0B");
            cDanger = Color.parseColor("#FB7185");
        } else {
            cBgScreen = Color.parseColor("#F1F5F9");
            cBgSurface = Color.parseColor("#FFFFFF");
            cBgSurfaceAlt = Color.parseColor("#E8EEF6");
            cBorder = Color.parseColor("#D8E2EE");
            cTextPrimary = Color.parseColor("#0F172A");
            cTextSecondary = Color.parseColor("#334155");
            cTextMuted = Color.parseColor("#64748B");
            cPrimary = Color.parseColor("#059669");
            cPrimarySoft = Color.parseColor("#D1FAE5");
            cBlue = Color.parseColor("#2563EB");
            cBlueSoft = Color.parseColor("#DBEAFE");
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
        hdr.setPadding(dp(12), dp(12), dp(12), dp(10));

        TextView closeBtn = UiHelper.makePill(this, "إغلاق", cBgSurfaceAlt, cTextPrimary, 12);
        closeBtn.setOnClickListener(v -> finish());
        hdr.addView(closeBtn);

        TextView title = UiHelper.makeText(this, "  اختيار الملفات", cTextPrimary, 17, true);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView folderBtn = UiHelper.makePill(this, "مجلد كامل", cPrimarySoft, cPrimary, 11);
        folderBtn.setOnClickListener(v -> launchFolderPicker());
        hdr.addView(folderBtn);

        TextView sysBtn = UiHelper.makePill(this, "متصفح", cBlueSoft, cBlue, 11);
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
        tabsRow.setPadding(dp(12), dp(2), dp(12), dp(10));
        hsv.addView(tabsRow);
        root.addView(hsv);
        renderTabs();

        // Search + Select All row
        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setGravity(Gravity.CENTER_VERTICAL);
        toolRow.setPadding(dp(12), dp(8), dp(12), dp(8));

        EditText searchEt = new EditText(this);
        searchEt.setHint("بحث في أسماء الملفات...");
        searchEt.setTextColor(cTextPrimary);
        searchEt.setHintTextColor(cTextMuted);
        searchEt.setTextSize(13);
        searchEt.setSingleLine(true);
        searchEt.setPadding(dp(12), dp(8), dp(12), dp(8));
        searchEt.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(12)));
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                applyFilter();
            }
        });
        toolRow.addView(searchEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selectAllBtn = UiHelper.makePill(this, "تحديد الكل", cBgSurfaceAlt, cTextPrimary, 11);
        LinearLayout.LayoutParams saLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saLp.setMarginStart(dp(8));
        selectAllBtn.setOnClickListener(v -> toggleSelectAllVisible());
        toolRow.addView(selectAllBtn, saLp);

        root.addView(toolRow);

        loadingBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loadingBar.setIndeterminate(true);
        loadingBar.setVisibility(View.VISIBLE);
        root.addView(loadingBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        emptyTv = UiHelper.makeText(this, "", cTextMuted, 13, false);
        emptyTv.setGravity(Gravity.CENTER);
        emptyTv.setPadding(dp(24), dp(40), dp(24), dp(40));
        emptyTv.setVisibility(View.GONE);
        root.addView(emptyTv);

        adapter = new MediaAdapter();
        listView = new ListView(this);
        listView.setAdapter(adapter);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setPadding(dp(12), 0, dp(12), dp(8));
        listView.setClipToPadding(false);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleItems.size()) return;
            MediaItem mi = visibleItems.get(position);
            if (selectedUris.contains(mi.uri)) selectedUris.remove(mi.uri);
            else selectedUris.add(mi.uri);
            adapter.notifyDataSetChanged();
            updateBottomBar();
        });
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Sticky bottom confirm bar
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundColor(cBgSurface);
        bottom.setPadding(dp(14), dp(10), dp(14), dp(12));

        TextView clearBtn = UiHelper.makeText(this, "مسح", cDanger, 13, true);
        clearBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        clearBtn.setOnClickListener(v -> {
            selectedUris.clear();
            adapter.notifyDataSetChanged();
            updateBottomBar();
        });
        bottom.addView(clearBtn);

        confirmBtn = UiHelper.makeText(this, "اختر ملفات للإرسال", Color.WHITE, 13, true);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        confirmBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        confirmBtn.setOnClickListener(v -> returnSelectedAndFinish());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.setMarginStart(dp(8));
        bottom.addView(confirmBtn, cLp);

        root.addView(bottom);
        setContentView(root);
        updateBottomBar();
    }

    private void renderTabs() {
        tabsRow.removeAllViews();
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            boolean active = currentTab == idx;
            TextView tv = UiHelper.makeText(this, TAB_LABELS[i], active ? Color.WHITE : cTextSecondary, 12, true);
            tv.setPadding(dp(14), dp(7), dp(14), dp(7));
            tv.setBackground(UiHelper.rippleRoundRectBorder(
                    active ? cPrimary : cBgSurfaceAlt,
                    active ? cPrimary : cBorder,
                    dp(1), UiHelper.withAlpha(cPrimary, 50), dp(99)));
            tv.setOnClickListener(v -> {
                currentTab = idx;
                renderTabs();
                applyFilter();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < TAB_LABELS.length - 1) lp.setMarginEnd(dp(8));
            tabsRow.addView(tv, lp);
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
                emptyTv.setText("اسمح بصلاحية الوصول للملفات لعرض التبويبات،\nأو اضغط «مجلد كامل» / «متصفح» بالأعلى.");
            }
        }
    }

    private void loadAllMediaAsync() {
        loadingBar.setVisibility(View.VISIBLE);
        emptyTv.setVisibility(View.GONE);
        loadExec.execute(() -> {
            List<MediaItem> gathered = new ArrayList<>();
            queryMediaStore(gathered, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, TAB_IMAGES, "image/*", 300);
            queryMediaStore(gathered, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, TAB_VIDEOS, "video/*", 200);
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
        adapter.notifyDataSetChanged();
        if (visibleItems.isEmpty() && loadingBar.getVisibility() != View.VISIBLE) {
            emptyTv.setVisibility(View.VISIBLE);
            emptyTv.setText("لا توجد ملفات في تبويب «" + TAB_LABELS[currentTab] + "».\nيمكنك الضغط على «مجلد كامل» أو «متصفح» بالأعلى.");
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
        adapter.notifyDataSetChanged();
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
        confirmBtn.setText(n == 0 ? "اختر ملفات للإرسال" : ("إضافة للإرسال (" + n + ")"));
        confirmBtn.setAlpha(n == 0 ? 0.6f : 1f);
        confirmBtn.setEnabled(n > 0);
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
                        Toast.makeText(this, "تم اختيار " + found.size() + " ملف من المجلد ✓", Toast.LENGTH_SHORT).show();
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
        // Grant temporary read permission for picked document tree URIs
        if (!out.isEmpty()) {
            ClipData cd = new ClipData("QuickBeam", new String[]{"*/*"}, new ClipData.Item(out.get(0)));
            for (int i = 1; i < out.size(); i++) cd.addItem(new ClipData.Item(out.get(i)));
            res.setClipData(cd);
            res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        setResult(RESULT_OK, res);
        finish();
    }

    private class MediaAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleItems.size(); }
        @Override public Object getItem(int pos) { return visibleItems.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            final MediaItem mi = visibleItems.get(pos);
            final boolean isSel = selectedUris.contains(mi.uri);

            LinearLayout outer = new LinearLayout(MediaPickerActivity.this);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setPadding(0, dp(3), 0, dp(3));

            LinearLayout row = new LinearLayout(MediaPickerActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(12), dp(8));
            row.setBackground(UiHelper.roundRectBorder(
                    isSel ? cPrimarySoft : cBgSurface,
                    isSel ? cPrimary : cBorder,
                    dp(isSel ? 2 : 1), dp(14)));

            ImageView thumb = new ImageView(MediaPickerActivity.this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
            thumb.setTag(mi.uri.toString());

            if (mi.category == TAB_IMAGES || mi.category == TAB_VIDEOS) {
                thumb.setBackground(UiHelper.roundRect(cBgSurfaceAlt, dp(10)));
                Bitmap cached = thumbCache.get(mi.uri.toString());
                if (cached != null) {
                    thumb.setImageBitmap(cached);
                } else {
                    thumb.setImageResource(mi.category == TAB_IMAGES ? R.drawable.ic_photo : R.drawable.ic_video);
                    thumb.setColorFilter(cTextMuted);
                    loadThumbnailAsync(mi, thumb);
                }
            } else {
                int iconRes = R.drawable.ic_doc;
                int tint = cBlue;
                if (mi.category == TAB_AUDIO) { iconRes = R.drawable.ic_audio; tint = cWarning; }
                else if (mi.category == TAB_APK) { iconRes = R.drawable.ic_apps; tint = cPrimary; }
                thumb.setPadding(dp(11), dp(11), dp(11), dp(11));
                thumb.setBackground(UiHelper.roundRect(UiHelper.withAlpha(tint, 35), dp(10)));
                thumb.setImageResource(iconRes);
                thumb.setColorFilter(tint);
            }
            row.addView(thumb);

            LinearLayout info = new LinearLayout(MediaPickerActivity.this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(10), 0, dp(8), 0);
            TextView nameTv = UiHelper.makeText(MediaPickerActivity.this, mi.name, cTextPrimary, 13, true);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            info.addView(nameTv);
            String catLabel = (mi.category >= 0 && mi.category < TAB_LABELS.length) ? TAB_LABELS[mi.category] : "ملف";
            info.addView(UiHelper.makeText(MediaPickerActivity.this,
                    TransferFile.formatBytes(mi.size) + " • " + catLabel, cTextMuted, 11, false));
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView check = new ImageView(MediaPickerActivity.this);
            LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            if (isSel) {
                check.setPadding(dp(4), dp(4), dp(4), dp(4));
                check.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(Color.WHITE);
            } else {
                GradientDrawable ring = UiHelper.roundRectBorder(Color.TRANSPARENT, cBorder, dp(2), dp(99));
                check.setBackground(ring);
            }
            row.addView(check, ckLp);

            outer.addView(row);
            return outer;
        }
    }

    private void loadThumbnailAsync(final MediaItem mi, final ImageView iv) {
        final String key = mi.uri.toString();
        thumbExec.execute(() -> {
            Bitmap bm = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bm = getContentResolver().loadThumbnail(mi.uri, new Size(128, 128), null);
                }
            } catch (Exception ignored) {}
            if (bm == null) return;
            final Bitmap finalBm = bm;
            thumbCache.put(key, finalBm);
            mainHandler.post(() -> {
                if (key.equals(iv.getTag())) {
                    iv.clearColorFilter();
                    iv.setPadding(0, 0, 0, 0);
                    iv.setImageBitmap(finalBm);
                }
            });
        });
    }

    private int dp(float v) { return UiHelper.dp(this, v); }
}
