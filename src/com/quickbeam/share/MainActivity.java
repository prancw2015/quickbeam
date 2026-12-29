package com.quickbeam.share;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Abu Haiba Sender (v1.6.2) — Modern Teal UI & IBM Plex Sans Arabic:
 *   1. إرسال (Send): Teal Hero card, balanced 2x2 quick actions (incl. full folder & file browser), RadarPulseView, floating queue bar
 *   2. التطبيقات (Apps): ViewHolder smooth scrolling, embedded search bar, Split .apks bundling
 *   3. استقبال (Receive): Elevated QR card, custom password controls, Web Share server
 *   4. المزيد (More): In-app updater with background notifications, theme switcher & history
 */
public class MainActivity extends Activity {

    private static final int REQ_MEDIA_PICKER = 301;
    private static final int REQ_LEGACY_WRITE = 302;
    private static final int REQ_SCAN_QR = 303;
    private static final int REQ_NOTIF_PERM = 304;
    private static final int REQ_PICK_FOLDER = 305;
    private static final int REQ_SYS_PICKER = 306;

    private static final int TAB_SEND = 0;
    private static final int TAB_APPS = 1;
    private static final int TAB_RECEIVE = 2;
    private static final int TAB_MORE = 3;

    private static final String PREFS = "quickbeam_prefs";
    private static final String KEY_DEV_ID = "dev_id";
    private static final String KEY_DEV_NAME = "dev_name";
    private static final String KEY_AUTO_ACCEPT = "auto_accept";
    private static final String KEY_FIXED_PW = "fixed_pw";
    private static final String KEY_CUSTOM_PW = "custom_pw";
    private static final String KEY_THEME_MODE = "theme_mode"; // 0=system, 1=light, 2=dark
    private static final String KEY_PENDING_APK_PATH = "pending_install_apk";
    private static final String KEY_PENDING_APK_VER = "pending_install_ver";

    // Dynamic Teal light/dark theme palette
    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder;
    private int cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimaryDeep, cPrimaryBright, cPrimarySoft;
    private int cBlue, cBlueSoft;
    private int cWarning, cWarningSoft, cDanger, cDangerSoft;
    private int cPurple, cPurpleSoft;

    private final SecureRandom secureRandom = new SecureRandom();
    private Handler mainHandler;
    private ExecutorService transferExec;
    private ExecutorService thumbExec;
    private LruCache<String, Bitmap> queueThumbCache;
    private HistoryStore historyStore;
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;

    private String deviceId;
    private String deviceName;
    private boolean autoAccept;
    private boolean fixedPassword;
    private boolean showPassword = true;
    private int themeMode = 0;
    private int currentTab = TAB_SEND;
    private boolean pendingOpenUpdateDialog = false;

    // Pairing state
    private volatile String pairingPin = "";
    private volatile String pairedPeerId = null;
    private volatile String pairedPeerName = null;
    private volatile String pairedPeerIp = null;
    private volatile int pairedPeerPort = TransferProtocol.DEFAULT_PORT;
    private volatile String pairedToken = null;
    private volatile long lastPingMs = -1L;

    // Network & servers
    private DiscoveryService discovery;
    private WebShareServer webServer;
    private ServerSocket tcpServerSocket;
    private volatile boolean serverRunning;
    private volatile int tcpPort = TransferProtocol.DEFAULT_PORT;
    private List<PeerDevice> nearbyPeers = new ArrayList<>();

    // Queued outgoing files
    private final List<TransferFile> queuedFiles = new ArrayList<>();

    // Active transfer UI state
    private volatile boolean isTransferring = false;
    private boolean transferOutgoing = false;
    private String transferPeer = "";
    private String transferFileName = "";
    private int transferIndex = 0;
    private int transferTotalCount = 0;
    private long transferDoneBytes = 0;
    private long transferTotalBytes = 0;
    private double transferSpeedBps = 0;
    private long lastNotifMs = 0L;
    private TransferProtocol.CancelToken activeCancel;

    // In-app updater state (fixes double-tap/re-download permanently!)
    private volatile boolean checkingUpdate = false;
    private volatile AppUpdater.UpdateInfo availableUpdate = null;
    private volatile File downloadedUpdateApk = null;
    private volatile boolean waitingForInstallPermission = false;

    // Installed Apps tab state
    private final List<InstalledAppsHelper.AppEntry> allInstalledApps = new ArrayList<>();
    private final List<InstalledAppsHelper.AppEntry> visibleApps = new ArrayList<>();
    private final Set<String> selectedPackages = new LinkedHashSet<>();
    private boolean appsLoaded = false;
    private boolean loadingApps = false;
    private boolean showSystemApps = false;
    private int appsSortMode = InstalledAppsHelper.SORT_NAME;
    private String appsSearchQuery = "";
    private AppsListAdapter appsAdapter;
    private LinearLayout appsActionBar;
    private TextView appsBarConfirmBtn;
    private TextView appsEmptyTv;
    private ProgressBar appsLoadingBar;

    // Root shell views
    private LinearLayout rootLayout;
    private LinearLayout headerContainer;
    private LinearLayout pairedBannerContainer;
    private LinearLayout contentContainer;
    private LinearLayout floatingSendBar;
    private View navDivider;
    private LinearLayout bottomNavContainer;
    private LinearLayout transferCard;
    private ProgressBar transferBar;
    private TextView transferTitleTv;
    private TextView transferMetaTv;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseHelper.init(this);

        mainHandler = new Handler(Looper.getMainLooper());
        transferExec = Executors.newCachedThreadPool();
        thumbExec = Executors.newFixedThreadPool(2);
        queueThumbCache = new LruCache<>(40);
        historyStore = new HistoryStore(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        deviceId = prefs.getString(KEY_DEV_ID, null);
        if (deviceId == null) {
            deviceId = UUID.randomUUID().toString().substring(0, 12);
            prefs.edit().putString(KEY_DEV_ID, deviceId).apply();
        }
        String defaultName = Build.MANUFACTURER + " " + Build.MODEL;
        deviceName = prefs.getString(KEY_DEV_NAME, defaultName.trim());
        autoAccept = prefs.getBoolean(KEY_AUTO_ACCEPT, false);
        fixedPassword = prefs.getBoolean(KEY_FIXED_PW, false);
        themeMode = prefs.getInt(KEY_THEME_MODE, 0);
        String savedPw = prefs.getString(KEY_CUSTOM_PW, "");
        if (fixedPassword && savedPw != null && savedPw.length() >= 4) {
            pairingPin = savedPw;
        } else {
            regeneratePin();
        }

        // Restore any pending downloaded update APK (survives background kill while enabling unknown sources!)
        restorePendingUpdateApk();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "quickbeam:transfer");
            wakeLock.setReferenceCounted(false);
        }

        loadColors();
        buildShell();
        rootLayout.post(() -> UiHelper.applySystemBars(MainActivity.this, cBgScreen, cBgSurface, isDarkTheme()));
        initWebServer();
        startNetworkServices();

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_LEGACY_WRITE);
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
            }
        }

        handleIncomingShareIntent(getIntent());
        checkUpdateIntentFlag(getIntent());
        UpdateCheckJobService.schedule(this);
        refreshUI();
        checkForAppUpdate(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingShareIntent(intent);
        checkUpdateIntentFlag(intent);
        refreshUI();
    }

    private void checkUpdateIntentFlag(Intent intent) {
        if (intent != null && intent.getBooleanExtra(TransferNotificationHelper.EXTRA_OPEN_UPDATE, false)) {
            intent.removeExtra(TransferNotificationHelper.EXTRA_OPEN_UPDATE);
            pendingOpenUpdateDialog = true;
            TransferNotificationHelper.clearUpdateNotification(this);
            mainHandler.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (downloadedUpdateApk != null && downloadedUpdateApk.exists()) {
                    pendingOpenUpdateDialog = false;
                    onUpdateActionClicked();
                } else if (availableUpdate != null) {
                    pendingOpenUpdateDialog = false;
                    showUpdateAvailableDialog(availableUpdate);
                } else {
                    checkForAppUpdate(true);
                }
            }, 250);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (discovery != null) discovery.start();

        // Auto-launch pending APK installer immediately after returning from "Allow from this source"!
        if (waitingForInstallPermission && downloadedUpdateApk != null && downloadedUpdateApk.exists()) {
            if (AppUpdater.canInstallPackages(this)) {
                waitingForInstallPermission = false;
                mainHandler.postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed() && downloadedUpdateApk != null && downloadedUpdateApk.exists()) {
                        AppUpdater.LaunchResult res = AppUpdater.launchInstaller(MainActivity.this, downloadedUpdateApk);
                        if (res == AppUpdater.LaunchResult.LAUNCHED) {
                            Toast.makeText(MainActivity.this, "جارٍ فتح مثبّت التحديث تلقائيًا ✓", Toast.LENGTH_SHORT).show();
                        }
                    }
                }, 250);
            }
        }
        loadColors();
        refreshUI();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        serverRunning = false;
        if (activeCancel != null) activeCancel.cancel();
        if (discovery != null) discovery.stop();
        if (webServer != null) webServer.stop();
        if (tcpServerSocket != null) {
            try { tcpServerSocket.close(); } catch (Exception ignored) {}
        }
        TransferNotificationHelper.cancel(this);
        releaseWakeLock();
        if (transferExec != null) transferExec.shutdownNow();
        if (thumbExec != null) thumbExec.shutdownNow();
    }

    private void restorePendingUpdateApk() {
        String p = prefs.getString(KEY_PENDING_APK_PATH, null);
        if (p != null && !p.isEmpty()) {
            File f = new File(p);
            if (f.exists() && f.length() > 50_000L) {
                downloadedUpdateApk = f;
            } else {
                prefs.edit().remove(KEY_PENDING_APK_PATH).remove(KEY_PENDING_APK_VER).apply();
            }
        }
    }

    private void savePendingUpdateApk(File f, String version) {
        downloadedUpdateApk = f;
        if (f != null) {
            prefs.edit().putString(KEY_PENDING_APK_PATH, f.getAbsolutePath())
                    .putString(KEY_PENDING_APK_VER, version != null ? version : "").apply();
        } else {
            prefs.edit().remove(KEY_PENDING_APK_PATH).remove(KEY_PENDING_APK_VER).apply();
        }
    }

    private void regeneratePin() {
        pairingPin = String.format(Locale.US, "%04d", secureRandom.nextInt(10000));
    }

    private boolean isPaired() {
        return pairedToken != null && !pairedToken.isEmpty() && pairedPeerIp != null && !pairedPeerIp.isEmpty();
    }

    private void clearPairing() {
        pairedPeerId = null;
        pairedPeerName = null;
        pairedPeerIp = null;
        pairedToken = null;
        lastPingMs = -1L;
    }

    private boolean isDarkTheme() {
        return UiHelper.isDarkForMode(this, themeMode);
    }

    private void loadColors() {
        boolean dark = isDarkTheme();
        if (dark) {
            cBgScreen = Color.parseColor("#070D14");
            cBgSurface = Color.parseColor("#101924");
            cBgSurfaceAlt = Color.parseColor("#182534");
            cBorder = Color.parseColor("#1E2E40");
            cTextPrimary = Color.parseColor("#F1F5F9");
            cTextSecondary = Color.parseColor("#CBD5E1");
            cTextMuted = Color.parseColor("#94A3B8");
            cPrimary = Color.parseColor("#2DD4BF");
            cPrimaryDeep = Color.parseColor("#0D9488");
            cPrimaryBright = Color.parseColor("#14B8A6");
            cPrimarySoft = Color.parseColor("#0B3433");
            cBlue = Color.parseColor("#38BDF8");
            cBlueSoft = Color.parseColor("#0E2D45");
            cWarning = Color.parseColor("#FBBF24");
            cWarningSoft = Color.parseColor("#3B2606");
            cDanger = Color.parseColor("#FB7185");
            cDangerSoft = Color.parseColor("#3D1020");
            cPurple = Color.parseColor("#A78BFA");
            cPurpleSoft = Color.parseColor("#251647");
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
            cPrimaryBright = Color.parseColor("#14B8A6");
            cPrimarySoft = Color.parseColor("#CCFBF1");
            cBlue = Color.parseColor("#0284C7");
            cBlueSoft = Color.parseColor("#E0F2FE");
            cWarning = Color.parseColor("#D97706");
            cWarningSoft = Color.parseColor("#FEF3C7");
            cDanger = Color.parseColor("#E11D48");
            cDangerSoft = Color.parseColor("#FFE4E6");
            cPurple = Color.parseColor("#7C3AED");
            cPurpleSoft = Color.parseColor("#EDE9FE");
        }
        UiHelper.applySystemBars(this, cBgScreen, cBgSurface, dark);
        if (rootLayout != null) rootLayout.setBackgroundColor(cBgScreen);
        if (navDivider != null) navDivider.setBackgroundColor(cBorder);
        if (bottomNavContainer != null) bottomNavContainer.setBackgroundColor(cBgSurface);
    }

    private void buildShell() {
        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(cBgScreen);
        rootLayout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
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

        headerContainer = new LinearLayout(this);
        headerContainer.setOrientation(LinearLayout.VERTICAL);
        headerContainer.setPadding(dp(16), dp(12), dp(16), dp(8));
        rootLayout.addView(headerContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pairedBannerContainer = new LinearLayout(this);
        pairedBannerContainer.setOrientation(LinearLayout.VERTICAL);
        pairedBannerContainer.setPadding(dp(16), 0, dp(16), dp(6));
        rootLayout.addView(pairedBannerContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Live transfer banner
        transferCard = makeTintedCard(cBlueSoft, cBlue);
        transferCard.setVisibility(View.GONE);
        LinearLayout tTop = new LinearLayout(this);
        tTop.setOrientation(LinearLayout.HORIZONTAL);
        tTop.setGravity(Gravity.CENTER_VERTICAL);
        transferTitleTv = UiHelper.makeText(this, "", cTextPrimary, 13.5f, UiHelper.WEIGHT_BOLD);
        tTop.addView(transferTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView cancelT = UiHelper.makePill(this, "إلغاء", cDangerSoft, cDanger, 11.5f);
        cancelT.setOnClickListener(v -> {
            if (activeCancel != null) activeCancel.cancel();
        });
        tTop.addView(cancelT);
        transferCard.addView(tTop);

        transferBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        transferBar.setProgressTintList(android.content.res.ColorStateList.valueOf(cBlue));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        tbLp.topMargin = dp(8);
        transferCard.addView(transferBar, tbLp);

        transferMetaTv = UiHelper.makeText(this, "", cTextSecondary, 11.5f, UiHelper.WEIGHT_REGULAR);
        transferMetaTv.setPadding(0, dp(6), 0, 0);
        transferCard.addView(transferMetaTv);

        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tcLp.setMargins(dp(16), 0, dp(16), dp(8));
        rootLayout.addView(transferCard, tcLp);

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        rootLayout.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Floating Send Action Bar (pinned directly above bottom nav when files are queued)
        floatingSendBar = new LinearLayout(this);
        floatingSendBar.setOrientation(LinearLayout.VERTICAL);
        floatingSendBar.setPadding(dp(14), dp(4), dp(14), dp(8));
        floatingSendBar.setVisibility(View.GONE);
        rootLayout.addView(floatingSendBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clean fixed Material 3 bottom navigation bar
        navDivider = new View(this);
        navDivider.setBackgroundColor(cBorder);
        rootLayout.addView(navDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        bottomNavContainer = new LinearLayout(this);
        bottomNavContainer.setOrientation(LinearLayout.HORIZONTAL);
        bottomNavContainer.setBackgroundColor(cBgSurface);
        bottomNavContainer.setPadding(dp(8), dp(7), dp(8), dp(8));
        rootLayout.addView(bottomNavContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(rootLayout);
    }

    // ==================== NETWORK & SERVICES ====================

    private void initWebServer() {
        webServer = new WebShareServer(new WebShareServer.FileProvider() {
            private final Map<String, StorageHelper.SavedTarget> activeUploads = new HashMap<>();

            @Override
            public List<TransferProtocol.FileMeta> getFiles() {
                List<TransferProtocol.FileMeta> metas = new ArrayList<>();
                synchronized (queuedFiles) {
                    for (TransferFile f : queuedFiles) {
                        metas.add(new TransferProtocol.FileMeta(f.name, f.sizeBytes, f.mimeType));
                    }
                }
                return metas;
            }

            @Override
            public InputStream openFile(int index) throws IOException {
                TransferFile f;
                synchronized (queuedFiles) {
                    if (index < 0 || index >= queuedFiles.size()) throw new IOException("Invalid index");
                    f = queuedFiles.get(index);
                }
                InputStream is = getContentResolver().openInputStream(f.uri);
                if (is == null) throw new IOException("Cannot open file");
                return is;
            }

            @Override
            public TransferProtocol.FileMeta getSelfApkMeta() {
                String src = getApplicationInfo().sourceDir;
                if (src == null || src.isEmpty()) return null;
                File f = new File(src);
                if (!f.exists()) return null;
                return new TransferProtocol.FileMeta(
                        SelfApkProvider.selfApkFileName(), f.length(), SelfApkProvider.APK_MIME);
            }

            @Override
            public InputStream openSelfApk() throws IOException {
                String src = getApplicationInfo().sourceDir;
                if (src == null || src.isEmpty()) throw new IOException("APK path unavailable");
                return new java.io.FileInputStream(src);
            }

            @Override
            public OutputStream openUploadSink(String fileName, String mimeType) throws IOException {
                StorageHelper.SavedTarget st = StorageHelper.openDownloadSink(MainActivity.this, fileName, mimeType);
                synchronized (activeUploads) { activeUploads.put(fileName, st); }
                return st.stream;
            }

            @Override
            public void onUploadDone(String fileName, long bytes, boolean success) {
                StorageHelper.SavedTarget st;
                synchronized (activeUploads) { st = activeUploads.remove(fileName); }
                StorageHelper.finalizeTarget(MainActivity.this, st, success);
                if (success) {
                    String uriStr = (st != null && st.uri != null) ? st.uri.toString() : "";
                    historyStore.add(new HistoryStore.Record(System.currentTimeMillis(), false, "متصفح ويب", fileName, bytes, true, uriStr, "*/*"));
                    mainHandler.post(() -> {
                        Toast.makeText(MainActivity.this, "تم استلام من المتصفح: " + fileName, Toast.LENGTH_SHORT).show();
                        if (currentTab == TAB_MORE) refreshUI();
                    });
                }
            }

            @Override
            public void onDownloadEvent(String fileName, long bytes) {
                historyStore.add(new HistoryStore.Record(System.currentTimeMillis(), true, "متصفح ويب", fileName, bytes, true, "", "*/*"));
                mainHandler.post(() -> {
                    if (currentTab == TAB_MORE) refreshUI();
                });
            }

            @Override public String getDeviceName() { return deviceName; }
        });
    }

    private void startNetworkServices() {
        transferExec.execute(() -> {
            int[] ports = new int[]{TransferProtocol.DEFAULT_PORT, 45464, 0};
            for (int p : ports) {
                try {
                    ServerSocket ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(p));
                    tcpServerSocket = ss;
                    tcpPort = ss.getLocalPort();
                    serverRunning = true;
                    break;
                } catch (IOException ignored) {}
            }
            if (!serverRunning) return;

            mainHandler.post(() -> {
                discovery = new DiscoveryService(MainActivity.this, deviceId, deviceName, tcpPort, peers -> {
                    mainHandler.post(() -> {
                        nearbyPeers = peers;
                        if (currentTab == TAB_SEND && !isTransferring) {
                            refreshUI();
                        }
                    });
                });
                discovery.start();
                refreshUI();
            });

            while (serverRunning) {
                try {
                    final Socket incoming = tcpServerSocket.accept();
                    transferExec.execute(() -> handleIncomingSocket(incoming));
                } catch (Exception e) {
                    if (!serverRunning) break;
                }
            }
        });
    }

    private void handleIncomingSocket(Socket socket) {
        final TransferProtocol.CancelToken token = new TransferProtocol.CancelToken();
        final List<StorageHelper.SavedTarget> savedTargets = new ArrayList<>();
        final String[] senderHolder = new String[]{"جهاز قريب"};
        final boolean[] trustedPairTransfer = new boolean[]{false};

        TransferProtocol.PairHandler pairHandler = new TransferProtocol.PairHandler() {
            @Override
            public TransferProtocol.PairResult onPairRequest(String senderId, String senderName, String senderIp, int senderPort, String pin) {
                if (pin == null || !pin.trim().equals(pairingPin)) {
                    return new TransferProtocol.PairResult(false, "", "", tcpPort, "", "رمز الإقران غير صحيح");
                }
                String newToken = UUID.randomUUID().toString().replace("-", "");
                pairedPeerId = senderId;
                pairedPeerName = senderName;
                pairedPeerIp = senderIp;
                pairedPeerPort = senderPort > 0 ? senderPort : TransferProtocol.DEFAULT_PORT;
                pairedToken = newToken;
                lastPingMs = -1L;
                if (!fixedPassword) regeneratePin();
                mainHandler.post(() -> {
                    Toast.makeText(MainActivity.this, "تم الاتصال والإقران مع: " + senderName + " ✓", Toast.LENGTH_LONG).show();
                    refreshUI();
                });
                return new TransferProtocol.PairResult(true, deviceId, deviceName, tcpPort, newToken, null);
            }
            @Override public String getMyName() { return deviceName; }
            @Override public String getMyDeviceId() { return deviceId; }
            @Override public int getMyPort() { return tcpPort; }
        };

        TransferProtocol.TransferSummary sum = TransferProtocol.handleIncoming(
                socket, pairHandler,
                offer -> {
                    senderHolder[0] = offer.senderName;
                    boolean validToken = (pairedToken != null && !pairedToken.isEmpty() && pairedToken.equals(offer.sessionToken));
                    trustedPairTransfer[0] = validToken;
                    if (isTransferring) return false;
                    if (validToken || autoAccept) return true;
                    return promptAcceptSync(offer);
                },
                new TransferProtocol.SinkOpener() {
                    @Override
                    public OutputStream open(TransferProtocol.FileMeta meta, int index) throws IOException {
                        if (!isTransferring) {
                            isTransferring = true;
                            activeCancel = token;
                            transferOutgoing = false;
                            transferPeer = senderHolder[0];
                            acquireWakeLock();
                        }
                        StorageHelper.SavedTarget st = StorageHelper.openDownloadSink(MainActivity.this, meta.name, meta.mimeType);
                        while (savedTargets.size() <= index) savedTargets.add(null);
                        savedTargets.set(index, st);
                        return st.stream;
                    }

                    @Override
                    public void onFileCompleted(TransferProtocol.FileMeta meta, int index, boolean verified) {
                        StorageHelper.SavedTarget st = index < savedTargets.size() ? savedTargets.get(index) : null;
                        StorageHelper.finalizeTarget(MainActivity.this, st, true);
                        String uriStr = (st != null && st.uri != null) ? st.uri.toString() : "";
                        String label = trustedPairTransfer[0] ? (senderHolder[0] + " (مقترن)") : senderHolder[0];
                        historyStore.add(new HistoryStore.Record(System.currentTimeMillis(), false, label,
                                meta.name, meta.sizeBytes, verified, uriStr, meta.mimeType));
                    }

                    @Override
                    public void onFileFailed(TransferProtocol.FileMeta meta, int index) {
                        StorageHelper.SavedTarget st = index < savedTargets.size() ? savedTargets.get(index) : null;
                        StorageHelper.finalizeTarget(MainActivity.this, st, false);
                    }
                },
                (name, idx, total, done, totalB, speed) -> mainHandler.post(() -> updateProgressUi(name, idx, total, done, totalB, speed)),
                token
        );

        if (sum == null) return;
        isTransferring = false;
        activeCancel = null;
        releaseWakeLock();

        mainHandler.post(() -> {
            updateTransferCardVisibility();
            if (sum.accepted) {
                if (sum.error == null) {
                    TransferNotificationHelper.showDone(this, "اكتمل الاستقبال ✓",
                            "تم حفظ " + sum.completedFiles + " ملف في Downloads/QuickBeam");
                    Toast.makeText(this, "تم استلام " + sum.completedFiles + " ملف في Downloads/QuickBeam ("
                            + formatSpeed(sum.avgBytesPerSec) + ")", Toast.LENGTH_LONG).show();
                } else {
                    TransferNotificationHelper.cancel(this);
                    Toast.makeText(this, "ملاحظة: " + sum.error, Toast.LENGTH_LONG).show();
                }
                refreshUI();
            }
        });
    }

    private void connectWithPin(final String ip, final int port, final String fallbackName) {
        final EditText pinInput = new EditText(this);
        pinInput.setHint("أدخل الباسورد أو الرمز (4-12 حرف/رقم)");
        pinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        pinInput.setGravity(Gravity.CENTER);
        pinInput.setTextSize(18);
        pinInput.setTextColor(cTextPrimary);
        pinInput.setHintTextColor(cTextMuted);
        UiHelper.applyFont(pinInput, this, UiHelper.WEIGHT_BOLD);
        pinInput.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        pinInput.setPadding(dp(18), dp(14), dp(18), dp(14));

        UiHelper.showModernDialog(this,
                "اتصال مع " + fallbackName,
                "اكتب الباسورد/الرمز الظاهر في تبويب «استقبال» على الموبايل التاني:",
                pinInput, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "اتصال الآن", cPrimary,
                () -> {
                    String pin = pinInput.getText().toString().trim();
                    if (pin.length() < 4) {
                        Toast.makeText(this, "الباسورد لازم يكون 4 حروف أو أرقام على الأقل", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    performPairRequest(ip, port, pin);
                },
                "إلغاء", null);
    }

    private void performPairRequest(final String ip, final int port, final String pin) {
        Toast.makeText(this, "جارٍ الاتصال والإقران...", Toast.LENGTH_SHORT).show();
        final String myIp = NetworkUtils.getLocalIp();
        transferExec.execute(() -> {
            final TransferProtocol.PairResult res = TransferProtocol.requestPair(
                    ip, port, deviceId, deviceName, myIp != null ? myIp : "", tcpPort, pin);
            mainHandler.post(() -> {
                if (res.ok) {
                    pairedPeerId = res.peerDeviceId;
                    pairedPeerName = res.peerName;
                    pairedPeerIp = ip;
                    pairedPeerPort = res.peerPort > 0 ? res.peerPort : port;
                    pairedToken = res.sessionToken;
                    lastPingMs = -1L;
                    Toast.makeText(this, "تم الاتصال بنجاح مع " + res.peerName, Toast.LENGTH_LONG).show();
                    pingConnectedPeer();
                    refreshUI();
                } else {
                    Toast.makeText(this, res.error != null ? res.error : "فشل الإقران", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void pingConnectedPeer() {
        if (!isPaired()) return;
        final String ip = pairedPeerIp;
        final int port = pairedPeerPort;
        final String tok = pairedToken;
        transferExec.execute(() -> {
            final TransferProtocol.PingResult pr = TransferProtocol.pingPeer(ip, port, tok);
            mainHandler.post(() -> {
                if (pr.ok) {
                    lastPingMs = pr.latencyMs;
                    Toast.makeText(this, "الاتصال ممتاز • " + pr.latencyMs + " ms", Toast.LENGTH_SHORT).show();
                } else {
                    lastPingMs = -1L;
                    Toast.makeText(this, "تعذر الوصول للجهاز — تأكد إن التطبيق مفتوح على نفس الشبكة", Toast.LENGTH_LONG).show();
                }
                refreshUI();
            });
        });
    }

    private boolean promptAcceptSync(final TransferProtocol.Offer offer) {
        final AtomicBoolean result = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) {
                latch.countDown();
                return;
            }
            StringBuilder preview = new StringBuilder();
            preview.append("من: ").append(offer.senderName).append(" (").append(offer.senderIp).append(")\n")
                    .append("العدد: ").append(offer.files.size()).append(" ملف • ")
                    .append(TransferFile.formatBytes(offer.totalBytes)).append("\n\n");
            int lim = Math.min(offer.files.size(), 5);
            for (int i = 0; i < lim; i++) {
                TransferProtocol.FileMeta m = offer.files.get(i);
                preview.append("• ").append(m.name).append(" (").append(TransferFile.formatBytes(m.sizeBytes)).append(")\n");
            }
            if (offer.files.size() > lim) preview.append("... و").append(offer.files.size() - lim).append(" ملفات أخرى");

            AlertDialog dlg = UiHelper.showModernDialog(MainActivity.this,
                    "طلب استقبال ملفات", preview.toString(), null,
                    cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                    "قبول واستلام", cPrimary,
                    () -> { result.set(true); latch.countDown(); },
                    "رفض", () -> { result.set(false); latch.countDown(); });
            dlg.setCancelable(false);
        });
        try { latch.await(); } catch (InterruptedException ignored) {}
        return result.get();
    }

    private void sendQueuedTo(final String ip, final int port, final String peerName, final String sessionToken) {
        if (isTransferring) {
            Toast.makeText(this, "فيه نقل شغال بالفعل", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<TransferFile> snapshot;
        synchronized (queuedFiles) {
            if (queuedFiles.isEmpty()) {
                Toast.makeText(this, "اختار ملفات للإرسال الأول", Toast.LENGTH_SHORT).show();
                openTabbedPicker(MediaPickerActivity.TAB_ALL);
                return;
            }
            snapshot = new ArrayList<>(queuedFiles);
        }

        final List<TransferProtocol.FileMeta> metas = new ArrayList<>();
        for (TransferFile f : snapshot) {
            metas.add(new TransferProtocol.FileMeta(f.name, f.sizeBytes, f.mimeType));
        }

        final TransferProtocol.CancelToken token = new TransferProtocol.CancelToken();
        isTransferring = true;
        activeCancel = token;
        transferOutgoing = true;
        transferPeer = peerName;
        acquireWakeLock();
        updateProgressUi(snapshot.get(0).name, 1, snapshot.size(), 0, sumBytes(snapshot), 0);

        final String myIp = NetworkUtils.getLocalIp();
        transferExec.execute(() -> {
            TransferProtocol.TransferSummary sum = TransferProtocol.sendFiles(
                    ip, port, deviceName, myIp != null ? myIp : "", sessionToken, metas,
                    index -> {
                        InputStream is = getContentResolver().openInputStream(snapshot.get(index).uri);
                        if (is == null) throw new IOException("تعذر فتح الملف");
                        return is;
                    },
                    (name, idx, total, done, totalB, speed) -> mainHandler.post(() -> updateProgressUi(name, idx, total, done, totalB, speed)),
                    token
            );

            for (int i = 0; i < sum.completedFiles && i < snapshot.size(); i++) {
                TransferFile f = snapshot.get(i);
                String label = (sessionToken != null && !sessionToken.isEmpty()) ? (peerName + " (مقترن)") : peerName;
                historyStore.add(new HistoryStore.Record(System.currentTimeMillis(), true, label,
                        f.name, f.sizeBytes, i < sum.verifiedFiles, f.uri.toString(), f.mimeType));
            }

            isTransferring = false;
            activeCancel = null;
            releaseWakeLock();

            mainHandler.post(() -> {
                updateTransferCardVisibility();
                if (sum.error == null && sum.accepted) {
                    TransferNotificationHelper.showDone(this, "اكتمل الإرسال ✓",
                            "تم إرسال " + sum.completedFiles + " ملف بنجاح (" + formatSpeed(sum.avgBytesPerSec) + ")");
                    Toast.makeText(this, "تم إرسال " + sum.completedFiles + " ملف بنجاح ("
                            + formatSpeed(sum.avgBytesPerSec) + ") ✓", Toast.LENGTH_LONG).show();
                } else {
                    TransferNotificationHelper.cancel(this);
                    Toast.makeText(this, sum.error != null ? sum.error : "فشل الإرسال", Toast.LENGTH_LONG).show();
                }
                refreshUI();
            });
        });
    }

    private void updateProgressUi(String name, int idx, int total, long done, long totalB, double speedBps) {
        transferFileName = name;
        transferIndex = idx;
        transferTotalCount = total;
        transferDoneBytes = done;
        transferTotalBytes = totalB;
        transferSpeedBps = speedBps;
        updateTransferCardVisibility();

        long now = System.currentTimeMillis();
        if (now - lastNotifMs > 300 || (totalB > 0 && done >= totalB)) {
            lastNotifMs = now;
            int pct = totalB > 0 ? (int) Math.min(100, Math.round(done * 100.0 / totalB)) : 0;
            TransferNotificationHelper.updateProgress(this, transferOutgoing, name, idx, total, pct, formatSpeed(speedBps));
        }
    }

    private void updateTransferCardVisibility() {
        if (!isTransferring) {
            transferCard.setVisibility(View.GONE);
            return;
        }
        transferCard.setVisibility(View.VISIBLE);
        String dir = transferOutgoing ? ("جارٍ الإرسال إلى " + transferPeer) : ("جارٍ الاستلام من " + transferPeer);
        transferTitleTv.setText(dir + " (" + transferIndex + "/" + transferTotalCount + ")");
        int pct = transferTotalBytes > 0 ? (int) Math.min(100, Math.round(transferDoneBytes * 100.0 / transferTotalBytes)) : 0;
        transferBar.setMax(100);
        transferBar.setProgress(pct);

        String eta = "";
        if (transferSpeedBps > 1024 && transferTotalBytes > transferDoneBytes) {
            long secs = Math.round((transferTotalBytes - transferDoneBytes) / transferSpeedBps);
            eta = " • متبقي " + secs + " ث";
        }
        transferMetaTv.setText(transferFileName + " • " + pct + "% • "
                + TransferFile.formatBytes(transferDoneBytes) + "/" + TransferFile.formatBytes(transferTotalBytes)
                + " • " + formatSpeed(transferSpeedBps) + eta);
    }

    // ==================== HEADER, BOTTOM NAV & SHELL ====================

    private void renderHeader() {
        headerContainer.removeAllViews();

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        // App icon badge
        FrameLayout logoBadge = new FrameLayout(this);
        logoBadge.setBackground(UiHelper.gradientRoundRect(
                isDarkTheme() ? cPrimaryDeep : cPrimaryBright,
                isDarkTheme() ? cPrimary : cPrimaryDeep,
                dp(13), GradientDrawable.Orientation.TL_BR));
        ImageView logoIv = new ImageView(this);
        logoIv.setImageResource(R.drawable.ic_launcher_foreground);
        logoIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logoBadge.addView(logoIv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        lbLp.setMarginEnd(dp(10));
        topRow.addView(logoBadge, lbLp);

        LinearLayout tCol = new LinearLayout(this);
        tCol.setOrientation(LinearLayout.VERTICAL);

        TextView appTitle = UiHelper.makeText(this, "\u200E" + getString(R.string.app_name), cTextPrimary, 16.5f, UiHelper.WEIGHT_BOLD);
        appTitle.setSingleLine(true);
        appTitle.setEllipsize(TextUtils.TruncateAt.END);
        appTitle.setGravity(Gravity.START);
        tCol.addView(appTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String ip = NetworkUtils.getLocalIp();
        LinearLayout netRow = new LinearLayout(this);
        netRow.setOrientation(LinearLayout.HORIZONTAL);
        netRow.setGravity(Gravity.CENTER_VERTICAL);
        netRow.setPadding(0, dp(3), 0, 0);

        View dot = new View(this);
        dot.setBackground(UiHelper.roundRect(ip != null ? cPrimary : cWarning, dp(99)));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.setMarginEnd(dp(5));
        netRow.addView(dot, dotLp);

        TextView netLine = UiHelper.makeText(this,
                ip != null ? ("\u200E" + ip) : "شغّل Wi-Fi",
                ip != null ? cTextSecondary : cWarning, 11f, UiHelper.WEIGHT_MEDIUM);
        netLine.setSingleLine(true);
        netRow.addView(netLine);

        TextView ver = UiHelper.makePill(this, "\u200Ev" + AppUpdater.getCurrentVersionName(this),
                cPrimarySoft, cPrimary, 9.5f);
        ver.setPadding(dp(6), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(6));
        netRow.addView(ver, vLp);

        netRow.setOnClickListener(v -> {
            if (ip == null) {
                try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); } catch (Exception ignored) {}
            } else {
                copyText("IP", ip);
            }
        });
        tCol.addView(netRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        topRow.addView(tCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Update icon button with subtle notification dot when an update is available/downloaded
        boolean isDownloaded = downloadedUpdateApk != null && downloadedUpdateApk.exists();
        boolean hasUpd = availableUpdate != null || isDownloaded;
        int uTint = isDownloaded ? cPrimary : (hasUpd ? cWarning : cPrimary);
        int uBg = isDownloaded ? cPrimarySoft : (hasUpd ? cWarningSoft : cBgSurface);
        FrameLayout updWrap = new FrameLayout(this);
        ImageView updIcon = UiHelper.makeIconButton(this, R.drawable.ic_update, uTint, uBg, 36, v -> onUpdateActionClicked());
        if (!hasUpd) {
            updIcon.setBackground(UiHelper.rippleRoundRectBorder(cBgSurface, cBorder, dp(1), UiHelper.withAlpha(cPrimary, 38), dp(12)));
        }
        updWrap.addView(updIcon, new FrameLayout.LayoutParams(dp(36), dp(36)));
        if (hasUpd) {
            View badgeDot = new View(this);
            badgeDot.setBackground(UiHelper.roundRectBorder(isDownloaded ? cPrimary : cWarning, cBgScreen, dp(1.5f), dp(99)));
            FrameLayout.LayoutParams bdLp = new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP | Gravity.END);
            bdLp.setMargins(dp(2), dp(2), dp(2), dp(2));
            updWrap.addView(badgeDot, bdLp);
        }
        LinearLayout.LayoutParams uwLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        uwLp.setMarginStart(dp(6));
        uwLp.setMarginEnd(dp(6));
        topRow.addView(updWrap, uwLp);

        // Device name pill
        TextView devChip = UiHelper.makePill(this, "\u200E" + deviceName, cBgSurface, cTextSecondary, 10.5f);
        devChip.setBackground(UiHelper.rippleRoundRectBorder(cBgSurface, cBorder, dp(1), UiHelper.withAlpha(cPrimary, 35), dp(99)));
        devChip.setPadding(dp(9), dp(7), dp(9), dp(7));
        devChip.setMaxWidth(dp(96));
        devChip.setSingleLine(true);
        devChip.setEllipsize(TextUtils.TruncateAt.END);
        devChip.setOnClickListener(v -> promptRenameDevice());
        topRow.addView(devChip);

        headerContainer.addView(topRow);
    }

    private void renderPairedBanner() {
        pairedBannerContainer.removeAllViews();
        if (!isPaired()) {
            pairedBannerContainer.setVisibility(View.GONE);
            return;
        }
        pairedBannerContainer.setVisibility(View.VISIBLE);

        LinearLayout card = makeTintedCard(cPrimarySoft, cPrimary);
        card.setPadding(dp(12), dp(9), dp(10), dp(9));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(this);
        dot.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(8));
        row.addView(dot, dotLp);

        String lat = lastPingMs > 0 ? (" • " + lastPingMs + " ms") : "";
        TextView title = UiHelper.makeText(this, pairedPeerName + lat, cPrimary, 13f, UiHelper.WEIGHT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pingBtn = UiHelper.makePill(this, "فحص", cBlueSoft, cBlue, 11f);
        pingBtn.setOnClickListener(v -> pingConnectedPeer());
        row.addView(pingBtn);

        TextView discBtn = UiHelper.makePill(this, "قطع", cDangerSoft, cDanger, 11f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.setMarginStart(dp(6));
        discBtn.setOnClickListener(v -> {
            clearPairing();
            refreshUI();
            Toast.makeText(this, "تم قطع الاتصال", Toast.LENGTH_SHORT).show();
        });
        row.addView(discBtn, dLp);
        card.addView(row);
        pairedBannerContainer.addView(card);
    }

    private void renderFloatingSendBar() {
        floatingSendBar.removeAllViews();
        int qCount;
        long qBytes;
        synchronized (queuedFiles) {
            qCount = queuedFiles.size();
            qBytes = sumBytes(queuedFiles);
        }
        if (qCount == 0 || currentTab == TAB_APPS) {
            floatingSendBar.setVisibility(View.GONE);
            return;
        }
        floatingSendBar.setVisibility(View.VISIBLE);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(10), dp(10));
        bar.setBackground(UiHelper.roundRectBorder(cBgSurface, UiHelper.withAlpha(cPrimary, 120), dp(1.2f), dp(18)));
        UiHelper.applySoftElevation(bar, this, 6f, isDarkTheme());

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(UiHelper.roundRect(cPrimarySoft, dp(12)));
        TextView countTv = UiHelper.makeText(this, String.valueOf(qCount), cPrimary, 14f, UiHelper.WEIGHT_BOLD);
        countTv.setGravity(Gravity.CENTER);
        badge.addView(countTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bar.addView(badge, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, dp(8), 0);
        info.addView(UiHelper.makeText(this, "جاهز للإرسال • " + TransferFile.formatBytes(qBytes),
                cTextPrimary, 13f, UiHelper.WEIGHT_BOLD));
        info.addView(UiHelper.makeText(this, "اضغط لمعاينة أو تعديل القائمة", cTextMuted, 11f, UiHelper.WEIGHT_REGULAR));
        info.setOnClickListener(v -> showQueuePreviewDialog());
        badge.setOnClickListener(v -> showQueuePreviewDialog());
        bar.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView clearIv = UiHelper.makeIconButton(this, R.drawable.ic_close, cDanger, cDangerSoft, 34, v -> {
            synchronized (queuedFiles) { queuedFiles.clear(); }
            refreshUI();
        });
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        clLp.setMarginEnd(dp(6));
        bar.addView(clearIv, clLp);

        TextView actionBtn = UiHelper.makeText(this,
                isPaired() ? "إرسال" : "اتصال", Color.WHITE, 13f, UiHelper.WEIGHT_BOLD);
        actionBtn.setGravity(Gravity.CENTER);
        actionBtn.setPadding(dp(16), dp(9), dp(16), dp(9));
        actionBtn.setBackground(UiHelper.rippleGradientRoundRect(
                isDarkTheme() ? cPrimaryDeep : cPrimary,
                isDarkTheme() ? cPrimary : cPrimaryDeep,
                UiHelper.withAlpha(Color.WHITE, 55), dp(12),
                GradientDrawable.Orientation.TL_BR));
        actionBtn.setOnClickListener(v -> {
            if (isPaired()) {
                sendQueuedTo(pairedPeerIp, pairedPeerPort, pairedPeerName, pairedToken);
            } else {
                openQrScanner();
            }
        });
        bar.addView(actionBtn);

        floatingSendBar.addView(bar);
    }

    private void showQueuePreviewDialog() {
        final List<TransferFile> snap;
        synchronized (queuedFiles) {
            if (queuedFiles.isEmpty()) return;
            snap = new ArrayList<>(queuedFiles);
        }
        ScrollView sv = new ScrollView(this);
        LinearLayout listCol = new LinearLayout(this);
        listCol.setOrientation(LinearLayout.VERTICAL);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        for (final TransferFile f : snap) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(8), dp(8));
            row.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(12)));

            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            iv.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            iv.setBackground(UiHelper.roundRect(cBgSurface, dp(8)));
            iv.setTag(f.uri.toString());
            if (f.mimeType.startsWith("image/") || f.mimeType.startsWith("video/")) {
                Bitmap bm = queueThumbCache.get(f.uri.toString());
                if (bm != null) iv.setImageBitmap(bm);
                else {
                    iv.setPadding(dp(9), dp(9), dp(9), dp(9));
                    iv.setImageResource(f.mimeType.startsWith("image/") ? R.drawable.ic_photo : R.drawable.ic_video);
                    iv.setColorFilter(cTextMuted);
                    loadQueueThumbAsync(f, iv);
                }
            } else {
                int icon = R.drawable.ic_doc;
                if (f.mimeType.startsWith("audio/")) icon = R.drawable.ic_audio;
                else if (f.name.toLowerCase(Locale.US).endsWith(".apk") || f.name.toLowerCase(Locale.US).endsWith(".apks")) icon = R.drawable.ic_apps;
                iv.setPadding(dp(9), dp(9), dp(9), dp(9));
                iv.setImageResource(icon);
                iv.setColorFilter(cPrimary);
            }
            row.addView(iv, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(10), 0, dp(6), 0);
            TextView nm = UiHelper.makeText(this, f.name, cTextPrimary, 12.5f, UiHelper.WEIGHT_SEMIBOLD);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            info.addView(nm);
            info.addView(UiHelper.makeText(this, TransferFile.formatBytes(f.sizeBytes), cTextMuted, 11f, UiHelper.WEIGHT_REGULAR));
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView rm = UiHelper.makeIconButton(this, R.drawable.ic_close, cDanger, cDangerSoft, 30, v -> {
                synchronized (queuedFiles) { queuedFiles.remove(f); }
                listCol.removeView(row);
                renderFloatingSendBar();
                renderBottomNav();
                synchronized (queuedFiles) {
                    if (queuedFiles.isEmpty() && dlgRef[0] != null) dlgRef[0].dismiss();
                }
            });
            row.addView(rm);

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(6);
            listCol.addView(row, rLp);
        }
        sv.addView(listCol);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(320), snap.size() * dp(64))));

        dlgRef[0] = UiHelper.showModernDialog(this,
                "قائمة الإرسال (" + snap.size() + ")",
                "الإجمالي: " + TransferFile.formatBytes(sumBytes(snap)),
                sv, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                isPaired() ? ("إرسال إلى " + pairedPeerName) : "مسح الكل",
                isPaired() ? cPrimary : cDanger,
                () -> {
                    if (isPaired()) {
                        sendQueuedTo(pairedPeerIp, pairedPeerPort, pairedPeerName, pairedToken);
                    } else {
                        synchronized (queuedFiles) { queuedFiles.clear(); }
                        refreshUI();
                    }
                },
                "إغلاق", null);
    }

    private void renderBottomNav() {
        bottomNavContainer.removeAllViews();
        int qCount;
        synchronized (queuedFiles) { qCount = queuedFiles.size(); }
        String sendLbl = qCount > 0 ? ("إرسال (" + qCount + ")") : "إرسال";
        String appsLbl = selectedPackages.isEmpty() ? "التطبيقات" : ("التطبيقات (" + selectedPackages.size() + ")");

        bottomNavContainer.addView(makeNavItem(R.drawable.ic_send, sendLbl, TAB_SEND));
        bottomNavContainer.addView(makeNavItem(R.drawable.ic_apps, appsLbl, TAB_APPS));
        bottomNavContainer.addView(makeNavItem(R.drawable.ic_qr, "استقبال", TAB_RECEIVE));
        bottomNavContainer.addView(makeNavItem(R.drawable.ic_history, "المزيد", TAB_MORE));
    }

    private View makeNavItem(int iconRes, String label, int tabIdx) {
        boolean active = currentTab == tabIdx;
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(dp(2), dp(4), dp(2), dp(4));

        // Material 3 Active Pill centered over label
        FrameLayout pill = new FrameLayout(this);
        pill.setBackground(UiHelper.rippleRoundRect(
                active ? cPrimarySoft : Color.TRANSPARENT, UiHelper.withAlpha(cPrimary, 35), dp(99)));
        ImageView iv = UiHelper.makeIcon(this, iconRes, active ? cPrimary : cTextMuted, 20);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER);
        pill.addView(iv, ivLp);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(dp(56), dp(30));
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        item.addView(pill, pillLp);

        TextView tv = UiHelper.makeText(this, label, active ? cPrimary : cTextMuted, 11.5f,
                active ? UiHelper.WEIGHT_BOLD : UiHelper.WEIGHT_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.topMargin = dp(4);
        item.addView(tv, tvLp);

        item.setOnClickListener(v -> {
            if (currentTab == tabIdx) return;
            currentTab = tabIdx;
            if (tabIdx == TAB_APPS && !appsLoaded && !loadingApps) loadInstalledAppsAsync(false);
            refreshUIWithFade();
        });
        item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return item;
    }

    private void refreshUIWithFade() {
        refreshUI();
        contentContainer.setAlpha(0.35f);
        contentContainer.animate().alpha(1f).setDuration(150L).start();
    }

    private void refreshUI() {
        renderHeader();
        renderPairedBanner();
        renderFloatingSendBar();
        renderBottomNav();
        contentContainer.removeAllViews();

        if (currentTab == TAB_APPS) {
            renderAppsTab(contentContainer);
            return;
        }

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(6), dp(16), dp(20));

        if (currentTab == TAB_SEND) renderSendTab(body);
        else if (currentTab == TAB_RECEIVE) renderReceiveTab(body);
        else renderMoreTab(body);

        sv.addView(body);
        contentContainer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // ==================== TAB 1: SEND (HERO + 2x2 QUICK ACTIONS + RADAR) ====================

    private void renderSendTab(LinearLayout body) {
        // 1. Prominent Teal Gradient Hero Card
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(16), dp(18), dp(16), dp(18));
        hero.setBackground(UiHelper.rippleGradientRoundRect(
                isDarkTheme() ? Color.parseColor("#0F766E") : Color.parseColor("#0D9488"),
                isDarkTheme() ? Color.parseColor("#0B4F4A") : Color.parseColor("#0F766E"),
                UiHelper.withAlpha(Color.WHITE, 50), dp(22),
                GradientDrawable.Orientation.TL_BR));
        UiHelper.applySoftElevation(hero, this, 4f, isDarkTheme());

        FrameLayout heroIconWrap = new FrameLayout(this);
        heroIconWrap.setBackground(UiHelper.roundRect(UiHelper.withAlpha(Color.WHITE, 46), dp(15)));
        ImageView hIv = UiHelper.makeIcon(this, R.drawable.ic_send, Color.WHITE, 25);
        heroIconWrap.addView(hIv, new FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER));
        hero.addView(heroIconWrap, new LinearLayout.LayoutParams(dp(50), dp(50)));

        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);
        heroText.setPadding(dp(13), 0, dp(8), 0);
        heroText.addView(UiHelper.makeText(this, "إرسال الملفات", Color.WHITE, 17.5f, UiHelper.WEIGHT_BOLD));
        TextView hSub = UiHelper.makeText(this, "صور، فيديو، صوت، مستندات وAPK",
                UiHelper.withAlpha(Color.WHITE, 222), 12f, UiHelper.WEIGHT_REGULAR);
        hSub.setPadding(0, dp(3), 0, 0);
        heroText.addView(hSub);
        hero.addView(heroText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView heroPill = UiHelper.makePill(this, "اختر", UiHelper.withAlpha(Color.WHITE, 54), Color.WHITE, 12f);
        hero.addView(heroPill);
        hero.setOnClickListener(v -> openTabbedPicker(MediaPickerActivity.TAB_ALL));
        body.addView(hero, marginBottomLp(11));

        // 2. Balanced 2x2 Quick Action Grid (zero horizontal cutoff, direct folder & file browser!)
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(makeQuickTile(R.drawable.ic_photo, "صور وفيديو", "شبكة معاينة سريعة", cPrimary, cPrimarySoft,
                v -> openTabbedPicker(MediaPickerActivity.TAB_IMAGES)), weightLp(0, 5));
        row1.addView(makeQuickTile(R.drawable.ic_folder, "مجلد كامل", "إرسال كل ما بداخله", cBlue, cBlueSoft,
                v -> launchFolderPickerDirect()), weightLp(5, 0));
        body.addView(row1, marginBottomLp(10));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(makeQuickTile(R.drawable.ic_doc, "متصفح الملفات", "اختيار من الذاكرة", cPurple, cPurpleSoft,
                v -> launchSystemFilePickerDirect()), weightLp(0, 5));
        row2.addView(makeQuickTile(R.drawable.ic_download, "مشاركة التطبيق", "QR أو بلوتوث أو APK", cWarning, cWarningSoft,
                v -> openShareSelfApkDialog()), weightLp(5, 0));
        body.addView(row2, marginBottomLp(10));

        // Slim Text / Link Beam row
        LinearLayout textBar = makeCard();
        textBar.setPadding(dp(13), dp(10), dp(13), dp(10));
        LinearLayout tbRow = new LinearLayout(this);
        tbRow.setOrientation(LinearLayout.HORIZONTAL);
        tbRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout tIcon = new FrameLayout(this);
        tIcon.setBackground(UiHelper.roundRect(cBlueSoft, dp(9)));
        tIcon.addView(UiHelper.makeIcon(this, R.drawable.ic_text, cBlue, 16),
                new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        tbRow.addView(tIcon, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView tbTxt = UiHelper.makeText(this, "إرسال نص أو رابط سريع (QR / ملف)", cTextPrimary, 12.5f, UiHelper.WEIGHT_SEMIBOLD);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tbLp.setMarginStart(dp(10));
        tbRow.addView(tbTxt, tbLp);
        tbRow.addView(UiHelper.makePill(this, "فتح", cBlueSoft, cBlue, 11f));
        textBar.addView(tbRow);
        textBar.setOnClickListener(v -> promptTextBeam());
        body.addView(textBar, marginBottomLp(12));

        // 3. Nearby Devices & Live Radar Discovery Card
        LinearLayout peersCard = makeCard();
        peersCard.setPadding(dp(16), dp(14), dp(16), dp(16));

        LinearLayout pHdr = new LinearLayout(this);
        pHdr.setOrientation(LinearLayout.HORIZONTAL);
        pHdr.setGravity(Gravity.CENTER_VERTICAL);
        pHdr.addView(UiHelper.makeText(this, "الأجهزة القريبة", cTextPrimary, 15.5f, UiHelper.WEIGHT_BOLD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView ipBtn = UiHelper.makePill(this, "عنوان يدوي", cBgSurfaceAlt, cBlue, 11.5f);
        ipBtn.setOnClickListener(v -> promptManualIpPair());
        pHdr.addView(ipBtn);
        peersCard.addView(pHdr);

        if (nearbyPeers.isEmpty()) {
            LinearLayout radarBox = new LinearLayout(this);
            radarBox.setOrientation(LinearLayout.VERTICAL);
            radarBox.setGravity(Gravity.CENTER_HORIZONTAL);
            radarBox.setPadding(0, dp(8), 0, dp(4));

            RadarPulseView radar = new RadarPulseView(this);
            radar.setAccentColor(cPrimary);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(128), dp(128));
            rLp.gravity = Gravity.CENTER_HORIZONTAL;
            radarBox.addView(radar, rLp);

            TextView waitTitle = UiHelper.makeText(this, "جارٍ البحث عن أجهزة قريبة...",
                    cTextPrimary, 13.5f, UiHelper.WEIGHT_SEMIBOLD);
            waitTitle.setGravity(Gravity.CENTER);
            waitTitle.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            LinearLayout.LayoutParams wtLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wtLp.topMargin = dp(4);
            radarBox.addView(waitTitle, wtLp);

            TextView waitSub = UiHelper.makeText(this, "افتح التطبيق على الهاتف الآخر على نفس الشبكة أو Hotspot",
                    cTextMuted, 11.5f, UiHelper.WEIGHT_REGULAR);
            waitSub.setGravity(Gravity.CENTER);
            waitSub.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            LinearLayout.LayoutParams wsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wsLp.topMargin = dp(4);
            wsLp.leftMargin = dp(6);
            wsLp.rightMargin = dp(6);
            radarBox.addView(waitSub, wsLp);
            peersCard.addView(radarBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            for (final PeerDevice peer : nearbyPeers) {
                boolean isThisPaired = isPaired() && peer.ip.equals(pairedPeerIp);
                LinearLayout pRow = new LinearLayout(this);
                pRow.setOrientation(LinearLayout.HORIZONTAL);
                pRow.setGravity(Gravity.CENTER_VERTICAL);
                pRow.setPadding(dp(11), dp(10), dp(11), dp(10));
                pRow.setBackground(UiHelper.roundRectBorder(
                        isThisPaired ? cPrimarySoft : cBgSurfaceAlt,
                        isThisPaired ? cPrimary : cBorder,
                        dp(isThisPaired ? 1.5f : 1f), dp(14)));

                FrameLayout phWrap = new FrameLayout(this);
                phWrap.setBackground(UiHelper.roundRect(UiHelper.withAlpha(isThisPaired ? cPrimary : cBlue, 32), dp(11)));
                phWrap.addView(UiHelper.makeIcon(this, R.drawable.ic_phone, isThisPaired ? cPrimary : cBlue, 20),
                        new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
                pRow.addView(phWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

                LinearLayout pInfo = new LinearLayout(this);
                pInfo.setOrientation(LinearLayout.VERTICAL);
                pInfo.setPadding(dp(10), 0, dp(8), 0);
                pInfo.addView(UiHelper.makeText(this, peer.name, cTextPrimary, 13.5f, UiHelper.WEIGHT_BOLD));
                pInfo.addView(UiHelper.makeText(this, isThisPaired ? (peer.ip + " • متصل الآن") : peer.ip,
                        isThisPaired ? cPrimary : cTextMuted, 11.5f, UiHelper.WEIGHT_REGULAR));
                pRow.addView(pInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (isThisPaired) {
                    TextView sBtn = UiHelper.makePill(this, "إرسال", cPrimary, Color.WHITE, 12f);
                    sBtn.setOnClickListener(v -> sendQueuedTo(peer.ip, peer.port, peer.name, pairedToken));
                    pRow.addView(sBtn);
                } else {
                    TextView cBtn = UiHelper.makePill(this, "اتصال", cBlue, Color.WHITE, 12f);
                    cBtn.setOnClickListener(v -> connectWithPin(peer.ip, peer.port, peer.name));
                    pRow.addView(cBtn);
                }
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pLp.topMargin = dp(8);
                peersCard.addView(pRow, pLp);
            }
        }

        if (!isPaired()) {
            LinearLayout scanBtn = new LinearLayout(this);
            scanBtn.setOrientation(LinearLayout.HORIZONTAL);
            scanBtn.setGravity(Gravity.CENTER);
            scanBtn.setPadding(dp(14), dp(12), dp(14), dp(12));
            scanBtn.setBackground(UiHelper.rippleRoundRectBorder(
                    cPrimarySoft, UiHelper.withAlpha(cPrimary, 110), dp(1),
                    UiHelper.withAlpha(cPrimary, 45), dp(14)));
            scanBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_qr, cPrimary, 19));
            TextView scanTxt = UiHelper.makeText(this, "مسح باركود QR للاتصال الفوري", cPrimary, 13f, UiHelper.WEIGHT_BOLD);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.setMarginStart(dp(8));
            scanBtn.addView(scanTxt, stLp);
            scanBtn.setOnClickListener(v -> openQrScanner());
            LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sbLp.topMargin = dp(12);
            peersCard.addView(scanBtn, sbLp);
        }

        body.addView(peersCard);
    }

    private View makeQuickTile(int iconRes, String title, String sub, int tint, int softBg, View.OnClickListener l) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(11), dp(12), dp(10), dp(12));
        tile.setBackground(UiHelper.rippleRoundRectBorder(cBgSurface, cBorder, dp(1),
                UiHelper.withAlpha(tint, 38), dp(16)));
        UiHelper.applySoftElevation(tile, this, 1f, isDarkTheme());

        FrameLayout iw = new FrameLayout(this);
        iw.setBackground(UiHelper.roundRect(softBg, dp(11)));
        iw.addView(UiHelper.makeIcon(this, iconRes, tint, 19),
                new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
        tile.addView(iw, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(9), 0, 0, 0);
        TextView t = UiHelper.makeText(this, title, cTextPrimary, 12.5f, UiHelper.WEIGHT_BOLD);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        TextView s = UiHelper.makeText(this, sub, cTextMuted, 10.5f, UiHelper.WEIGHT_REGULAR);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(2);
        col.addView(s, sLp);
        tile.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tile.setOnClickListener(l);
        return tile;
    }

    // ==================== TAB 2: INSTALLED APPS (SHAREIT-STYLE) ====================

    private void renderAppsTab(LinearLayout container) {
        LinearLayout topControls = new LinearLayout(this);
        topControls.setOrientation(LinearLayout.VERTICAL);
        topControls.setPadding(dp(14), dp(4), dp(14), dp(8));

        // Embedded search bar with clear button
        LinearLayout searchBar = UiHelper.makeSearchBar(
                this, "بحث في التطبيقات المثبتة...",
                cBgSurface, cBorder, cTextPrimary, cTextMuted, cPrimary,
                q -> {
                    appsSearchQuery = q.trim().toLowerCase(Locale.US);
                    filterAndSortApps();
                });
        if (!appsSearchQuery.isEmpty()) {
            for (int i = 0; i < searchBar.getChildCount(); i++) {
                if (searchBar.getChildAt(i) instanceof EditText) {
                    ((EditText) searchBar.getChildAt(i)).setText(appsSearchQuery);
                    break;
                }
            }
        }
        topControls.addView(searchBar);

        // Filter & Sort chips row
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setPadding(0, dp(9), 0, 0);

        // Segmented User / All filter pills
        TextView userChip = UiHelper.makePill(this, "المستخدم",
                !showSystemApps ? cPrimary : cBgSurface,
                !showSystemApps ? Color.WHITE : cTextSecondary, 11.5f);
        userChip.setBackground(UiHelper.rippleRoundRectBorder(
                !showSystemApps ? cPrimary : cBgSurface,
                !showSystemApps ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(99)));
        userChip.setOnClickListener(v -> {
            if (!showSystemApps) return;
            showSystemApps = false;
            filterAndSortApps();
            refreshUI();
        });
        chips.addView(userChip);

        TextView sysChip = UiHelper.makePill(this, "مع النظام",
                showSystemApps ? cWarning : cBgSurface,
                showSystemApps ? Color.WHITE : cTextSecondary, 11.5f);
        sysChip.setBackground(UiHelper.rippleRoundRectBorder(
                showSystemApps ? cWarning : cBgSurface,
                showSystemApps ? cWarning : cBorder,
                dp(1), UiHelper.withAlpha(cWarning, 40), dp(99)));
        LinearLayout.LayoutParams syLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        syLp.setMarginStart(dp(6));
        sysChip.setOnClickListener(v -> {
            if (showSystemApps) return;
            showSystemApps = true;
            filterAndSortApps();
            refreshUI();
        });
        chips.addView(sysChip, syLp);

        String sortLbl = appsSortMode == InstalledAppsHelper.SORT_SIZE ? "الحجم"
                : (appsSortMode == InstalledAppsHelper.SORT_RECENT ? "الأحدث" : "الاسم");
        TextView sortChip = UiHelper.makePill(this, "الترتيب: " + sortLbl, cBgSurface, cTextSecondary, 11.5f);
        sortChip.setBackground(UiHelper.rippleRoundRectBorder(
                cBgSurface, cBorder, dp(1), UiHelper.withAlpha(cPrimary, 35), dp(99)));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.setMarginStart(dp(8));
        sortChip.setOnClickListener(v -> {
            appsSortMode = (appsSortMode + 1) % 3;
            filterAndSortApps();
            refreshUI();
        });
        chips.addView(sortChip, scLp);

        ImageView reloadBtn = UiHelper.makeIconButton(this, R.drawable.ic_update, cPrimary, cPrimarySoft, 30,
                v -> loadInstalledAppsAsync(true));
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        rlLp.setMarginStart(dp(8));
        chips.addView(reloadBtn, rlLp);

        hsv.addView(chips);
        topControls.addView(hsv);
        container.addView(topControls);

        appsLoadingBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        appsLoadingBar.setIndeterminate(true);
        appsLoadingBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(cPrimary));
        appsLoadingBar.setVisibility(loadingApps ? View.VISIBLE : View.GONE);
        container.addView(appsLoadingBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        appsEmptyTv = UiHelper.makeText(this, "جارٍ قراءة التطبيقات المثبتة...", cTextMuted, 13.5f, UiHelper.WEIGHT_REGULAR);
        appsEmptyTv.setGravity(Gravity.CENTER);
        appsEmptyTv.setPadding(dp(20), dp(36), dp(20), dp(36));
        appsEmptyTv.setVisibility(visibleApps.isEmpty() ? View.VISIBLE : View.GONE);
        container.addView(appsEmptyTv);

        appsAdapter = new AppsListAdapter();
        ListView lv = new ListView(this);
        lv.setAdapter(appsAdapter);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setSelector(android.R.color.transparent);
        lv.setPadding(dp(14), dp(2), dp(14), dp(10));
        lv.setClipToPadding(false);
        lv.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleApps.size()) return;
            InstalledAppsHelper.AppEntry app = visibleApps.get(position);
            if (selectedPackages.contains(app.packageName)) selectedPackages.remove(app.packageName);
            else selectedPackages.add(app.packageName);
            appsAdapter.notifyDataSetChanged();
            renderBottomNav();
            updateAppsActionBar();
        });
        lv.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleApps.size()) return false;
            showSingleAppActionsDialog(visibleApps.get(position));
            return true;
        });
        container.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Sticky bottom action bar when apps are selected (zero scroll reset on toggle!)
        appsActionBar = new LinearLayout(this);
        appsActionBar.setOrientation(LinearLayout.HORIZONTAL);
        appsActionBar.setGravity(Gravity.CENTER_VERTICAL);
        appsActionBar.setBackgroundColor(cBgSurface);
        appsActionBar.setPadding(dp(14), dp(10), dp(14), dp(10));
        UiHelper.applySoftElevation(appsActionBar, this, 6f, isDarkTheme());
        appsActionBar.setVisibility(selectedPackages.isEmpty() ? View.GONE : View.VISIBLE);

        TextView clearSel = UiHelper.makePill(this, "مسح", cDangerSoft, cDanger, 12f);
        clearSel.setOnClickListener(v -> {
            selectedPackages.clear();
            appsAdapter.notifyDataSetChanged();
            renderBottomNav();
            updateAppsActionBar();
        });
        appsActionBar.addView(clearSel);

        appsBarConfirmBtn = UiHelper.makeText(this, "إضافة المحدد للإرسال (" + selectedPackages.size() + ")",
                Color.WHITE, 13f, UiHelper.WEIGHT_BOLD);
        appsBarConfirmBtn.setGravity(Gravity.CENTER);
        appsBarConfirmBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        appsBarConfirmBtn.setBackground(UiHelper.rippleGradientRoundRect(
                isDarkTheme() ? cPrimaryDeep : cPrimary,
                isDarkTheme() ? cPrimary : cPrimaryDeep,
                UiHelper.withAlpha(Color.WHITE, 55), dp(13),
                GradientDrawable.Orientation.TL_BR));
        appsBarConfirmBtn.setOnClickListener(v -> queueSelectedInstalledApps());
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        abLp.setMarginStart(dp(8));
        appsActionBar.addView(appsBarConfirmBtn, abLp);
        container.addView(appsActionBar);

        if (!appsLoaded && !loadingApps) loadInstalledAppsAsync(false);
    }

    private void updateAppsActionBar() {
        if (appsActionBar != null) {
            appsActionBar.setVisibility(selectedPackages.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (appsBarConfirmBtn != null) {
            appsBarConfirmBtn.setText("إضافة المحدد للإرسال (" + selectedPackages.size() + ")");
        }
    }

    private void loadInstalledAppsAsync(boolean force) {
        loadingApps = true;
        if (appsLoadingBar != null) appsLoadingBar.setVisibility(View.VISIBLE);
        transferExec.execute(() -> {
            List<InstalledAppsHelper.AppEntry> list = InstalledAppsHelper.loadAll(MainActivity.this, force);
            mainHandler.post(() -> {
                allInstalledApps.clear();
                allInstalledApps.addAll(list);
                appsLoaded = true;
                loadingApps = false;
                filterAndSortApps();
                if (appsLoadingBar != null) appsLoadingBar.setVisibility(View.GONE);
            });
        });
    }

    private void filterAndSortApps() {
        visibleApps.clear();
        for (InstalledAppsHelper.AppEntry a : allInstalledApps) {
            if (!showSystemApps && a.isSystem) continue;
            if (!appsSearchQuery.isEmpty()) {
                boolean hit = a.label.toLowerCase(Locale.US).contains(appsSearchQuery)
                        || a.packageName.toLowerCase(Locale.US).contains(appsSearchQuery);
                if (!hit) continue;
            }
            visibleApps.add(a);
        }
        if (appsSortMode == InstalledAppsHelper.SORT_SIZE) {
            Collections.sort(visibleApps, (a, b) -> Long.compare(b.totalSplitSizeBytes, a.totalSplitSizeBytes));
        } else if (appsSortMode == InstalledAppsHelper.SORT_RECENT) {
            Collections.sort(visibleApps, (a, b) -> Long.compare(b.lastUpdateMs, a.lastUpdateMs));
        } else {
            Collections.sort(visibleApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
        }
        if (appsAdapter != null) appsAdapter.notifyDataSetChanged();
        if (appsEmptyTv != null) {
            if (visibleApps.isEmpty()) {
                appsEmptyTv.setVisibility(View.VISIBLE);
                appsEmptyTv.setText(loadingApps ? "جارٍ قراءة التطبيقات المثبتة..." : "لا توجد تطبيقات مطابقة");
            } else {
                appsEmptyTv.setVisibility(View.GONE);
            }
        }
    }

    private void queueSelectedInstalledApps() {
        if (selectedPackages.isEmpty()) return;
        final List<InstalledAppsHelper.AppEntry> chosen = new ArrayList<>();
        boolean hasSplit = false;
        for (InstalledAppsHelper.AppEntry a : allInstalledApps) {
            if (selectedPackages.contains(a.packageName)) {
                chosen.add(a);
                if (a.isSplit) hasSplit = true;
            }
        }
        if (!hasSplit) {
            synchronized (queuedFiles) {
                for (InstalledAppsHelper.AppEntry a : chosen) {
                    TransferFile tf = InstalledAppsHelper.toBaseTransferFile(a);
                    addUniqueQueueItem(tf);
                }
            }
            selectedPackages.clear();
            currentTab = TAB_SEND;
            refreshUI();
            Toast.makeText(this, "تمت إضافة " + chosen.size() + " تطبيق لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
            return;
        }
        // Offer Split APK bundling (.apks) when any selected app uses Play Store splits!
        LinearLayout splitChoices = new LinearLayout(this);
        splitChoices.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] splitDlg = new AlertDialog[1];
        LinearLayout optBundle = UiHelper.makeDialogOptionRow(this, R.drawable.ic_apps,
                cPrimary, cPrimarySoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "تجميع حزمة كاملة (.apks)", "موصى به ليعمل التطبيق على الهاتف الآخر",
                v -> {
                    if (splitDlg[0] != null) splitDlg[0].dismiss();
                    addAppsWithBundling(chosen, true);
                });
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        obLp.bottomMargin = dp(8);
        splitChoices.addView(optBundle, obLp);

        splitChoices.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_doc,
                cBlue, cBlueSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "إرسال base.apk فقط", "حجم أصغر — قد لا يعمل للتطبيقات المقسّمة",
                v -> {
                    if (splitDlg[0] != null) splitDlg[0].dismiss();
                    addAppsWithBundling(chosen, false);
                }));

        splitDlg[0] = UiHelper.showModernDialog(this,
                "تطبيقات مقسّمة (Split APK)",
                "بعض التطبيقات المختارة مقسّمة إلى عدة ملفات. اختر طريقة الإرسال:",
                splitChoices, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                null, 0, null, "إلغاء", null);
    }

    private void addAppsWithBundling(List<InstalledAppsHelper.AppEntry> chosen, boolean bundleSplits) {
        Toast.makeText(this, "جارٍ تجهيز التطبيقات...", Toast.LENGTH_SHORT).show();
        transferExec.execute(() -> {
            int added = 0;
            for (InstalledAppsHelper.AppEntry a : chosen) {
                try {
                    TransferFile tf = (a.isSplit && bundleSplits)
                            ? InstalledAppsHelper.buildSplitBundle(MainActivity.this, a)
                            : InstalledAppsHelper.toBaseTransferFile(a);
                    synchronized (queuedFiles) { addUniqueQueueItem(tf); }
                    added++;
                } catch (Exception ignored) {}
            }
            final int count = added;
            mainHandler.post(() -> {
                selectedPackages.clear();
                currentTab = TAB_SEND;
                refreshUI();
                Toast.makeText(MainActivity.this, "تمت إضافة " + count + " تطبيق لقائمة الإرسال", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void showSingleAppActionsDialog(final InstalledAppsHelper.AppEntry app) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dlg = new AlertDialog[1];

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.bottomMargin = dp(8);

        if (app.isSplit) {
            body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_apps,
                    cPrimary, cPrimarySoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                    "تجميع حزمة كاملة (.apks)", "إضافة كل أجزاء التطبيق للإرسال",
                    v -> {
                        if (dlg[0] != null) dlg[0].dismiss();
                        addAppsWithBundling(Collections.singletonList(app), true);
                    }), gap);
        }

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_send,
                cBlue, cBlueSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                app.isSplit ? "إضافة base.apk لقائمة الإرسال" : "إضافة لقائمة الإرسال",
                "لإرساله إلى الهاتف المقترن مباشرةً",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    synchronized (queuedFiles) { addUniqueQueueItem(InstalledAppsHelper.toBaseTransferFile(app)); }
                    Toast.makeText(this, "تمت الإضافة لقائمة الإرسال", Toast.LENGTH_SHORT).show();
                    renderBottomNav();
                }), gap);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_globe,
                cPurple, cPurpleSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "مشاركة عبر تطبيق آخر", "بلوتوث / واتساب / تيليجرام / Quick Share",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    shareInstalledAppViaSystem(app);
                }), gap);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_download,
                cWarning, cWarningSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "حفظ نسخة APK على الجهاز", "داخل مجلد Downloads/QuickBeam",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    saveInstalledAppCopy(app);
                }));

        dlg[0] = UiHelper.showModernDialog(this,
                app.label,
                "الحجم: " + TransferFile.formatBytes(app.totalSplitSizeBytes) + (app.isSplit ? "  •  Split APK" : ""),
                body, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                null, 0, null, "إلغاء", null);
    }

    private void shareInstalledAppViaSystem(InstalledAppsHelper.AppEntry app) {
        try {
            TransferFile tf = InstalledAppsHelper.toBaseTransferFile(app);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(InstalledApkProvider.APK_MIME);
            send.putExtra(Intent.EXTRA_STREAM, tf.uri);
            send.putExtra(Intent.EXTRA_SUBJECT, tf.name);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newUri(getContentResolver(), tf.name, tf.uri));
            startActivity(Intent.createChooser(send, "مشاركة " + app.label + " عبر..."));
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح مشاركة النظام", Toast.LENGTH_SHORT).show();
        }
    }

    private void saveInstalledAppCopy(InstalledAppsHelper.AppEntry app) {
        transferExec.execute(() -> {
            StorageHelper.SavedTarget target = null;
            boolean ok = false;
            try {
                TransferFile tf = InstalledAppsHelper.toBaseTransferFile(app);
                target = StorageHelper.openDownloadSink(MainActivity.this, tf.name, tf.mimeType);
                try (InputStream is = new java.io.FileInputStream(app.sourceDir)) {
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = is.read(buf)) != -1) target.stream.write(buf, 0, n);
                    target.stream.flush();
                } finally {
                    try { target.stream.close(); } catch (Exception ignored) {}
                }
                ok = true;
            } catch (Exception ignored) {
            } finally {
                StorageHelper.finalizeTarget(MainActivity.this, target, ok);
            }
            final boolean done = ok;
            final String path = target != null ? target.displayPath : "Downloads/QuickBeam";
            mainHandler.post(() -> Toast.makeText(MainActivity.this,
                    done ? ("تم الحفظ في: " + path) : "تعذر حفظ APK", Toast.LENGTH_LONG).show());
        });
    }

    private static final class AppRowHolder {
        LinearLayout row;
        ImageView iconIv;
        TextView nameTv;
        TextView splitTag;
        TextView metaTv;
        ImageView checkIv;
        TextView optBtn;
    }

    private class AppsListAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleApps.size(); }
        @Override public Object getItem(int pos) { return visibleApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            AppRowHolder h;
            if (convertView == null) {
                h = new AppRowHolder();
                LinearLayout outer = new LinearLayout(MainActivity.this);
                outer.setOrientation(LinearLayout.VERTICAL);
                outer.setPadding(0, dp(3), 0, dp(3));

                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(11), dp(9), dp(10), dp(9));

                ImageView iconIv = new ImageView(MainActivity.this);
                row.addView(iconIv, new LinearLayout.LayoutParams(dp(44), dp(44)));

                LinearLayout info = new LinearLayout(MainActivity.this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(dp(11), 0, dp(8), 0);

                LinearLayout nameRow = new LinearLayout(MainActivity.this);
                nameRow.setOrientation(LinearLayout.HORIZONTAL);
                nameRow.setGravity(Gravity.CENTER_VERTICAL);
                TextView nameTv = UiHelper.makeText(MainActivity.this, "", cTextPrimary, 13.5f, UiHelper.WEIGHT_SEMIBOLD);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                nameRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView splitTag = UiHelper.makePill(MainActivity.this, "Split", cWarningSoft, cWarning, 9.5f);
                splitTag.setPadding(dp(6), dp(2), dp(6), dp(2));
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                spLp.setMarginStart(dp(5));
                nameRow.addView(splitTag, spLp);
                info.addView(nameRow);

                TextView metaTv = UiHelper.makeText(MainActivity.this, "", cTextMuted, 11.5f, UiHelper.WEIGHT_REGULAR);
                LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mtLp.topMargin = dp(2);
                info.addView(metaTv, mtLp);
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView optBtn = UiHelper.makePill(MainActivity.this, "خيارات", cBgSurfaceAlt, cBlue, 11f);
                LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                obLp.setMarginEnd(dp(8));
                row.addView(optBtn, obLp);

                ImageView checkIv = new ImageView(MainActivity.this);
                row.addView(checkIv, new LinearLayout.LayoutParams(dp(24), dp(24)));

                outer.addView(row);
                h.row = row;
                h.iconIv = iconIv;
                h.nameTv = nameTv;
                h.splitTag = splitTag;
                h.metaTv = metaTv;
                h.optBtn = optBtn;
                h.checkIv = checkIv;
                outer.setTag(h);
                convertView = outer;
            } else {
                h = (AppRowHolder) convertView.getTag();
            }

            final InstalledAppsHelper.AppEntry app = visibleApps.get(pos);
            final boolean isSel = selectedPackages.contains(app.packageName);

            h.row.setBackground(UiHelper.roundRectBorder(
                    isSel ? cPrimarySoft : cBgSurface,
                    isSel ? cPrimary : cBorder,
                    dp(isSel ? 1.5f : 1f), dp(14)));

            Drawable d = InstalledAppsHelper.getIcon(MainActivity.this, app.packageName);
            if (d != null) h.iconIv.setImageDrawable(d);
            else h.iconIv.setImageResource(R.drawable.ic_apps);

            h.nameTv.setText(app.label);
            h.splitTag.setVisibility(app.isSplit ? View.VISIBLE : View.GONE);
            String verPart = (app.versionName != null && !app.versionName.isEmpty()) ? ("v" + app.versionName + "  •  ") : "";
            h.metaTv.setText(verPart + TransferFile.formatBytes(app.totalSplitSizeBytes));

            h.optBtn.setBackground(UiHelper.roundRect(isSel ? UiHelper.withAlpha(cPrimary, 35) : cBgSurfaceAlt, dp(99)));
            h.optBtn.setTextColor(isSel ? cPrimary : cBlue);
            h.optBtn.setOnClickListener(v -> showSingleAppActionsDialog(app));

            if (isSel) {
                h.checkIv.setPadding(dp(4), dp(4), dp(4), dp(4));
                h.checkIv.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
                h.checkIv.setImageResource(R.drawable.ic_check);
                h.checkIv.setColorFilter(isDarkTheme() ? Color.parseColor("#042F2E") : Color.WHITE);
            } else {
                h.checkIv.setPadding(0, 0, 0, 0);
                h.checkIv.setImageDrawable(null);
                h.checkIv.setBackground(UiHelper.roundRectBorder(Color.TRANSPARENT, cBorder, dp(1.8f), dp(99)));
            }

            return convertView;
        }
    }

    // ==================== TAB 3: RECEIVE (QR & WEB SHARE) ====================

    private void renderReceiveTab(LinearLayout body) {
        String ip = NetworkUtils.getLocalIp();
        LinearLayout card = makeCard();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));

        TextView pinLbl = UiHelper.makeText(this, "امسح الباركود أو أدخل الباسورد للاتصال",
                cTextPrimary, 14f, UiHelper.WEIGHT_BOLD);
        card.addView(pinLbl);

        TextView pinSub = UiHelper.makeText(this, "الاتصال مشفّر ومباشر بدون إنترنت أو إعلانات",
                cTextMuted, 11.5f, UiHelper.WEIGHT_REGULAR);
        pinSub.setPadding(0, dp(3), 0, 0);
        card.addView(pinSub);

        if (ip != null) {
            String payload = QrHelper.buildPairingPayload(ip, tcpPort, pairingPin, deviceName);
            Bitmap qr = QrHelper.generateQrBitmap(payload, dp(200));
            if (qr != null) {
                LinearLayout qrWrap = new LinearLayout(this);
                qrWrap.setGravity(Gravity.CENTER);
                qrWrap.setPadding(dp(12), dp(12), dp(12), dp(12));
                qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(20)));
                UiHelper.applySoftElevation(qrWrap, this, 3f, isDarkTheme());
                ImageView qrIv = new ImageView(this);
                qrIv.setImageBitmap(qr);
                qrWrap.addView(qrIv, new LinearLayout.LayoutParams(dp(186), dp(186)));
                LinearLayout.LayoutParams qwLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qwLp.topMargin = dp(14);
                card.addView(qrWrap, qwLp);
            }
        }

        String displayed = showPassword ? pairingPin : pairingPin.replaceAll(".", "•");
        LinearLayout pwRow = new LinearLayout(this);
        pwRow.setOrientation(LinearLayout.HORIZONTAL);
        pwRow.setGravity(Gravity.CENTER);
        pwRow.setPadding(dp(18), dp(10), dp(14), dp(10));
        pwRow.setBackground(UiHelper.roundRectBorder(cPrimarySoft, UiHelper.withAlpha(cPrimary, 160), dp(1.5f), dp(16)));
        pwRow.addView(UiHelper.makeIcon(this, R.drawable.ic_lock, cPrimary, 18));
        TextView pwVal = UiHelper.makeText(this, displayed, cPrimary, 23f, UiHelper.WEIGHT_BOLD);
        pwVal.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.setMarginStart(dp(10));
        pvLp.setMarginEnd(dp(12));
        pwRow.addView(pwVal, pvLp);

        TextView eyeBtn = UiHelper.makePill(this, showPassword ? "إخفاء" : "إظهار", cBgSurface, cPrimary, 11f);
        eyeBtn.setOnClickListener(v -> { showPassword = !showPassword; refreshUI(); });
        pwRow.addView(eyeBtn);

        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwLp.topMargin = dp(14);
        card.addView(pwRow, pwLp);

        LinearLayout pwBtns = new LinearLayout(this);
        pwBtns.setOrientation(LinearLayout.HORIZONTAL);
        pwBtns.setPadding(0, dp(12), 0, 0);

        TextView changePwBtn = UiHelper.makeText(this, "تغيير الباسورد", Color.WHITE, 12.5f, UiHelper.WEIGHT_SEMIBOLD);
        changePwBtn.setGravity(Gravity.CENTER);
        changePwBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        changePwBtn.setBackground(UiHelper.rippleGradientRoundRect(
                isDarkTheme() ? cPrimaryDeep : cPrimary,
                isDarkTheme() ? cPrimary : cPrimaryDeep,
                UiHelper.withAlpha(Color.WHITE, 55), dp(12),
                GradientDrawable.Orientation.TL_BR));
        changePwBtn.setOnClickListener(v -> promptChangePassword());
        pwBtns.addView(changePwBtn, weightLp(0, 4));

        TextView randBtn = UiHelper.makeText(this, "رمز عشوائي", cPrimary, 12.5f, UiHelper.WEIGHT_SEMIBOLD);
        randBtn.setGravity(Gravity.CENTER);
        randBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        randBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 45), dp(12)));
        randBtn.setOnClickListener(v -> {
            fixedPassword = false;
            prefs.edit().putBoolean(KEY_FIXED_PW, false).apply();
            regeneratePin();
            refreshUI();
            Toast.makeText(this, "تم توليد رمز جديد", Toast.LENGTH_SHORT).show();
        });
        pwBtns.addView(randBtn, weightLp(4, 0));
        card.addView(pwBtns, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout fixedBtn = new LinearLayout(this);
        fixedBtn.setOrientation(LinearLayout.HORIZONTAL);
        fixedBtn.setGravity(Gravity.CENTER);
        fixedBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        fixedBtn.setBackground(UiHelper.rippleRoundRectBorder(
                fixedPassword ? cPrimarySoft : cBgSurfaceAlt,
                fixedPassword ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(12)));
        if (fixedPassword) {
            fixedBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_check, cPrimary, 15));
        }
        TextView fxTv = UiHelper.makeText(this,
                fixedPassword ? "تثبيت الباسورد دائمًا: مفعّل" : "تثبيت الباسورد دائمًا: موقّف",
                fixedPassword ? cPrimary : cTextSecondary, 12f, UiHelper.WEIGHT_SEMIBOLD);
        LinearLayout.LayoutParams fxTxtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (fixedPassword) fxTxtLp.setMarginStart(dp(6));
        fixedBtn.addView(fxTv, fxTxtLp);
        fixedBtn.setOnClickListener(v -> {
            fixedPassword = !fixedPassword;
            prefs.edit().putBoolean(KEY_FIXED_PW, fixedPassword).putString(KEY_CUSTOM_PW, pairingPin).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fxLp.topMargin = dp(8);
        card.addView(fixedBtn, fxLp);

        if (ip != null) {
            LinearLayout ipBox = new LinearLayout(this);
            ipBox.setOrientation(LinearLayout.HORIZONTAL);
            ipBox.setGravity(Gravity.CENTER);
            ipBox.setPadding(dp(12), dp(7), dp(12), dp(7));
            ipBox.setBackground(UiHelper.rippleRoundRect(cBgSurfaceAlt, UiHelper.withAlpha(cBlue, 35), dp(99)));
            ipBox.addView(UiHelper.makeIcon(this, R.drawable.ic_copy, cBlue, 14));
            TextView ipTv = UiHelper.makeText(this, "IP: " + ip + "  •  منفذ " + tcpPort, cBlue, 11.5f, UiHelper.WEIGHT_SEMIBOLD);
            LinearLayout.LayoutParams ipTLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ipTLp.setMarginStart(dp(6));
            ipBox.addView(ipTv, ipTLp);
            ipBox.setOnClickListener(v -> copyText("IP", ip));
            LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ipLp.topMargin = dp(10);
            card.addView(ipBox, ipLp);
        }
        body.addView(card, marginBottomLp(12));

        body.addView(buildWebShareCard(), marginBottomLp(12));

        LinearLayout tip = makeTintedCard(cPrimarySoft, cPrimary);
        tip.setPadding(dp(14), dp(12), dp(14), dp(12));
        tip.addView(UiHelper.makeText(this, "لأقصى سرعة بدون راوتر (50+ MB/s)", cPrimary, 12.5f, UiHelper.WEIGHT_BOLD));
        TextView tt = UiHelper.makeText(this,
                "افتح Hotspot 5GHz على هاتف ووصّل الآخر عليه، ثم امسح الباركود للاتصال الفوري.",
                cTextPrimary, 12f, UiHelper.WEIGHT_REGULAR);
        tt.setPadding(0, dp(4), 0, 0);
        tip.addView(tt);
        body.addView(tip);
    }

    private View buildWebShareCard() {
        LinearLayout webCard = makeCard();
        webCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout gw = new FrameLayout(this);
        gw.setBackground(UiHelper.roundRect(cBlueSoft, dp(10)));
        gw.addView(UiHelper.makeIcon(this, R.drawable.ic_globe, cBlue, 19),
                new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
        hdr.addView(gw, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView hTv = UiHelper.makeText(this, "مشاركة بالمتصفح (آيفون / كمبيوتر)", cTextPrimary, 14f, UiHelper.WEIGHT_BOLD);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hLp.setMarginStart(dp(10));
        hdr.addView(hTv, hLp);
        webCard.addView(hdr);

        boolean running = webServer != null && webServer.isRunning();
        String ip = NetworkUtils.getLocalIp();
        if (running && ip != null) {
            final String url = "http://" + ip + ":" + webServer.getPort();
            LinearLayout urlRow = new LinearLayout(this);
            urlRow.setOrientation(LinearLayout.HORIZONTAL);
            urlRow.setGravity(Gravity.CENTER_VERTICAL);
            urlRow.setPadding(dp(12), dp(8), dp(8), dp(8));
            urlRow.setBackground(UiHelper.roundRectBorder(cBlueSoft, UiHelper.withAlpha(cBlue, 130), dp(1), dp(12)));
            TextView uTv = UiHelper.makeText(this, url, cBlue, 13f, UiHelper.WEIGHT_SEMIBOLD);
            uTv.setTextIsSelectable(true);
            urlRow.addView(uTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            urlRow.addView(UiHelper.makeIconButton(this, R.drawable.ic_copy, cBlue, Color.TRANSPARENT, 34, v -> copyText("URL", url)));
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.topMargin = dp(10);
            webCard.addView(urlRow, uLp);

            Bitmap webQr = QrHelper.generateQrBitmap(url, dp(150));
            if (webQr != null) {
                LinearLayout qrBox = new LinearLayout(this);
                qrBox.setGravity(Gravity.CENTER);
                qrBox.setPadding(dp(10), dp(10), dp(10), dp(10));
                qrBox.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(14)));
                ImageView qiv = new ImageView(this);
                qiv.setImageBitmap(webQr);
                qrBox.addView(qiv, new LinearLayout.LayoutParams(dp(136), dp(136)));
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qlp.gravity = Gravity.CENTER_HORIZONTAL;
                qlp.topMargin = dp(10);
                webCard.addView(qrBox, qlp);
            }
        } else {
            TextView desc = UiHelper.makeText(this,
                    "شغّل سيرفر محلي مؤقت لتبادل الملفات وتحميل التطبيق مباشرةً من أي متصفح.",
                    cTextMuted, 12f, UiHelper.WEIGHT_REGULAR);
            desc.setPadding(0, dp(8), 0, dp(2));
            webCard.addView(desc);
        }

        TextView toggle = UiHelper.makeText(this, running ? "إيقاف سيرفر المتصفح" : "تشغيل سيرفر المتصفح",
                Color.WHITE, 13f, UiHelper.WEIGHT_BOLD);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(14), dp(11), dp(14), dp(11));
        toggle.setBackground(UiHelper.rippleRoundRect(running ? cDanger : cBlue, UiHelper.withAlpha(Color.WHITE, 55), dp(12)));
        toggle.setOnClickListener(v -> {
            if (running) webServer.stop();
            else if (NetworkUtils.getLocalIp() == null) Toast.makeText(this, "وصّل Wi-Fi أو Hotspot الأول", Toast.LENGTH_SHORT).show();
            else if (!webServer.start()) Toast.makeText(this, "تعذر تشغيل سيرفر المتصفح", Toast.LENGTH_SHORT).show();
            refreshUI();
        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(12);
        webCard.addView(toggle, tLp);
        return webCard;
    }

    // ==================== TAB 4: MORE (UPDATER, SETTINGS & HISTORY) ====================

    private void renderMoreTab(LinearLayout body) {
        // 1. Update Card (with auto-notification info!)
        boolean isDownloaded = downloadedUpdateApk != null && downloadedUpdateApk.exists();
        boolean hasUpd = availableUpdate != null || isDownloaded;
        int uAccent = isDownloaded ? cPrimary : (hasUpd ? cWarning : cPrimary);
        int uSoft = isDownloaded ? cPrimarySoft : (hasUpd ? cWarningSoft : cBgSurface);
        LinearLayout updCard = hasUpd ? makeTintedCard(uSoft, uAccent) : makeCard();
        updCard.setPadding(dp(15), dp(14), dp(15), dp(14));

        LinearLayout ucRow = new LinearLayout(this);
        ucRow.setOrientation(LinearLayout.HORIZONTAL);
        ucRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout uIconWrap = new FrameLayout(this);
        uIconWrap.setBackground(UiHelper.roundRect(UiHelper.withAlpha(uAccent, hasUpd ? 45 : 30), dp(12)));
        uIconWrap.addView(UiHelper.makeIcon(this, R.drawable.ic_update, uAccent, 21),
                new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
        ucRow.addView(uIconWrap, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout ucTxt = new LinearLayout(this);
        ucTxt.setOrientation(LinearLayout.VERTICAL);
        ucTxt.setPadding(dp(11), 0, dp(8), 0);

        String ucTitle;
        String ucSub;
        String ucBtn;
        if (isDownloaded) {
            String ver = prefs.getString(KEY_PENDING_APK_VER, availableUpdate != null ? availableUpdate.versionName : "الجديد");
            ucTitle = "التحديث جاهز للتثبيت (v" + ver + ")";
            ucSub = "تم التنزيل والتحقق — اضغط للتثبيت بدون إعادة تحميل";
            ucBtn = "تثبيت";
        } else if (availableUpdate != null) {
            ucTitle = "تحديث جديد متاح: v" + availableUpdate.versionName;
            ucSub = "اضغط لتنزيل التحديث وتثبيته من داخل التطبيق";
            ucBtn = "تنزيل";
        } else {
            ucTitle = checkingUpdate ? "جارٍ البحث عن تحديثات..." : "تحديث التطبيق أونلاين";
            ucSub = "الإصدار v" + AppUpdater.getCurrentVersionName(this) + " • إشعارات تلقائية مفعّلة";
            ucBtn = "فحص";
        }
        ucTxt.addView(UiHelper.makeText(this, ucTitle,
                hasUpd ? uAccent : cTextPrimary, 13.5f, UiHelper.WEIGHT_BOLD));
        TextView ucSubTv = UiHelper.makeText(this, ucSub, cTextSecondary, 11.5f, UiHelper.WEIGHT_REGULAR);
        ucSubTv.setPadding(0, dp(2), 0, 0);
        ucTxt.addView(ucSubTv);
        ucRow.addView(ucTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ucRow.addView(UiHelper.makePill(this, ucBtn, uAccent, Color.WHITE, 11.5f));
        updCard.addView(ucRow);
        updCard.setOnClickListener(v -> onUpdateActionClicked());
        body.addView(updCard, marginBottomLp(12));

        // 2. Settings Card
        LinearLayout setCard = makeCard();
        setCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        setCard.addView(UiHelper.makeText(this, "الإعدادات", cTextPrimary, 15f, UiHelper.WEIGHT_BOLD));

        TextView thLbl = UiHelper.makeText(this, "المظهر", cTextSecondary, 12f, UiHelper.WEIGHT_SEMIBOLD);
        thLbl.setPadding(0, dp(10), 0, dp(6));
        setCard.addView(thLbl);
        LinearLayout thRow1 = new LinearLayout(this);
        thRow1.setOrientation(LinearLayout.HORIZONTAL);
        thRow1.addView(makeThemeChip("تلقائي (النظام)", 0), weightLp(0, 4));
        thRow1.addView(makeThemeChip("حسب الوقت", 3), weightLp(4, 0));
        setCard.addView(thRow1);

        LinearLayout thRow2 = new LinearLayout(this);
        thRow2.setOrientation(LinearLayout.HORIZONTAL);
        thRow2.addView(makeThemeChip("فاتح", 1), weightLp(0, 4));
        thRow2.addView(makeThemeChip("داكن", 2), weightLp(4, 0));
        LinearLayout.LayoutParams tr2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tr2Lp.topMargin = dp(7);
        setCard.addView(thRow2, tr2Lp);

        if (themeMode == 3) {
            TextView schedNote = UiHelper.makeText(this,
                    "فاتح من 6:00 صباحًا حتى 6:00 مساءً  •  داكن من 6:00 مساءً حتى 6:00 صباحًا",
                    cPrimary, 11f, UiHelper.WEIGHT_MEDIUM);
            schedNote.setPadding(dp(2), dp(6), dp(2), 0);
            setCard.addView(schedNote);
        }

        // Device Rename row
        LinearLayout devRow = makeSettingRow(R.drawable.ic_phone, "اسم الجهاز الظاهر", deviceName, cBlue, cBlueSoft,
                v -> promptRenameDevice());
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drLp.topMargin = dp(12);
        setCard.addView(devRow, drLp);

        // Auto accept toggle row
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        autoRow.setBackground(UiHelper.rippleRoundRectBorder(
                autoAccept ? cPrimarySoft : cBgSurfaceAlt,
                autoAccept ? UiHelper.withAlpha(cPrimary, 120) : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(13)));
        FrameLayout aiw = new FrameLayout(this);
        aiw.setBackground(UiHelper.roundRect(UiHelper.withAlpha(cPrimary, 32), dp(9)));
        aiw.addView(UiHelper.makeIcon(this, R.drawable.ic_check, cPrimary, 16),
                new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        autoRow.addView(aiw, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView autoTv = UiHelper.makeText(this, "القبول التلقائي لغير المقترنين", cTextPrimary, 13f, UiHelper.WEIGHT_SEMIBOLD);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        atLp.setMarginStart(dp(10));
        autoRow.addView(autoTv, atLp);
        autoRow.addView(UiHelper.makePill(this, autoAccept ? "مفعّل" : "موقّف",
                autoAccept ? cPrimary : cBgSurface, autoAccept ? Color.WHITE : cTextMuted, 11f));
        autoRow.setOnClickListener(v -> {
            autoAccept = !autoAccept;
            prefs.edit().putBoolean(KEY_AUTO_ACCEPT, autoAccept).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(8);
        setCard.addView(autoRow, aLp);
        body.addView(setCard, marginBottomLp(14));

        // 3. History List
        List<HistoryStore.Record> list = historyStore.getAll();
        LinearLayout hHdr = new LinearLayout(this);
        hHdr.setOrientation(LinearLayout.HORIZONTAL);
        hHdr.setGravity(Gravity.CENTER_VERTICAL);
        hHdr.setPadding(dp(2), 0, dp(2), dp(8));
        hHdr.addView(UiHelper.makeText(this, "سجل النقل (" + list.size() + ")", cTextPrimary, 15f, UiHelper.WEIGHT_BOLD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!list.isEmpty()) {
            TextView clear = UiHelper.makePill(this, "مسح الكل", cDangerSoft, cDanger, 11f);
            clear.setOnClickListener(v -> { historyStore.clear(); refreshUI(); });
            hHdr.addView(clear);
        }
        body.addView(hHdr);

        if (list.isEmpty()) {
            LinearLayout empty = makeCard();
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(dp(20), dp(26), dp(20), dp(26));
            empty.addView(UiHelper.makeIcon(this, R.drawable.ic_history, cTextMuted, 30));
            TextView et = UiHelper.makeText(this, "لا يوجد سجل نقل بعد", cTextMuted, 13f, UiHelper.WEIGHT_MEDIUM);
            et.setPadding(0, dp(8), 0, 0);
            empty.addView(et);
            body.addView(empty);
            return;
        }

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            final HistoryStore.Record r = list.get(i);
            LinearLayout row = makeCard();
            row.setPadding(dp(12), dp(10), dp(10), dp(10));
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiHelper.makePill(this, r.outgoing ? "إرسال" : "استقبال",
                    r.outgoing ? cPrimarySoft : cBlueSoft, r.outgoing ? cPrimary : cBlue, 10.5f));
            TextView nm = UiHelper.makeText(this, r.fileName, cTextPrimary, 13f, UiHelper.WEIGHT_SEMIBOLD);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams nmLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nmLp.setMarginStart(dp(8));
            nmLp.setMarginEnd(dp(4));
            top.addView(nm, nmLp);
            if (r.verified) {
                ImageView chk = UiHelper.makeIcon(this, R.drawable.ic_check, cPrimary, 15);
                LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(dp(15), dp(15));
                ckLp.setMarginEnd(dp(6));
                top.addView(chk, ckLp);
            }

            ImageView delBtn = UiHelper.makeIconButton(this, R.drawable.ic_close, cDanger, cDangerSoft, 28, v -> {
                historyStore.removeAt(idx);
                refreshUI();
            });
            top.addView(delBtn);
            row.addView(top);

            LinearLayout bot = new LinearLayout(this);
            bot.setOrientation(LinearLayout.HORIZONTAL);
            bot.setGravity(Gravity.CENTER_VERTICAL);
            bot.setPadding(0, dp(6), 0, 0);
            TextView meta = UiHelper.makeText(this,
                    TransferFile.formatBytes(r.sizeBytes) + " • " + r.peerName + " • " + sdf.format(new Date(r.timestampMs)),
                    cTextMuted, 11f, UiHelper.WEIGHT_REGULAR);
            bot.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (!r.uriString.isEmpty()) {
                TextView resendBtn = UiHelper.makePill(this, "إعادة إرسال", cPrimarySoft, cPrimary, 10.5f);
                resendBtn.setOnClickListener(v -> {
                    try {
                        Uri u = Uri.parse(r.uriString);
                        synchronized (queuedFiles) { addUniqueQueueItem(StorageHelper.resolveUri(this, u)); }
                        currentTab = TAB_SEND;
                        refreshUIWithFade();
                        Toast.makeText(this, "تمت الإضافة لقائمة الإرسال", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(this, "الملف لم يعد متاحًا في موقعه الأصلي", Toast.LENGTH_SHORT).show();
                    }
                });
                bot.addView(resendBtn);
            }
            row.addView(bot);

            if (!r.outgoing && !r.uriString.isEmpty()) {
                row.setOnClickListener(v -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW);
                        intent.setDataAndType(Uri.parse(r.uriString), r.mimeType);
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(this, "الملف محفوظ في Downloads/QuickBeam", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            body.addView(row, marginBottomLp(8));
        }
    }

    private LinearLayout makeSettingRow(int iconRes, String title, String value, int tint, int softBg, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(UiHelper.rippleRoundRectBorder(cBgSurfaceAlt, cBorder, dp(1),
                UiHelper.withAlpha(tint, 35), dp(13)));
        FrameLayout iw = new FrameLayout(this);
        iw.setBackground(UiHelper.roundRect(softBg, dp(9)));
        iw.addView(UiHelper.makeIcon(this, iconRes, tint, 16),
                new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        row.addView(iw, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView tv = UiHelper.makeText(this, title, cTextPrimary, 13f, UiHelper.WEIGHT_SEMIBOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.setMarginStart(dp(10));
        row.addView(tv, tLp);
        TextView valTv = UiHelper.makePill(this, value, cBgSurface, tint, 11f);
        valTv.setMaxWidth(dp(135));
        valTv.setSingleLine(true);
        valTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(valTv);
        row.setOnClickListener(l);
        return row;
    }

    private View makeThemeChip(String label, int mode) {
        boolean sel = themeMode == mode;
        TextView tv = UiHelper.makeText(this, label, sel ? Color.WHITE : cTextSecondary, 12f,
                sel ? UiHelper.WEIGHT_BOLD : UiHelper.WEIGHT_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(9), dp(8), dp(9));
        tv.setBackground(UiHelper.rippleRoundRectBorder(
                sel ? (isDarkTheme() ? cPrimaryDeep : cPrimary) : cBgSurfaceAlt,
                sel ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(12)));
        tv.setOnClickListener(v -> {
            themeMode = mode;
            prefs.edit().putInt(KEY_THEME_MODE, mode).apply();
            loadColors();
            refreshUI();
        });
        return tv;
    }

    // ==================== DIALOGS, TEXT BEAM & PICKERS ====================

    private void openTabbedPicker(int initialTab) {
        Intent intent = new Intent(this, MediaPickerActivity.class);
        intent.putExtra(MediaPickerActivity.EXTRA_INITIAL_TAB, initialTab);
        startActivityForResult(intent, REQ_MEDIA_PICKER);
    }

    private void launchFolderPickerDirect() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_FOLDER);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح منتقي المجلدات", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchSystemFilePickerDirect() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_SYS_PICKER);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح متصفح الملفات", Toast.LENGTH_SHORT).show();
        }
    }

    private void collectTreeFiles(ContentResolver cr, Uri treeUri, String parentDocId,
                                  List<Uri> out, int depth, int maxFiles) {
        if (depth > 6 || out.size() >= maxFiles) return;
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
                    out.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId));
                }
            }
        } catch (Exception ignored) {}
    }

    private void openQrScanner() {
        startActivityForResult(new Intent(this, QrScannerActivity.class), REQ_SCAN_QR);
    }

    private void promptTextBeam() {
        final EditText input = new EditText(this);
        input.setHint("اكتب أو الصق نصًا أو رابطًا لإرساله فورًا...");
        input.setMinLines(3);
        input.setTextColor(cTextPrimary);
        input.setHintTextColor(cTextMuted);
        input.setTextSize(13.5f);
        UiHelper.applyFont(input, this, UiHelper.WEIGHT_REGULAR);
        input.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));

        // Pre-fill from clipboard if available
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (clip != null && clip.length() > 0 && clip.length() < 4000) {
                input.setText(clip.toString());
            }
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(input);

        TextView saveFileBtn = UiHelper.makePill(this, "أو حفظ النص وإرساله كملف .txt",
                cBlueSoft, cBlue, 12f);
        saveFileBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        LinearLayout.LayoutParams sfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sfLp.topMargin = dp(10);
        wrap.addView(saveFileBtn, sfLp);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        saveFileBtn.setOnClickListener(v -> {
            String txt = input.getText().toString().trim();
            if (txt.isEmpty()) return;
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            saveTextAsQueuedFile(txt);
        });

        dlgRef[0] = UiHelper.showModernDialog(this,
                "إرسال نص أو رابط", null, wrap,
                cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "عرض كـ QR", cPrimary,
                () -> {
                    String txt = input.getText().toString().trim();
                    if (txt.isEmpty()) return;
                    Bitmap qr = QrHelper.generateQrBitmap(txt, dp(220));
                    if (qr == null) { Toast.makeText(this, "النص طويل جدًا للباركود", Toast.LENGTH_SHORT).show(); return; }
                    LinearLayout box = new LinearLayout(this);
                    box.setGravity(Gravity.CENTER);
                    box.setPadding(dp(12), dp(12), dp(12), dp(12));
                    LinearLayout qrWrap = new LinearLayout(this);
                    qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
                    qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(16)));
                    ImageView iv = new ImageView(this);
                    iv.setImageBitmap(qr);
                    qrWrap.addView(iv, new LinearLayout.LayoutParams(dp(200), dp(200)));
                    box.addView(qrWrap);
                    UiHelper.showModernDialog(this,
                            "باركود النص / الرابط", null, box,
                            cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                            "نسخ النص", cPrimary, () -> copyText("Text", txt),
                            "إغلاق", null);
                },
                "إلغاء", null);
    }

    private void saveTextAsQueuedFile(String text) {
        transferExec.execute(() -> {
            try {
                String name = "message_" + new SimpleDateFormat("HHmmss", Locale.US).format(new Date()) + ".txt";
                StorageHelper.SavedTarget st = StorageHelper.openDownloadSink(MainActivity.this, name, "text/plain");
                st.stream.write(text.getBytes(StandardCharsets.UTF_8));
                st.stream.flush();
                st.stream.close();
                StorageHelper.finalizeTarget(MainActivity.this, st, true);
                if (st.uri != null) {
                    synchronized (queuedFiles) { addUniqueQueueItem(StorageHelper.resolveUri(MainActivity.this, st.uri)); }
                }
                mainHandler.post(() -> {
                    refreshUI();
                    Toast.makeText(MainActivity.this, "تم تجهيز " + name + " للإرسال", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this, "تعذر إنشاء الملف النصي", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void openShareSelfApkDialog() {
        final String apkPath = getApplicationInfo().sourceDir;
        long apkSize = 0L;
        if (apkPath != null) {
            File f = new File(apkPath);
            if (f.exists()) apkSize = f.length();
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dlg = new AlertDialog[1];

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.bottomMargin = dp(8);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_qr,
                cPrimary, cPrimarySoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "باركود QR للتحميل المباشر", "يمسحه الهاتف الآخر ويحمّل التطبيق بدون إنترنت",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    showSelfApkQrDialog();
                }), gap);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_send,
                cBlue, cBlueSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "مشاركة عبر تطبيق آخر", "بلوتوث / واتساب / تيليجرام / Quick Share",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    shareSelfApkViaSystem();
                }), gap);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_add,
                cPurple, cPurpleSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "إضافة لقائمة الإرسال", "إرسال التطبيق مباشرةً للهاتف المقترن",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    addSelfApkToQueue();
                }), gap);

        body.addView(UiHelper.makeDialogOptionRow(this, R.drawable.ic_download,
                cWarning, cWarningSoft, cBgSurfaceAlt, cBorder, cTextPrimary, cTextMuted,
                "حفظ نسخة APK على الجهاز", "داخل مجلد Downloads/QuickBeam",
                v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    saveSelfApkCopy();
                }));

        dlg[0] = UiHelper.showModernDialog(this,
                "مشاركة Abu Haiba Sender",
                "حجم النسخة المثبتة: " + TransferFile.formatBytes(apkSize),
                body, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                null, 0, null, "إلغاء", null);
    }

    private void showSelfApkQrDialog() {
        String ip = NetworkUtils.getLocalIp();
        if (ip == null) {
            Toast.makeText(this, "شغّل Wi-Fi أو Hotspot الأول", Toast.LENGTH_LONG).show();
            return;
        }
        if (webServer != null && !webServer.isRunning() && !webServer.start()) {
            Toast.makeText(this, "تعذر تشغيل سيرفر التحميل المحلي", Toast.LENGTH_SHORT).show();
            return;
        }
        final String apkUrl = "http://" + ip + ":" + webServer.getPort() + "/app.apk";
        final String pageUrl = "http://" + ip + ":" + webServer.getPort();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        Bitmap qr = QrHelper.generateQrBitmap(apkUrl, dp(220));
        if (qr != null) {
            LinearLayout qrWrap = new LinearLayout(this);
            qrWrap.setPadding(dp(12), dp(12), dp(12), dp(12));
            qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(18)));
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            qrWrap.addView(iv, new LinearLayout.LayoutParams(dp(196), dp(196)));
            box.addView(qrWrap);
        }
        TextView copyPageBtn = UiHelper.makePill(this, "نسخ رابط صفحة المتصفح", cBlueSoft, cBlue, 12f);
        copyPageBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        copyPageBtn.setOnClickListener(v -> copyText("Web URL", pageUrl));
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.topMargin = dp(12);
        box.addView(copyPageBtn, cpLp);

        refreshUI();
        UiHelper.showModernDialog(this,
                "تحميل Abu Haiba Sender بالباركود",
                "وجّه كاميرا الهاتف الآخر نحو الباركود ليحمّل التطبيق فورًا:",
                box, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "نسخ رابط التحميل", cPrimary, () -> copyText("APK URL", apkUrl),
                "إغلاق", null);
    }

    private void shareSelfApkViaSystem() {
        try {
            Uri uri = SelfApkProvider.selfApkUri();
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(SelfApkProvider.APK_MIME);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, SelfApkProvider.selfApkFileName());
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newUri(getContentResolver(), SelfApkProvider.selfApkFileName(), uri));
            startActivity(Intent.createChooser(send, "إرسال Abu Haiba Sender عبر..."));
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح مشاركة النظام", Toast.LENGTH_LONG).show();
        }
    }

    private void addSelfApkToQueue() {
        String src = getApplicationInfo().sourceDir;
        if (src == null || src.isEmpty()) return;
        File f = new File(src);
        if (!f.exists()) return;
        Uri uri = SelfApkProvider.selfApkUri();
        synchronized (queuedFiles) {
            addUniqueQueueItem(new TransferFile(uri, SelfApkProvider.selfApkFileName(), f.length(), SelfApkProvider.APK_MIME));
        }
        currentTab = TAB_SEND;
        refreshUI();
        Toast.makeText(this, "تمت إضافة " + SelfApkProvider.selfApkFileName() + " لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
    }

    private void saveSelfApkCopy() {
        transferExec.execute(() -> {
            StorageHelper.SavedTarget target = null;
            boolean ok = false;
            try {
                String src = getApplicationInfo().sourceDir;
                target = StorageHelper.openDownloadSink(MainActivity.this, SelfApkProvider.selfApkFileName(), SelfApkProvider.APK_MIME);
                try (InputStream is = new java.io.FileInputStream(src)) {
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = is.read(buf)) != -1) target.stream.write(buf, 0, n);
                    target.stream.flush();
                } finally {
                    try { target.stream.close(); } catch (Exception ignored) {}
                }
                ok = true;
            } catch (Exception ignored) {
            } finally {
                StorageHelper.finalizeTarget(MainActivity.this, target, ok);
            }
            final boolean done = ok;
            final String path = target != null ? target.displayPath : "Downloads/QuickBeam";
            mainHandler.post(() -> Toast.makeText(MainActivity.this,
                    done ? ("تم حفظ نسخة في: " + path) : "تعذر حفظ نسخة APK", Toast.LENGTH_LONG).show());
        });
    }

    // ==================== IN-APP UPDATER (ZERO DOUBLE-TAP BUG!) ====================

    private void onUpdateActionClicked() {
        if (downloadedUpdateApk != null && downloadedUpdateApk.exists()) {
            // Already downloaded & verified -> install immediately, NEVER re-download!
            AppUpdater.LaunchResult res = AppUpdater.launchInstaller(this, downloadedUpdateApk);
            if (res == AppUpdater.LaunchResult.NEED_PERMISSION) {
                waitingForInstallPermission = true;
            }
            return;
        }
        if (availableUpdate != null) {
            showUpdateAvailableDialog(availableUpdate);
        } else {
            checkForAppUpdate(true);
        }
    }

    private void checkForAppUpdate(final boolean userInitiated) {
        if (checkingUpdate) {
            if (userInitiated) Toast.makeText(this, "جارٍ فحص التحديثات بالفعل...", Toast.LENGTH_SHORT).show();
            return;
        }
        checkingUpdate = true;
        if (userInitiated) {
            Toast.makeText(this, "جارٍ البحث عن تحديث جديد...", Toast.LENGTH_SHORT).show();
            refreshUI();
        }
        AppUpdater.checkForUpdate(this, new AppUpdater.CheckCallback() {
            @Override
            public void onUpdateAvailable(AppUpdater.UpdateInfo info) {
                checkingUpdate = false;
                availableUpdate = info;
                File cached = AppUpdater.getCachedVerifiedApk(MainActivity.this, info);
                if (cached != null) savePendingUpdateApk(cached, info.versionName);
                else savePendingUpdateApk(null, null);

                // Alert user via notification once per new release version!
                TransferNotificationHelper.showUpdateAvailable(
                        MainActivity.this, info.versionName, info.releaseTitle, info.releaseNotes);

                if (isFinishing() || isDestroyed()) return;
                refreshUI();
                pendingOpenUpdateDialog = false;
                showUpdateAvailableDialog(info);
            }

            @Override
            public void onUpToDate() {
                checkingUpdate = false;
                availableUpdate = null;
                pendingOpenUpdateDialog = false;
                savePendingUpdateApk(null, null);
                TransferNotificationHelper.clearUpdateNotification(MainActivity.this);
                TransferNotificationHelper.resetLastNotifiedUpdate(MainActivity.this);
                if (isFinishing() || isDestroyed()) return;
                if (userInitiated) {
                    refreshUI();
                    Toast.makeText(MainActivity.this,
                            "لديك أحدث إصدار بالفعل (v" + AppUpdater.getCurrentVersionName(MainActivity.this) + ")",
                            Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(String message) {
                checkingUpdate = false;
                pendingOpenUpdateDialog = false;
                if (isFinishing() || isDestroyed()) return;
                if (userInitiated) {
                    refreshUI();
                    Toast.makeText(MainActivity.this, "تعذر فحص التحديث: " + message, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void showUpdateAvailableDialog(final AppUpdater.UpdateInfo info) {
        File cached = AppUpdater.getCachedVerifiedApk(this, info);
        if (cached != null) {
            savePendingUpdateApk(cached, info.versionName);
            UiHelper.showModernDialog(this,
                    "التحديث جاهز للتثبيت (v" + info.versionName + ")",
                    "تم تنزيل ملف التحديث والتحقق منه بالفعل. اضغط «تثبيت الآن» بدون إعادة تحميل.",
                    null, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                    "تثبيت الآن", cPrimary,
                    () -> {
                        TransferNotificationHelper.clearUpdateNotification(this);
                        AppUpdater.LaunchResult res = AppUpdater.launchInstaller(this, cached);
                        if (res == AppUpdater.LaunchResult.NEED_PERMISSION) waitingForInstallPermission = true;
                    },
                    "لاحقًا", null);
            return;
        }
        String sizeStr = info.assetSizeBytes > 0 ? TransferFile.formatBytes(info.assetSizeBytes) : "غير معروف";
        String msg = "الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this)
                + "\nالإصدار الجديد: v" + info.versionName
                + "\nالحجم: " + sizeStr
                + "\n\nأبرز التغييرات:\n" + info.releaseNotes;
        UiHelper.showModernDialog(this,
                info.releaseTitle != null && !info.releaseTitle.isEmpty()
                        ? info.releaseTitle : ("تحديث جديد v" + info.versionName),
                msg, null, cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "تنزيل وتثبيت الآن", cPrimary,
                () -> {
                    TransferNotificationHelper.clearUpdateNotification(this);
                    startUpdateDownloadDialog(info);
                },
                "لاحقًا", null);
    }

    private void startUpdateDownloadDialog(final AppUpdater.UpdateInfo info) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));

        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(cPrimary));
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        final TextView statusTv = UiHelper.makeText(this, "جارٍ الاتصال بخادم GitHub...", cTextSecondary, 12.5f, UiHelper.WEIGHT_REGULAR);
        statusTv.setPadding(0, dp(10), 0, 0);
        box.addView(statusTv);

        final AlertDialog dlDialog = UiHelper.showModernDialog(this,
                "تنزيل تحديث v" + info.versionName, null, box,
                cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                null, 0, null,
                "إلغاء", AppUpdater::cancelDownload);
        dlDialog.setCancelable(false);

        AppUpdater.downloadAndInstall(this, info, new AppUpdater.DownloadCallback() {
            @Override
            public void onProgress(int percent, String detail) {
                if (isFinishing() || isDestroyed()) return;
                bar.setProgress(percent);
                statusTv.setText(detail);
            }

            @Override
            public void onReadyToInstall(File apkFile, AppUpdater.LaunchResult result) {
                savePendingUpdateApk(apkFile, info.versionName);
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                if (result == AppUpdater.LaunchResult.NEED_PERMISSION) {
                    waitingForInstallPermission = true;
                } else if (result == AppUpdater.LaunchResult.LAUNCHED) {
                    Toast.makeText(MainActivity.this, "تم التنزيل — جارٍ فتح المثبّت...", Toast.LENGTH_LONG).show();
                }
                refreshUI();
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ==================== ACTIVITY RESULTS & HELPERS ====================

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AppUpdater.REQ_UNKNOWN_SOURCES) {
            if (downloadedUpdateApk != null && downloadedUpdateApk.exists() && AppUpdater.canInstallPackages(this)) {
                waitingForInstallPermission = false;
                AppUpdater.launchInstaller(this, downloadedUpdateApk);
            }
            return;
        }
        if (requestCode == REQ_MEDIA_PICKER && resultCode == RESULT_OK && data != null) {
            ArrayList<Uri> picked = data.getParcelableArrayListExtra(MediaPickerActivity.EXTRA_SELECTED_URIS);
            if (picked != null && !picked.isEmpty()) {
                addUrisToQueue(picked);
                currentTab = TAB_SEND;
                refreshUI();
                Toast.makeText(this, "تمت إضافة " + picked.size() + " ملف للإرسال", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_SYS_PICKER && resultCode == RESULT_OK && data != null) {
            List<Uri> picked = new ArrayList<>();
            if (data.getClipData() != null) {
                ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) picked.add(u);
                }
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
            if (!picked.isEmpty()) {
                addUrisToQueue(picked);
                currentTab = TAB_SEND;
                refreshUI();
                Toast.makeText(this, "تمت إضافة " + picked.size() + " ملف للإرسال", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_PICK_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri treeUri = data.getData();
            Toast.makeText(this, "جارٍ جمع ملفات المجلد بالكامل...", Toast.LENGTH_SHORT).show();
            transferExec.execute(() -> {
                List<Uri> found = new ArrayList<>();
                try {
                    String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                    collectTreeFiles(getContentResolver(), treeUri, rootDocId, found, 0, 250);
                } catch (Exception ignored) {}
                mainHandler.post(() -> {
                    if (found.isEmpty()) {
                        Toast.makeText(MainActivity.this, "المجلد فارغ أو تعذر قراءته", Toast.LENGTH_LONG).show();
                    } else {
                        addUrisToQueue(found);
                        currentTab = TAB_SEND;
                        refreshUI();
                        Toast.makeText(MainActivity.this, "تمت إضافة " + found.size() + " ملف من المجلد", Toast.LENGTH_LONG).show();
                    }
                });
            });
        } else if (requestCode == REQ_SCAN_QR && resultCode == RESULT_OK && data != null) {
            String raw = data.getStringExtra(QrScannerActivity.EXTRA_RESULT);
            if (raw == null || raw.trim().isEmpty()) return;
            QrHelper.PairingInfo info = QrHelper.parsePairingPayload(raw);
            if (info != null) {
                Toast.makeText(this, "تمت قراءة باركود " + info.deviceName + " — جارٍ الاتصال...", Toast.LENGTH_SHORT).show();
                performPairRequest(info.ip, info.port, info.password);
            } else if (raw.startsWith("http://") || raw.startsWith("https://")) {
                TextView copyUrlBtn = UiHelper.makePill(this, "نسخ الرابط", cBlueSoft, cBlue, 12f);
                copyUrlBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
                copyUrlBtn.setOnClickListener(v -> copyText("QR", raw));
                UiHelper.showModernDialog(this,
                        "تم مسح رابط", raw, copyUrlBtn,
                        cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                        "فتح الرابط", cPrimary, () -> {
                            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(raw))); }
                            catch (Exception e) { Toast.makeText(this, "تعذر فتح الرابط", Toast.LENGTH_SHORT).show(); }
                        },
                        "إغلاق", null);
            } else {
                UiHelper.showModernDialog(this,
                        "نتيجة مسح الباركود", raw, null,
                        cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                        "نسخ", cPrimary, () -> copyText("QR", raw),
                        "إغلاق", null);
            }
        }
    }

    private void handleIncomingShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        if (!uris.isEmpty()) {
            addUrisToQueue(uris);
            currentTab = TAB_SEND;
        }
    }

    private void addUrisToQueue(List<Uri> uris) {
        synchronized (queuedFiles) {
            for (Uri u : uris) {
                if (u == null) continue;
                addUniqueQueueItem(StorageHelper.resolveUri(this, u));
            }
        }
    }

    private void addUniqueQueueItem(TransferFile tf) {
        for (TransferFile existing : queuedFiles) {
            if (existing.uri.equals(tf.uri)) return;
        }
        queuedFiles.add(tf);
    }

    private void loadQueueThumbAsync(final TransferFile f, final ImageView iv) {
        final String key = f.uri.toString();
        thumbExec.execute(() -> {
            Bitmap bm = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bm = getContentResolver().loadThumbnail(f.uri, new Size(96, 96), null);
                }
            } catch (Exception ignored) {}
            if (bm == null) return;
            final Bitmap finalBm = bm;
            queueThumbCache.put(key, finalBm);
            mainHandler.post(() -> {
                if (key.equals(iv.getTag())) {
                    iv.clearColorFilter();
                    iv.setPadding(0, 0, 0, 0);
                    iv.setImageBitmap(finalBm);
                }
            });
        });
    }

    private void promptChangePassword() {
        final EditText input = new EditText(this);
        input.setHint("باسورد جديد (4 إلى 12 حرف/رقم)");
        input.setText(pairingPin);
        input.setSelection(pairingPin.length());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        input.setGravity(Gravity.CENTER);
        input.setTextSize(17);
        input.setTextColor(cTextPrimary);
        input.setHintTextColor(cTextMuted);
        UiHelper.applyFont(input, this, UiHelper.WEIGHT_BOLD);
        input.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        input.setPadding(dp(18), dp(13), dp(18), dp(13));
        UiHelper.showModernDialog(this,
                "تغيير الباسورد / رمز الإقران", null, input,
                cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "حفظ وتثبيت", cPrimary,
                () -> {
                    String np = input.getText().toString().trim();
                    if (np.length() < 4) { Toast.makeText(this, "4 حروف/أرقام على الأقل", Toast.LENGTH_SHORT).show(); return; }
                    pairingPin = np;
                    fixedPassword = true;
                    prefs.edit().putBoolean(KEY_FIXED_PW, true).putString(KEY_CUSTOM_PW, np).apply();
                    refreshUI();
                    Toast.makeText(this, "تم تغيير الباسورد", Toast.LENGTH_SHORT).show();
                },
                "إلغاء", null);
    }

    private void promptManualIpPair() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);

        final EditText ipInput = new EditText(this);
        ipInput.setHint("عنوان IP (مثال: 192.168.1.12)");
        ipInput.setInputType(InputType.TYPE_CLASS_PHONE);
        ipInput.setTextColor(cTextPrimary);
        ipInput.setHintTextColor(cTextMuted);
        UiHelper.applyFont(ipInput, this, UiHelper.WEIGHT_MEDIUM);
        ipInput.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        ipInput.setPadding(dp(16), dp(12), dp(16), dp(12));
        form.addView(ipInput);

        final EditText pinInput = new EditText(this);
        pinInput.setHint("الباسورد أو الرمز (4-12 حرف/رقم)");
        pinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        pinInput.setTextColor(cTextPrimary);
        pinInput.setHintTextColor(cTextMuted);
        UiHelper.applyFont(pinInput, this, UiHelper.WEIGHT_MEDIUM);
        pinInput.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        pinInput.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(10);
        form.addView(pinInput, pLp);

        UiHelper.showModernDialog(this,
                "اتصال يدوي (IP + باسورد)", null, form,
                cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "اتصال وإقران", cPrimary,
                () -> {
                    String ip = ipInput.getText().toString().trim();
                    String pin = pinInput.getText().toString().trim();
                    if (!NetworkUtils.isValidIpv4(ip)) { Toast.makeText(this, "عنوان IP غير صالح", Toast.LENGTH_SHORT).show(); return; }
                    if (pin.length() < 4) { Toast.makeText(this, "4 حروف/أرقام على الأقل", Toast.LENGTH_SHORT).show(); return; }
                    performPairRequest(ip, TransferProtocol.DEFAULT_PORT, pin);
                },
                "إلغاء", null);
    }

    private void promptRenameDevice() {
        final EditText input = new EditText(this);
        input.setText(deviceName);
        input.setSelection(deviceName.length());
        input.setTextColor(cTextPrimary);
        input.setHintTextColor(cTextMuted);
        UiHelper.applyFont(input, this, UiHelper.WEIGHT_MEDIUM);
        input.setBackground(UiHelper.roundRectBorder(cBgSurfaceAlt, cBorder, dp(1), dp(14)));
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        UiHelper.showModernDialog(this,
                "تغيير اسم جهازك", null, input,
                cBgSurface, cBgSurfaceAlt, cTextPrimary, cTextSecondary, cPrimary,
                "حفظ", cPrimary,
                () -> {
                    String n = input.getText().toString().trim();
                    if (!n.isEmpty()) {
                        deviceName = n;
                        prefs.edit().putString(KEY_DEV_NAME, n).apply();
                        if (discovery != null) discovery.setDeviceName(n);
                        refreshUI();
                    }
                },
                "إلغاء", null);
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, "تم النسخ", Toast.LENGTH_SHORT).show();
        }
    }

    private void acquireWakeLock() {
        mainHandler.post(() -> getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        try { if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(30 * 60 * 1000L); } catch (Exception ignored) {}
    }

    private void releaseWakeLock() {
        mainHandler.post(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
    }

    private long sumBytes(List<TransferFile> list) {
        long s = 0;
        for (TransferFile f : list) s += f.sizeBytes;
        return s;
    }

    private static String formatSpeed(double bps) {
        if (bps >= 1024 * 1024) return String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0));
        if (bps >= 1024) return String.format(Locale.US, "%.0f KB/s", bps / 1024.0);
        return String.format(Locale.US, "%.0f B/s", bps);
    }

    private LinearLayout makeCard() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(12), dp(14), dp(12));
        ll.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(18)));
        UiHelper.applySoftElevation(ll, this, 1.5f, isDarkTheme());
        return ll;
    }

    private LinearLayout makeTintedCard(int bg, int stroke) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(12), dp(14), dp(12));
        ll.setBackground(UiHelper.roundRectBorder(bg, UiHelper.withAlpha(stroke, 100), dp(1), dp(16)));
        return ll;
    }

    private LinearLayout.LayoutParams marginBottomLp(int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(int startDp, int endDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(dp(startDp));
        lp.setMarginEnd(dp(endDp));
        return lp;
    }

    private int dp(float v) { return UiHelper.dp(this, v); }
}
