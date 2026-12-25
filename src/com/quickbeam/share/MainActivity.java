package com.quickbeam.share;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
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
 * أبو هيبة سنتر (QuickBeam v1.5.0) — Clean 4-tab layout:
 *   1. إرسال (Send): 2x2 quick actions, Text/Link Beam, nearby peers, queue with thumbnails
 *   2. التطبيقات (Apps): ShareIt-style installed apps sender with icons, search, sort & .apks split support
 *   3. استقبال (Receive): QR pairing, custom password, IP copy, Web Share server
 *   4. المزيد (History & Settings): Theme toggle, device name, auto-accept, fixed in-app updater & history
 */
public class MainActivity extends Activity {

    private static final int REQ_MEDIA_PICKER = 301;
    private static final int REQ_LEGACY_WRITE = 302;
    private static final int REQ_SCAN_QR = 303;
    private static final int REQ_NOTIF_PERM = 304;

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

    // Dynamic theme colors (supports live Light/Dark/System switching without restart!)
    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder;
    private int cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimarySoft, cBlue, cBlueSoft;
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
    private TextView appsBarConfirmBtn;
    private TextView appsEmptyTv;
    private ProgressBar appsLoadingBar;

    // Root shell views
    private LinearLayout rootLayout;
    private LinearLayout headerContainer;
    private LinearLayout pairedBannerContainer;
    private LinearLayout contentContainer;
    private LinearLayout bottomNavContainer;
    private LinearLayout transferCard;
    private ProgressBar transferBar;
    private TextView transferTitleTv;
    private TextView transferMetaTv;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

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
        refreshUI();
        checkForAppUpdate(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingShareIntent(intent);
        refreshUI();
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
        if (themeMode == 1) return false;
        if (themeMode == 2) return true;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private void loadColors() {
        if (isDarkTheme()) {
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
            cWarningSoft = Color.parseColor("#3F1D06");
            cDanger = Color.parseColor("#FB7185");
            cDangerSoft = Color.parseColor("#44101D");
            cPurple = Color.parseColor("#A78BFA");
            cPurpleSoft = Color.parseColor("#2E1065");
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
            cWarningSoft = Color.parseColor("#FEF3C7");
            cDanger = Color.parseColor("#E11D48");
            cDangerSoft = Color.parseColor("#FFE4E6");
            cPurple = Color.parseColor("#7C3AED");
            cPurpleSoft = Color.parseColor("#EDE9FE");
        }
        if (rootLayout != null) rootLayout.setBackgroundColor(cBgScreen);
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
        headerContainer.setPadding(dp(16), dp(10), dp(16), dp(6));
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
        transferTitleTv = UiHelper.makeText(this, "", cTextPrimary, 13, true);
        tTop.addView(transferTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView cancelT = UiHelper.makeText(this, "إلغاء", cDanger, 12, true);
        cancelT.setPadding(dp(10), dp(4), dp(10), dp(4));
        cancelT.setOnClickListener(v -> {
            if (activeCancel != null) activeCancel.cancel();
        });
        tTop.addView(cancelT);
        transferCard.addView(tTop);

        transferBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        tbLp.topMargin = dp(8);
        transferCard.addView(transferBar, tbLp);

        transferMetaTv = UiHelper.makeText(this, "", cTextSecondary, 11, false);
        transferMetaTv.setPadding(0, dp(5), 0, 0);
        transferCard.addView(transferMetaTv);

        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tcLp.setMargins(dp(16), 0, dp(16), dp(8));
        rootLayout.addView(transferCard, tcLp);

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        rootLayout.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Clean fixed bottom navigation bar
        View divider = new View(this);
        divider.setBackgroundColor(cBorder);
        rootLayout.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        bottomNavContainer = new LinearLayout(this);
        bottomNavContainer.setOrientation(LinearLayout.HORIZONTAL);
        bottomNavContainer.setBackgroundColor(cBgSurface);
        bottomNavContainer.setPadding(dp(6), dp(6), dp(6), dp(6));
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
        pinInput.setPadding(dp(18), dp(14), dp(18), dp(14));

        new AlertDialog.Builder(this)
                .setTitle("اتصال وإقران مع " + fallbackName)
                .setMessage("اكتب الباسورد/الرمز الظاهر في تبويب «استقبال» على الموبايل التاني:")
                .setView(pinInput)
                .setPositiveButton("اتصال الآن", (d, w) -> {
                    String pin = pinInput.getText().toString().trim();
                    if (pin.length() < 4) {
                        Toast.makeText(this, "الباسورد لازم يكون 4 حروف أو أرقام على الأقل", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    performPairRequest(ip, port, pin);
                })
                .setNegativeButton("إلغاء", null)
                .show();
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
                    Toast.makeText(this, "تم الاتصال بنجاح مع " + res.peerName + " ✓", Toast.LENGTH_LONG).show();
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

            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("طلب استقبال (جهاز غير مقترن)")
                    .setMessage(preview.toString())
                    .setCancelable(false)
                    .setPositiveButton("قبول واستلام", (d, w) -> { result.set(true); latch.countDown(); })
                    .setNegativeButton("رفض", (d, w) -> { result.set(false); latch.countDown(); })
                    .show();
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

        LinearLayout tCol = new LinearLayout(this);
        tCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameRow.addView(UiHelper.makeText(this, getString(R.string.app_name), cTextPrimary, 19, true));
        TextView ver = UiHelper.makePill(this, "v" + AppUpdater.getCurrentVersionName(this), cPrimarySoft, cPrimary, 10);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(6));
        nameRow.addView(ver, vLp);
        tCol.addView(nameRow);

        String ip = NetworkUtils.getLocalIp();
        TextView netLine = UiHelper.makeText(this,
                ip != null ? ("● متصل محليًا • " + ip) : "● شغّل Wi-Fi أو Hotspot",
                ip != null ? cPrimary : cWarning, 11, false);
        netLine.setOnClickListener(v -> {
            if (ip == null) {
                try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); } catch (Exception ignored) {}
            } else {
                copyText("IP", ip);
            }
        });
        tCol.addView(netLine);
        topRow.addView(tCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Update icon button (orange when update available, green when already downloaded & ready to install!)
        boolean isDownloaded = downloadedUpdateApk != null && downloadedUpdateApk.exists();
        boolean hasUpd = availableUpdate != null || isDownloaded;
        int uTint = isDownloaded ? cPrimary : (hasUpd ? cWarning : cBlue);
        int uBg = isDownloaded ? cPrimarySoft : (hasUpd ? cWarningSoft : cBlueSoft);
        ImageView updIcon = UiHelper.makeIconButton(this, R.drawable.ic_update, uTint, uBg, 34, v -> onUpdateActionClicked());
        LinearLayout.LayoutParams upLp = (LinearLayout.LayoutParams) updIcon.getLayoutParams();
        upLp.setMarginEnd(dp(6));
        topRow.addView(updIcon, upLp);

        TextView devChip = UiHelper.makePill(this, deviceName, cBgSurface, cTextSecondary, 11);
        devChip.setMaxWidth(dp(120));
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
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        String lat = lastPingMs > 0 ? (" • " + lastPingMs + "ms") : "";
        TextView title = UiHelper.makeText(this, "● " + pairedPeerName + lat, cPrimary, 12, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pingBtn = UiHelper.makePill(this, "فحص", cBlueSoft, cBlue, 10);
        pingBtn.setOnClickListener(v -> pingConnectedPeer());
        row.addView(pingBtn);

        TextView discBtn = UiHelper.makePill(this, "قطع", cDangerSoft, cDanger, 10);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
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
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(4), dp(6), dp(4), dp(6));
        item.setBackground(UiHelper.rippleRoundRect(
                active ? cPrimarySoft : Color.TRANSPARENT, UiHelper.withAlpha(cPrimary, 40), dp(12)));
        item.addView(UiHelper.makeIcon(this, iconRes, active ? cPrimary : cTextMuted, 20));
        TextView tv = UiHelper.makeText(this, label, active ? cPrimary : cTextMuted, 11, active);
        tv.setPadding(0, dp(2), 0, 0);
        tv.setSingleLine(true);
        item.addView(tv);
        item.setOnClickListener(v -> {
            currentTab = tabIdx;
            if (tabIdx == TAB_APPS && !appsLoaded && !loadingApps) loadInstalledAppsAsync(false);
            refreshUI();
        });
        item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return item;
    }

    private void refreshUI() {
        renderHeader();
        renderPairedBanner();
        renderBottomNav();
        contentContainer.removeAllViews();

        if (currentTab == TAB_APPS) {
            // Dedicated non-ScrollView layout with ListView + sticky bottom bar for blazing performance!
            renderAppsTab(contentContainer);
            return;
        }

        ScrollView sv = new ScrollView(this);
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

    // ==================== TAB 1: SEND (CLEAN 2x2 GRID) ====================

    private void renderSendTab(LinearLayout body) {
        // 2x2 Quick Action Tiles (Zero clutter!)
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(makeActionTile(R.drawable.ic_folder, "ملفات بتبويبات", "صور، صوت، PDF، مجلد", cBlue, cBlueSoft,
                v -> openTabbedPicker(MediaPickerActivity.TAB_ALL)), weightLp(0, 5));
        r1.addView(makeActionTile(R.drawable.ic_photo, "صور وفيديو", "تحديد سريع بالمعاينة", cPrimary, cPrimarySoft,
                v -> openTabbedPicker(MediaPickerActivity.TAB_IMAGES)), weightLp(5, 0));
        body.addView(r1, marginBottomLp(10));

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(makeActionTile(R.drawable.ic_apps, "تطبيقات مثبتة", "إرسال APK من موبايلك", cPurple, cPurpleSoft,
                v -> {
                    currentTab = TAB_APPS;
                    if (!appsLoaded && !loadingApps) loadInstalledAppsAsync(false);
                    refreshUI();
                }), weightLp(0, 5));
        r2.addView(makeActionTile(R.drawable.ic_send, "مشاركة «أبو هيبة سنتر»", "QR / بلوتوث / واتساب", cWarning, cWarningSoft,
                v -> openShareSelfApkDialog()), weightLp(5, 0));
        body.addView(r2, marginBottomLp(10));

        // Slim Text / Link Beam bar
        LinearLayout textBar = makeCard();
        textBar.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout tbRow = new LinearLayout(this);
        tbRow.setOrientation(LinearLayout.HORIZONTAL);
        tbRow.setGravity(Gravity.CENTER_VERTICAL);
        tbRow.addView(UiHelper.makeIcon(this, R.drawable.ic_text, cBlue, 20));
        tbRow.addView(UiHelper.makeText(this, "  إرسال نص أو رابط سريع (الحافظة / QR)", cTextPrimary, 12, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tbRow.addView(UiHelper.makePill(this, "فتح", cBlueSoft, cBlue, 11));
        textBar.addView(tbRow);
        textBar.setOnClickListener(v -> promptTextBeam());
        body.addView(textBar, marginBottomLp(12));

        // Queued Files Card (with thumbnails for photos/videos!)
        int qCount;
        long qBytes;
        List<TransferFile> snap;
        synchronized (queuedFiles) {
            qCount = queuedFiles.size();
            qBytes = sumBytes(queuedFiles);
            snap = new ArrayList<>(queuedFiles);
        }
        if (qCount > 0) {
            LinearLayout qCard = makeTintedCard(cPrimarySoft, cPrimary);
            LinearLayout qHdr = new LinearLayout(this);
            qHdr.setOrientation(LinearLayout.HORIZONTAL);
            qHdr.setGravity(Gravity.CENTER_VERTICAL);
            qHdr.addView(UiHelper.makeText(this,
                    "جاهز للإرسال: " + qCount + " عنصر • " + TransferFile.formatBytes(qBytes),
                    cPrimary, 13, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView clr = UiHelper.makeText(this, "مسح", cDanger, 11, true);
            clr.setPadding(dp(8), dp(2), dp(4), dp(2));
            clr.setOnClickListener(v -> {
                synchronized (queuedFiles) { queuedFiles.clear(); }
                refreshUI();
            });
            qHdr.addView(clr);
            qCard.addView(qHdr);

            int show = Math.min(snap.size(), 6);
            for (int i = 0; i < show; i++) {
                final TransferFile f = snap.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8), dp(6), dp(8), dp(6));
                row.setBackground(UiHelper.roundRect(cBgSurface, dp(10)));

                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(38), dp(38));
                iv.setBackground(UiHelper.roundRect(cBgSurfaceAlt, dp(8)));
                iv.setTag(f.uri.toString());
                if (f.mimeType.startsWith("image/") || f.mimeType.startsWith("video/")) {
                    Bitmap bm = queueThumbCache.get(f.uri.toString());
                    if (bm != null) iv.setImageBitmap(bm);
                    else {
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
                row.addView(iv, ivLp);

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(dp(8), 0, dp(6), 0);
                TextView nm = UiHelper.makeText(this, f.name, cTextPrimary, 12, true);
                nm.setSingleLine(true);
                nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                info.addView(nm);
                info.addView(UiHelper.makeText(this, TransferFile.formatBytes(f.sizeBytes), cTextMuted, 10, false));
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView rm = UiHelper.makeText(this, "✕", cDanger, 13, true);
                rm.setPadding(dp(8), dp(4), dp(6), dp(4));
                rm.setOnClickListener(v -> {
                    synchronized (queuedFiles) { queuedFiles.remove(f); }
                    refreshUI();
                });
                row.addView(rm);

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = dp(6);
                qCard.addView(row, rLp);
            }
            if (snap.size() > show) {
                TextView more = UiHelper.makeText(this, "... و" + (snap.size() - show) + " عناصر أخرى", cTextSecondary, 11, false);
                more.setPadding(0, dp(6), 0, 0);
                qCard.addView(more);
            }

            if (isPaired()) {
                TextView sendNow = UiHelper.makeText(this, "إرسال الآن إلى " + pairedPeerName + " (" + qCount + ")", Color.WHITE, 13, true);
                sendNow.setGravity(Gravity.CENTER);
                sendNow.setPadding(dp(12), dp(11), dp(12), dp(11));
                sendNow.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
                sendNow.setOnClickListener(v -> sendQueuedTo(pairedPeerIp, pairedPeerPort, pairedPeerName, pairedToken));
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.topMargin = dp(10);
                qCard.addView(sendNow, sLp);
            }
            body.addView(qCard, marginBottomLp(12));
        }

        // Nearby Devices + Connect Card
        LinearLayout peersCard = makeCard();
        LinearLayout pHdr = new LinearLayout(this);
        pHdr.setOrientation(LinearLayout.HORIZONTAL);
        pHdr.setGravity(Gravity.CENTER_VERTICAL);
        pHdr.addView(UiHelper.makeText(this, "الأجهزة القريبة والاتصال", cTextPrimary, 14, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ipBtn = UiHelper.makePill(this, "IP يدوي", cBgSurfaceAlt, cBlue, 10);
        ipBtn.setOnClickListener(v -> promptManualIpPair());
        pHdr.addView(ipBtn);
        peersCard.addView(pHdr);

        if (!isPaired()) {
            LinearLayout scanBtn = new LinearLayout(this);
            scanBtn.setOrientation(LinearLayout.HORIZONTAL);
            scanBtn.setGravity(Gravity.CENTER);
            scanBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            scanBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
            scanBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_qr, Color.WHITE, 18));
            scanBtn.addView(UiHelper.makeText(this, " مسح باركود QR للاتصال فورًا", Color.WHITE, 12, true));
            scanBtn.setOnClickListener(v -> openQrScanner());
            LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sbLp.topMargin = dp(10);
            peersCard.addView(scanBtn, sbLp);
        }

        if (nearbyPeers.isEmpty()) {
            TextView waiting = UiHelper.makeText(this,
                    "جارٍ البحث تلقائيًا عن أجهزة قريبة على نفس الشبكة...",
                    cTextMuted, 11, false);
            waiting.setPadding(0, dp(10), 0, dp(2));
            peersCard.addView(waiting);
        } else {
            for (final PeerDevice peer : nearbyPeers) {
                boolean isThisPaired = isPaired() && peer.ip.equals(pairedPeerIp);
                LinearLayout pRow = new LinearLayout(this);
                pRow.setOrientation(LinearLayout.HORIZONTAL);
                pRow.setGravity(Gravity.CENTER_VERTICAL);
                pRow.setPadding(dp(10), dp(9), dp(10), dp(9));
                pRow.setBackground(UiHelper.roundRectBorder(
                        isThisPaired ? cPrimarySoft : cBgSurfaceAlt,
                        isThisPaired ? cPrimary : cBorder,
                        dp(isThisPaired ? 2 : 1), dp(12)));
                pRow.addView(UiHelper.makeIcon(this, R.drawable.ic_phone, isThisPaired ? cPrimary : cBlue, 22));

                LinearLayout pInfo = new LinearLayout(this);
                pInfo.setOrientation(LinearLayout.VERTICAL);
                pInfo.setPadding(dp(8), 0, dp(8), 0);
                pInfo.addView(UiHelper.makeText(this, peer.name, cTextPrimary, 13, true));
                pInfo.addView(UiHelper.makeText(this, isThisPaired ? (peer.ip + " • مقترن ✓") : peer.ip, cTextMuted, 10, false));
                pRow.addView(pInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (isThisPaired) {
                    TextView sBtn = UiHelper.makePill(this, "إرسال", cPrimary, Color.WHITE, 11);
                    sBtn.setOnClickListener(v -> sendQueuedTo(peer.ip, peer.port, peer.name, pairedToken));
                    pRow.addView(sBtn);
                } else {
                    TextView cBtn = UiHelper.makePill(this, "اتصال", cBlue, Color.WHITE, 11);
                    cBtn.setOnClickListener(v -> connectWithPin(peer.ip, peer.port, peer.name));
                    pRow.addView(cBtn);
                }
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pLp.topMargin = dp(8);
                peersCard.addView(pRow, pLp);
            }
        }
        body.addView(peersCard);
    }

    private View makeActionTile(int iconRes, String title, String sub, int tint, int softBg, View.OnClickListener l) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(12), dp(14), dp(12), dp(14));
        tile.setBackground(UiHelper.rippleRoundRectBorder(cBgSurface, cBorder, dp(1), UiHelper.withAlpha(tint, 40), dp(16)));

        LinearLayout iconWrap = new LinearLayout(this);
        iconWrap.setGravity(Gravity.CENTER);
        iconWrap.setBackground(UiHelper.roundRect(softBg, dp(12)));
        iconWrap.addView(UiHelper.makeIcon(this, iconRes, tint, 22));
        tile.addView(iconWrap, new LinearLayout.LayoutParams(dp(42), dp(42)));

        TextView t = UiHelper.makeText(this, title, cTextPrimary, 13, true);
        t.setPadding(0, dp(10), 0, dp(2));
        tile.addView(t);

        TextView s = UiHelper.makeText(this, sub, cTextMuted, 10, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(s);

        tile.setOnClickListener(l);
        return tile;
    }

    // ==================== TAB 2: INSTALLED APPS (SHAREIT-STYLE) ====================

    private void renderAppsTab(LinearLayout container) {
        LinearLayout topControls = new LinearLayout(this);
        topControls.setOrientation(LinearLayout.VERTICAL);
        topControls.setPadding(dp(14), dp(4), dp(14), dp(8));

        // Search bar
        EditText searchEt = new EditText(this);
        searchEt.setHint("بحث في التطبيقات المثبتة...");
        searchEt.setText(appsSearchQuery);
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
                appsSearchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                filterAndSortApps();
            }
        });
        topControls.addView(searchEt);

        // Filter & Sort chips row
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setPadding(0, dp(8), 0, 0);

        TextView userChip = UiHelper.makePill(this, showSystemApps ? "النظام ✓" : "المستخدم",
                showSystemApps ? cWarningSoft : cPrimarySoft, showSystemApps ? cWarning : cPrimary, 11);
        userChip.setOnClickListener(v -> {
            showSystemApps = !showSystemApps;
            filterAndSortApps();
            refreshUI();
        });
        chips.addView(userChip);

        String sortLbl = appsSortMode == InstalledAppsHelper.SORT_SIZE ? "الترتيب: الحجم"
                : (appsSortMode == InstalledAppsHelper.SORT_RECENT ? "الترتيب: الأحدث" : "الترتيب: الاسم");
        TextView sortChip = UiHelper.makePill(this, sortLbl, cBgSurface, cTextSecondary, 11);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.setMarginStart(dp(6));
        sortChip.setOnClickListener(v -> {
            appsSortMode = (appsSortMode + 1) % 3;
            filterAndSortApps();
            refreshUI();
        });
        chips.addView(sortChip, scLp);

        View spacer = new View(this);
        chips.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView reloadChip = UiHelper.makePill(this, "تحديث", cBlueSoft, cBlue, 11);
        reloadChip.setOnClickListener(v -> loadInstalledAppsAsync(true));
        chips.addView(reloadChip);
        topControls.addView(chips);
        container.addView(topControls);

        appsLoadingBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        appsLoadingBar.setIndeterminate(true);
        appsLoadingBar.setVisibility(loadingApps ? View.VISIBLE : View.GONE);
        container.addView(appsLoadingBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        appsEmptyTv = UiHelper.makeText(this, "جارٍ قراءة التطبيقات المثبتة...", cTextMuted, 13, false);
        appsEmptyTv.setGravity(Gravity.CENTER);
        appsEmptyTv.setPadding(dp(20), dp(30), dp(20), dp(30));
        appsEmptyTv.setVisibility(visibleApps.isEmpty() ? View.VISIBLE : View.GONE);
        container.addView(appsEmptyTv);

        appsAdapter = new AppsListAdapter();
        ListView lv = new ListView(this);
        lv.setAdapter(appsAdapter);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setPadding(dp(14), 0, dp(14), dp(8));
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

        // Sticky bottom action bar when apps are selected
        LinearLayout actBar = new LinearLayout(this);
        actBar.setOrientation(LinearLayout.HORIZONTAL);
        actBar.setGravity(Gravity.CENTER_VERTICAL);
        actBar.setBackgroundColor(cBgSurface);
        actBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        actBar.setVisibility(selectedPackages.isEmpty() ? View.GONE : View.VISIBLE);

        TextView clearSel = UiHelper.makeText(this, "مسح", cDanger, 12, true);
        clearSel.setPadding(dp(10), dp(8), dp(10), dp(8));
        clearSel.setOnClickListener(v -> {
            selectedPackages.clear();
            appsAdapter.notifyDataSetChanged();
            renderBottomNav();
            refreshUI();
        });
        actBar.addView(clearSel);

        appsBarConfirmBtn = UiHelper.makeText(this, "إضافة المحدد للإرسال (" + selectedPackages.size() + ")", Color.WHITE, 12, true);
        appsBarConfirmBtn.setGravity(Gravity.CENTER);
        appsBarConfirmBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        appsBarConfirmBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        appsBarConfirmBtn.setOnClickListener(v -> queueSelectedInstalledApps());
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        abLp.setMarginStart(dp(8));
        actBar.addView(appsBarConfirmBtn, abLp);
        container.addView(actBar);

        if (!appsLoaded && !loadingApps) loadInstalledAppsAsync(false);
    }

    private void updateAppsActionBar() {
        if (appsBarConfirmBtn != null) {
            appsBarConfirmBtn.setText("إضافة المحدد للإرسال (" + selectedPackages.size() + ")");
        }
        // Refresh full tab if visibility flipped between 0 and 1
        refreshUI();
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
        new AlertDialog.Builder(this)
                .setTitle("تطبيقات مقسّمة (Split APK)")
                .setMessage("بعض التطبيقات المختارة مقسّمة إلى أكثر من ملف. هل تريد تجميعها كحزمة (.apks) كاملة حتى تعمل عند التثبيت على هاتف آخر، أم إرسال base.apk فقط؟")
                .setPositiveButton("تجميع كامل (.apks)", (d, w) -> addAppsWithBundling(chosen, true))
                .setNeutralButton("base.apk فقط", (d, w) -> addAppsWithBundling(chosen, false))
                .setNegativeButton("إلغاء", null)
                .show();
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
                Toast.makeText(MainActivity.this, "تمت إضافة " + count + " تطبيق لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void showSingleAppActionsDialog(final InstalledAppsHelper.AppEntry app) {
        String[] opts = app.isSplit
                ? new String[]{"➕ إضافة base.apk لقائمة الإرسال", "📦 تجميع وإضافة حزمة كاملة (.apks)", "📤 مشاركة عبر النظام", "💾 حفظ نسخة APK"}
                : new String[]{"➕ إضافة لقائمة الإرسال", "📤 مشاركة عبر النظام", "💾 حفظ نسخة APK في Downloads/QuickBeam"};
        new AlertDialog.Builder(this)
                .setTitle(app.label + " (" + TransferFile.formatBytes(app.totalSplitSizeBytes) + ")")
                .setItems(opts, (d, which) -> {
                    if (app.isSplit) {
                        if (which == 0) {
                            synchronized (queuedFiles) { addUniqueQueueItem(InstalledAppsHelper.toBaseTransferFile(app)); }
                            Toast.makeText(this, "تمت الإضافة لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
                            renderBottomNav();
                        } else if (which == 1) {
                            addAppsWithBundling(Collections.singletonList(app), true);
                        } else if (which == 2) {
                            shareInstalledAppViaSystem(app);
                        } else {
                            saveInstalledAppCopy(app);
                        }
                    } else {
                        if (which == 0) {
                            synchronized (queuedFiles) { addUniqueQueueItem(InstalledAppsHelper.toBaseTransferFile(app)); }
                            Toast.makeText(this, "تمت الإضافة لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
                            renderBottomNav();
                        } else if (which == 1) {
                            shareInstalledAppViaSystem(app);
                        } else {
                            saveInstalledAppCopy(app);
                        }
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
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

    private class AppsListAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleApps.size(); }
        @Override public Object getItem(int pos) { return visibleApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            final InstalledAppsHelper.AppEntry app = visibleApps.get(pos);
            final boolean isSel = selectedPackages.contains(app.packageName);

            LinearLayout outer = new LinearLayout(MainActivity.this);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setPadding(0, dp(3), 0, dp(3));

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setBackground(UiHelper.roundRectBorder(
                    isSel ? cPrimarySoft : cBgSurface,
                    isSel ? cPrimary : cBorder,
                    dp(isSel ? 2 : 1), dp(14)));

            ImageView iconIv = new ImageView(MainActivity.this);
            Drawable d = InstalledAppsHelper.getIcon(MainActivity.this, app.packageName);
            if (d != null) iconIv.setImageDrawable(d);
            else iconIv.setImageResource(R.drawable.ic_apps);
            row.addView(iconIv, new LinearLayout.LayoutParams(dp(42), dp(42)));

            LinearLayout info = new LinearLayout(MainActivity.this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(10), 0, dp(8), 0);

            LinearLayout nameRow = new LinearLayout(MainActivity.this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView nameTv = UiHelper.makeText(MainActivity.this, app.label, cTextPrimary, 13, true);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            nameRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (app.isSplit) {
                TextView splitTag = UiHelper.makePill(MainActivity.this, "Split", cWarningSoft, cWarning, 9);
                nameRow.addView(splitTag);
            }
            info.addView(nameRow);

            String verPart = (app.versionName != null && !app.versionName.isEmpty()) ? ("v" + app.versionName + " • ") : "";
            info.addView(UiHelper.makeText(MainActivity.this,
                    verPart + TransferFile.formatBytes(app.totalSplitSizeBytes), cTextMuted, 11, false));
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView quickBtn = UiHelper.makePill(MainActivity.this, isSel ? "✓" : "خيارات",
                    isSel ? cPrimary : cBgSurfaceAlt, isSel ? Color.WHITE : cBlue, 10);
            quickBtn.setOnClickListener(v -> showSingleAppActionsDialog(app));
            row.addView(quickBtn);

            outer.addView(row);
            return outer;
        }
    }

    // ==================== TAB 3: RECEIVE (QR & WEB SHARE) ====================

    private void renderReceiveTab(LinearLayout body) {
        String ip = NetworkUtils.getLocalIp();
        LinearLayout card = makeCard();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView pinLbl = UiHelper.makeText(this, "امسح الباركود أو أدخل الباسورد للاتصال", cTextSecondary, 12, true);
        card.addView(pinLbl);

        if (ip != null) {
            String payload = QrHelper.buildPairingPayload(ip, tcpPort, pairingPin, deviceName);
            Bitmap qr = QrHelper.generateQrBitmap(payload, dp(200));
            if (qr != null) {
                LinearLayout qrWrap = new LinearLayout(this);
                qrWrap.setGravity(Gravity.CENTER);
                qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
                qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(16)));
                ImageView qrIv = new ImageView(this);
                qrIv.setImageBitmap(qr);
                qrWrap.addView(qrIv, new LinearLayout.LayoutParams(dp(186), dp(186)));
                LinearLayout.LayoutParams qwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qwLp.topMargin = dp(10);
                card.addView(qrWrap, qwLp);
            }
        }

        String displayed = showPassword ? pairingPin : pairingPin.replaceAll(".", "•");
        LinearLayout pwRow = new LinearLayout(this);
        pwRow.setOrientation(LinearLayout.HORIZONTAL);
        pwRow.setGravity(Gravity.CENTER);
        pwRow.setPadding(dp(18), dp(8), dp(14), dp(8));
        pwRow.setBackground(UiHelper.roundRectBorder(cPrimarySoft, cPrimary, dp(2), dp(14)));
        pwRow.addView(UiHelper.makeIcon(this, R.drawable.ic_lock, cPrimary, 18));
        pwRow.addView(UiHelper.makeText(this, "  " + displayed + "  ", cPrimary, 24, true));
        TextView eyeBtn = UiHelper.makeText(this, showPassword ? "إخفاء" : "إظهار", cBlue, 11, true);
        eyeBtn.setPadding(dp(8), dp(4), dp(6), dp(4));
        eyeBtn.setOnClickListener(v -> { showPassword = !showPassword; refreshUI(); });
        pwRow.addView(eyeBtn);

        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwLp.topMargin = dp(12);
        card.addView(pwRow, pwLp);

        LinearLayout pwBtns = new LinearLayout(this);
        pwBtns.setOrientation(LinearLayout.HORIZONTAL);
        pwBtns.setPadding(0, dp(10), 0, 0);

        TextView changePwBtn = UiHelper.makeText(this, "تغيير الباسورد", Color.WHITE, 12, true);
        changePwBtn.setGravity(Gravity.CENTER);
        changePwBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        changePwBtn.setBackground(UiHelper.rippleRoundRect(cBlue, UiHelper.withAlpha(Color.WHITE, 60), dp(10)));
        changePwBtn.setOnClickListener(v -> promptChangePassword());
        pwBtns.addView(changePwBtn, weightLp(0, 4));

        TextView randBtn = UiHelper.makeText(this, "رمز عشوائي", cPrimary, 12, true);
        randBtn.setGravity(Gravity.CENTER);
        randBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        randBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 50), dp(10)));
        randBtn.setOnClickListener(v -> {
            fixedPassword = false;
            prefs.edit().putBoolean(KEY_FIXED_PW, false).apply();
            regeneratePin();
            refreshUI();
            Toast.makeText(this, "تم توليد رمز جديد", Toast.LENGTH_SHORT).show();
        });
        pwBtns.addView(randBtn, weightLp(4, 0));
        card.addView(pwBtns, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView fixedBtn = UiHelper.makeText(this,
                fixedPassword ? "✓ تثبيت الباسورد دائمًا: مفعّل" : "تثبيت الباسورد دائمًا: موقّف",
                fixedPassword ? cPrimary : cTextSecondary, 11, true);
        fixedBtn.setGravity(Gravity.CENTER);
        fixedBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        fixedBtn.setBackground(UiHelper.rippleRoundRectBorder(
                fixedPassword ? cPrimarySoft : cBgSurfaceAlt,
                fixedPassword ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(10)));
        fixedBtn.setOnClickListener(v -> {
            fixedPassword = !fixedPassword;
            prefs.edit().putBoolean(KEY_FIXED_PW, fixedPassword).putString(KEY_CUSTOM_PW, pairingPin).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fxLp.topMargin = dp(8);
        card.addView(fixedBtn, fxLp);

        if (ip != null) {
            TextView ipBox = UiHelper.makePill(this, "IP: " + ip + " • منفذ " + tcpPort + " (اضغط للنسخ)", cBgSurfaceAlt, cBlue, 11);
            LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ipLp.topMargin = dp(8);
            ipBox.setOnClickListener(v -> copyText("IP", ip));
            card.addView(ipBox, ipLp);
        }
        body.addView(card, marginBottomLp(10));

        body.addView(buildWebShareCard(), marginBottomLp(10));

        LinearLayout tip = makeTintedCard(cPrimarySoft, cPrimary);
        tip.addView(UiHelper.makeText(this, "لأقصى سرعة بدون راوتر (50+ MB/s)", cPrimary, 12, true));
        TextView tt = UiHelper.makeText(this,
                "افتح Hotspot 5GHz على موبايل ووصّل التاني عليه، ثم امسح الباركود.",
                cTextPrimary, 11, false);
        tt.setPadding(0, dp(3), 0, 0);
        tip.addView(tt);
        body.addView(tip);
    }

    private View buildWebShareCard() {
        LinearLayout webCard = makeCard();
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.addView(UiHelper.makeIcon(this, R.drawable.ic_globe, cBlue, 22));
        hdr.addView(UiHelper.makeText(this, "  مشاركة بالمتصفح (آيفون / كمبيوتر)", cTextPrimary, 13, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        webCard.addView(hdr);

        boolean running = webServer != null && webServer.isRunning();
        String ip = NetworkUtils.getLocalIp();
        if (running && ip != null) {
            final String url = "http://" + ip + ":" + webServer.getPort();
            LinearLayout urlRow = new LinearLayout(this);
            urlRow.setOrientation(LinearLayout.HORIZONTAL);
            urlRow.setGravity(Gravity.CENTER_VERTICAL);
            urlRow.setPadding(dp(12), dp(8), dp(8), dp(8));
            urlRow.setBackground(UiHelper.roundRectBorder(cBlueSoft, cBlue, dp(1), dp(10)));
            TextView uTv = UiHelper.makeText(this, url, cBlue, 13, true);
            uTv.setTextIsSelectable(true);
            urlRow.addView(uTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            urlRow.addView(UiHelper.makeIconButton(this, R.drawable.ic_copy, cBlue, Color.TRANSPARENT, 34, v -> copyText("URL", url)));
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.topMargin = dp(8);
            webCard.addView(urlRow, uLp);

            Bitmap webQr = QrHelper.generateQrBitmap(url, dp(150));
            if (webQr != null) {
                LinearLayout qrBox = new LinearLayout(this);
                qrBox.setGravity(Gravity.CENTER);
                qrBox.setPadding(dp(8), dp(8), dp(8), dp(8));
                qrBox.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(12)));
                ImageView qiv = new ImageView(this);
                qiv.setImageBitmap(webQr);
                qrBox.addView(qiv, new LinearLayout.LayoutParams(dp(136), dp(136)));
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qlp.gravity = Gravity.CENTER_HORIZONTAL;
                qlp.topMargin = dp(10);
                webCard.addView(qrBox, qlp);
            }
        } else {
            TextView desc = UiHelper.makeText(this, "شغّل سيرفر محلي مؤقت لتبادل الملفات مع أي جهاز من المتصفح.", cTextMuted, 11, false);
            desc.setPadding(0, dp(6), 0, dp(2));
            webCard.addView(desc);
        }

        TextView toggle = UiHelper.makeText(this, running ? "إيقاف سيرفر المتصفح" : "تشغيل سيرفر المتصفح", Color.WHITE, 12, true);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(14), dp(10), dp(14), dp(10));
        toggle.setBackground(UiHelper.rippleRoundRect(running ? cDanger : cBlue, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        toggle.setOnClickListener(v -> {
            if (running) webServer.stop();
            else if (NetworkUtils.getLocalIp() == null) Toast.makeText(this, "وصّل Wi-Fi أو Hotspot الأول", Toast.LENGTH_SHORT).show();
            else if (!webServer.start()) Toast.makeText(this, "تعذر تشغيل سيرفر المتصفح", Toast.LENGTH_SHORT).show();
            refreshUI();
        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(10);
        webCard.addView(toggle, tLp);
        return webCard;
    }

    // ==================== TAB 4: MORE (SETTINGS, UPDATER & HISTORY) ====================

    private void renderMoreTab(LinearLayout body) {
        // 1. Update Card (clearly reflects Ready-to-Install vs Available vs Check!)
        boolean isDownloaded = downloadedUpdateApk != null && downloadedUpdateApk.exists();
        boolean hasUpd = availableUpdate != null || isDownloaded;
        LinearLayout updCard = makeTintedCard(
                isDownloaded ? cPrimarySoft : (hasUpd ? cWarningSoft : cBlueSoft),
                isDownloaded ? cPrimary : (hasUpd ? cWarning : cBlue));
        LinearLayout ucRow = new LinearLayout(this);
        ucRow.setOrientation(LinearLayout.HORIZONTAL);
        ucRow.setGravity(Gravity.CENTER_VERTICAL);
        ucRow.addView(UiHelper.makeIcon(this, R.drawable.ic_update,
                isDownloaded ? cPrimary : (hasUpd ? cWarning : cBlue), 22));
        LinearLayout ucTxt = new LinearLayout(this);
        ucTxt.setOrientation(LinearLayout.VERTICAL);
        ucTxt.setPadding(dp(10), 0, dp(8), 0);

        String ucTitle;
        String ucSub;
        String ucBtn;
        if (isDownloaded) {
            String ver = prefs.getString(KEY_PENDING_APK_VER, availableUpdate != null ? availableUpdate.versionName : "الجديد");
            ucTitle = "التحديث جاهز للتثبيت (v" + ver + ")";
            ucSub = "تم التنزيل والتحقق — اضغط للتثبيت مباشرةً بدون إعادة تحميل";
            ucBtn = "تثبيت الآن";
        } else if (availableUpdate != null) {
            ucTitle = "تحديث جديد متاح: v" + availableUpdate.versionName;
            ucSub = "اضغط لتنزيل التحديث وتثبيته من داخل التطبيق";
            ucBtn = "تنزيل";
        } else {
            ucTitle = checkingUpdate ? "جارٍ البحث عن تحديثات..." : "تحديث التطبيق أونلاين";
            ucSub = "الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this) + " • عبر GitHub";
            ucBtn = "فحص";
        }
        ucTxt.addView(UiHelper.makeText(this, ucTitle,
                isDownloaded ? cPrimary : (hasUpd ? cWarning : cBlue), 13, true));
        ucTxt.addView(UiHelper.makeText(this, ucSub, cTextSecondary, 11, false));
        ucRow.addView(ucTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ucRow.addView(UiHelper.makePill(this, ucBtn,
                isDownloaded ? cPrimary : (hasUpd ? cWarning : cBlue), Color.WHITE, 11));
        updCard.addView(ucRow);
        updCard.setOnClickListener(v -> onUpdateActionClicked());
        body.addView(updCard, marginBottomLp(10));

        // 2. Settings Card (Theme, Device Name, Auto-accept)
        LinearLayout setCard = makeCard();
        setCard.addView(UiHelper.makeText(this, "الإعدادات السريعة", cTextPrimary, 14, true));

        // Theme selector
        TextView thLbl = UiHelper.makeText(this, "المظهر:", cTextSecondary, 11, true);
        thLbl.setPadding(0, dp(8), 0, dp(4));
        setCard.addView(thLbl);
        LinearLayout thRow = new LinearLayout(this);
        thRow.setOrientation(LinearLayout.HORIZONTAL);
        thRow.addView(makeThemeChip("تلقائي", 0), weightLp(0, 3));
        thRow.addView(makeThemeChip("فاتح", 1), weightLp(3, 3));
        thRow.addView(makeThemeChip("داكن", 2), weightLp(3, 0));
        setCard.addView(thRow);

        // Auto accept toggle
        TextView autoBtn = UiHelper.makeText(this,
                autoAccept ? "✓ القبول التلقائي لغير المقترنين: مفعّل" : "القبول التلقائي لغير المقترنين: موقّف",
                autoAccept ? Color.WHITE : cTextSecondary, 11, true);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        autoBtn.setBackground(UiHelper.rippleRoundRect(
                autoAccept ? cPrimary : cBgSurfaceAlt, UiHelper.withAlpha(cPrimary, 50), dp(10)));
        autoBtn.setOnClickListener(v -> {
            autoAccept = !autoAccept;
            prefs.edit().putBoolean(KEY_AUTO_ACCEPT, autoAccept).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(10);
        setCard.addView(autoBtn, aLp);
        body.addView(setCard, marginBottomLp(12));

        // 3. History List
        List<HistoryStore.Record> list = historyStore.getAll();
        LinearLayout hHdr = new LinearLayout(this);
        hHdr.setOrientation(LinearLayout.HORIZONTAL);
        hHdr.setGravity(Gravity.CENTER_VERTICAL);
        hHdr.setPadding(dp(2), 0, dp(2), dp(6));
        hHdr.addView(UiHelper.makeText(this, "سجل النقل (" + list.size() + ")", cTextPrimary, 14, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!list.isEmpty()) {
            TextView clear = UiHelper.makeText(this, "مسح الكل", cDanger, 11, true);
            clear.setPadding(dp(6), dp(2), dp(6), dp(2));
            clear.setOnClickListener(v -> { historyStore.clear(); refreshUI(); });
            hHdr.addView(clear);
        }
        body.addView(hHdr);

        if (list.isEmpty()) {
            LinearLayout empty = makeCard();
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(dp(20), dp(22), dp(20), dp(22));
            empty.addView(UiHelper.makeIcon(this, R.drawable.ic_history, cTextMuted, 30));
            TextView et = UiHelper.makeText(this, "لا يوجد سجل نقل بعد", cTextMuted, 13, false);
            et.setPadding(0, dp(6), 0, 0);
            empty.addView(et);
            body.addView(empty);
            return;
        }

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            final HistoryStore.Record r = list.get(i);
            LinearLayout row = makeCard();
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiHelper.makePill(this, r.outgoing ? "إرسال" : "استقبال",
                    r.outgoing ? cPrimarySoft : cBlueSoft, r.outgoing ? cPrimary : cBlue, 10));
            TextView nm = UiHelper.makeText(this, "  " + r.fileName, cTextPrimary, 12, true);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            top.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (r.verified) top.addView(UiHelper.makeText(this, "✓ ", cPrimary, 12, true));

            TextView delBtn = UiHelper.makeText(this, "✕", cDanger, 12, true);
            delBtn.setPadding(dp(6), dp(2), dp(4), dp(2));
            delBtn.setOnClickListener(v -> {
                historyStore.removeAt(idx);
                refreshUI();
            });
            top.addView(delBtn);
            row.addView(top);

            LinearLayout bot = new LinearLayout(this);
            bot.setOrientation(LinearLayout.HORIZONTAL);
            bot.setGravity(Gravity.CENTER_VERTICAL);
            bot.setPadding(0, dp(5), 0, 0);
            TextView meta = UiHelper.makeText(this,
                    TransferFile.formatBytes(r.sizeBytes) + " • " + r.peerName + " • " + sdf.format(new Date(r.timestampMs)),
                    cTextMuted, 10, false);
            bot.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (!r.uriString.isEmpty()) {
                TextView resendBtn = UiHelper.makePill(this, "إعادة إرسال", cPrimarySoft, cPrimary, 10);
                resendBtn.setOnClickListener(v -> {
                    try {
                        Uri u = Uri.parse(r.uriString);
                        synchronized (queuedFiles) { addUniqueQueueItem(StorageHelper.resolveUri(this, u)); }
                        currentTab = TAB_SEND;
                        refreshUI();
                        Toast.makeText(this, "تمت الإضافة لقائمة الإرسال ✓", Toast.LENGTH_SHORT).show();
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

    private View makeThemeChip(String label, int mode) {
        boolean sel = themeMode == mode;
        TextView tv = UiHelper.makeText(this, label, sel ? Color.WHITE : cTextSecondary, 11, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        tv.setBackground(UiHelper.rippleRoundRectBorder(
                sel ? cPrimary : cBgSurfaceAlt,
                sel ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(10)));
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

    private void openQrScanner() {
        startActivityForResult(new Intent(this, QrScannerActivity.class), REQ_SCAN_QR);
    }

    private void promptTextBeam() {
        final EditText input = new EditText(this);
        input.setHint("اكتب أو الصق نصًا أو رابطًا لإرساله فورًا...");
        input.setMinLines(3);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));

        // Pre-fill from clipboard if available
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (clip != null && clip.length() > 0 && clip.length() < 4000) {
                input.setText(clip.toString());
            }
        }

        new AlertDialog.Builder(this)
                .setTitle("إرسال نص أو رابط")
                .setView(input)
                .setPositiveButton("عرض كـ QR", (d, w) -> {
                    String txt = input.getText().toString().trim();
                    if (txt.isEmpty()) return;
                    Bitmap qr = QrHelper.generateQrBitmap(txt, dp(220));
                    if (qr == null) { Toast.makeText(this, "النص طويل جدًا للباركود", Toast.LENGTH_SHORT).show(); return; }
                    LinearLayout box = new LinearLayout(this);
                    box.setGravity(Gravity.CENTER);
                    box.setPadding(dp(16), dp(16), dp(16), dp(16));
                    ImageView iv = new ImageView(this);
                    iv.setImageBitmap(qr);
                    box.addView(iv, new LinearLayout.LayoutParams(dp(210), dp(210)));
                    new AlertDialog.Builder(this).setTitle("باركود النص / الرابط").setView(box)
                            .setPositiveButton("نسخ", (d2, w2) -> copyText("Text", txt))
                            .setNegativeButton("إغلاق", null).show();
                })
                .setNeutralButton("حفظ وإرسال كملف", (d, w) -> {
                    String txt = input.getText().toString().trim();
                    if (txt.isEmpty()) return;
                    saveTextAsQueuedFile(txt);
                })
                .setNegativeButton("إلغاء", null)
                .show();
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
                    Toast.makeText(MainActivity.this, "تم تجهيز " + name + " للإرسال ✓", Toast.LENGTH_SHORT).show();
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
        String[] options = new String[]{
                "📲 باركود QR للتحميل المباشر (بدون إنترنت)",
                "📤 مشاركة عبر تطبيق آخر (بلوتوث / واتساب / تيليجرام / Quick Share)",
                "➕ إضافة التطبيق لقائمة الإرسال (لإرساله لجهاز مقترن)",
                "💾 حفظ نسخة APK في Downloads/QuickBeam"
        };
        new AlertDialog.Builder(this)
                .setTitle("إرسال «أبو هيبة سنتر» (" + TransferFile.formatBytes(apkSize) + ")")
                .setItems(options, (d, which) -> {
                    if (which == 0) showSelfApkQrDialog();
                    else if (which == 1) shareSelfApkViaSystem();
                    else if (which == 2) addSelfApkToQueue();
                    else saveSelfApkCopy();
                })
                .setNegativeButton("إلغاء", null)
                .show();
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
        box.setPadding(dp(20), dp(14), dp(20), dp(10));
        box.addView(UiHelper.makeText(this,
                "خلّي الموبايل التاني يصوّر الباركود بكاميرته وهيحمّل التطبيق فورًا:", cTextSecondary, 12, false));
        Bitmap qr = QrHelper.generateQrBitmap(apkUrl, dp(220));
        if (qr != null) {
            LinearLayout qrWrap = new LinearLayout(this);
            qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
            qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(14)));
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            qrWrap.addView(iv, new LinearLayout.LayoutParams(dp(200), dp(200)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            box.addView(qrWrap, lp);
        }
        refreshUI();
        new AlertDialog.Builder(this)
                .setTitle("تحميل «أبو هيبة سنتر» بالباركود")
                .setView(box)
                .setPositiveButton("نسخ رابط التحميل", (d, w) -> copyText("APK URL", apkUrl))
                .setNeutralButton("نسخ رابط الصفحة", (d, w) -> copyText("Web URL", pageUrl))
                .setNegativeButton("إغلاق", null)
                .show();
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
            startActivity(Intent.createChooser(send, "إرسال «أبو هيبة سنتر» عبر..."));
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
                if (isFinishing() || isDestroyed()) return;
                refreshUI();
                showUpdateAvailableDialog(info);
            }

            @Override
            public void onUpToDate() {
                checkingUpdate = false;
                availableUpdate = null;
                savePendingUpdateApk(null, null);
                if (isFinishing() || isDestroyed()) return;
                if (userInitiated) {
                    refreshUI();
                    Toast.makeText(MainActivity.this,
                            "لديك أحدث إصدار بالفعل (v" + AppUpdater.getCurrentVersionName(MainActivity.this) + ") ✓",
                            Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(String message) {
                checkingUpdate = false;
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
            new AlertDialog.Builder(this)
                    .setTitle("التحديث جاهز للتثبيت (v" + info.versionName + ")")
                    .setMessage("تم تنزيل ملف التحديث والتحقق منه بالفعل. اضغط «تثبيت الآن» بدون إعادة تحميل.")
                    .setPositiveButton("تثبيت الآن", (d, w) -> {
                        AppUpdater.LaunchResult res = AppUpdater.launchInstaller(this, cached);
                        if (res == AppUpdater.LaunchResult.NEED_PERMISSION) waitingForInstallPermission = true;
                    })
                    .setNegativeButton("لاحقًا", null)
                    .show();
            return;
        }
        String sizeStr = info.assetSizeBytes > 0 ? TransferFile.formatBytes(info.assetSizeBytes) : "غير معروف";
        String msg = "الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this)
                + "\nالإصدار الجديد: v" + info.versionName
                + "\nالحجم: " + sizeStr
                + "\n\nأبرز التغييرات:\n" + info.releaseNotes;
        new AlertDialog.Builder(this)
                .setTitle(info.releaseTitle != null && !info.releaseTitle.isEmpty()
                        ? info.releaseTitle : ("تحديث جديد v" + info.versionName))
                .setMessage(msg)
                .setPositiveButton("تنزيل وتثبيت الآن", (d, w) -> startUpdateDownloadDialog(info))
                .setNegativeButton("لاحقًا", null)
                .show();
    }

    private void startUpdateDownloadDialog(final AppUpdater.UpdateInfo info) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        final TextView statusTv = UiHelper.makeText(this, "جارٍ الاتصال بخادم GitHub...", cTextSecondary, 12, false);
        statusTv.setPadding(0, dp(10), 0, 0);
        box.addView(statusTv);

        final AlertDialog dlDialog = new AlertDialog.Builder(this)
                .setTitle("تنزيل تحديث v" + info.versionName)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("إلغاء", (d, w) -> AppUpdater.cancelDownload())
                .create();
        dlDialog.show();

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
                    Toast.makeText(MainActivity.this, "تم التنزيل ✓ جارٍ فتح المثبّت...", Toast.LENGTH_LONG).show();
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
                Toast.makeText(this, "تمت إضافة " + picked.size() + " ملف للإرسال ✓", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_SCAN_QR && resultCode == RESULT_OK && data != null) {
            String raw = data.getStringExtra(QrScannerActivity.EXTRA_RESULT);
            if (raw == null || raw.trim().isEmpty()) return;
            QrHelper.PairingInfo info = QrHelper.parsePairingPayload(raw);
            if (info != null) {
                Toast.makeText(this, "تمت قراءة باركود " + info.deviceName + " — جارٍ الاتصال...", Toast.LENGTH_SHORT).show();
                performPairRequest(info.ip, info.port, info.password);
            } else if (raw.startsWith("http://") || raw.startsWith("https://")) {
                new AlertDialog.Builder(this)
                        .setTitle("تم مسح رابط")
                        .setMessage(raw)
                        .setPositiveButton("فتح الرابط", (d, w) -> {
                            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(raw))); }
                            catch (Exception e) { Toast.makeText(this, "تعذر فتح الرابط", Toast.LENGTH_SHORT).show(); }
                        })
                        .setNeutralButton("نسخ", (d, w) -> copyText("QR", raw))
                        .setNegativeButton("إغلاق", null)
                        .show();
            } else {
                new AlertDialog.Builder(this)
                        .setTitle("نتيجة مسح الباركود")
                        .setMessage(raw)
                        .setPositiveButton("نسخ", (d, w) -> copyText("QR", raw))
                        .setNegativeButton("إغلاق", null)
                        .show();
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
        input.setPadding(dp(18), dp(14), dp(18), dp(14));
        new AlertDialog.Builder(this)
                .setTitle("تغيير الباسورد / رمز الإقران")
                .setView(input)
                .setPositiveButton("حفظ وتثبيت", (d, w) -> {
                    String np = input.getText().toString().trim();
                    if (np.length() < 4) { Toast.makeText(this, "4 حروف/أرقام على الأقل", Toast.LENGTH_SHORT).show(); return; }
                    pairingPin = np;
                    fixedPassword = true;
                    prefs.edit().putBoolean(KEY_FIXED_PW, true).putString(KEY_CUSTOM_PW, np).apply();
                    refreshUI();
                    Toast.makeText(this, "تم تغيير الباسورد ✓", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void promptManualIpPair() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(4));
        final EditText ipInput = new EditText(this);
        ipInput.setHint("عنوان IP (مثال: 192.168.1.12)");
        ipInput.setInputType(InputType.TYPE_CLASS_PHONE);
        form.addView(ipInput);
        final EditText pinInput = new EditText(this);
        pinInput.setHint("الباسورد أو الرمز (4-12 حرف/رقم)");
        pinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        form.addView(pinInput);
        new AlertDialog.Builder(this)
                .setTitle("اتصال يدوي (IP + باسورد)")
                .setView(form)
                .setPositiveButton("اتصال وإقران", (d, w) -> {
                    String ip = ipInput.getText().toString().trim();
                    String pin = pinInput.getText().toString().trim();
                    if (!NetworkUtils.isValidIpv4(ip)) { Toast.makeText(this, "عنوان IP غير صالح", Toast.LENGTH_SHORT).show(); return; }
                    if (pin.length() < 4) { Toast.makeText(this, "4 حروف/أرقام على الأقل", Toast.LENGTH_SHORT).show(); return; }
                    performPairRequest(ip, TransferProtocol.DEFAULT_PORT, pin);
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void promptRenameDevice() {
        final EditText input = new EditText(this);
        input.setText(deviceName);
        input.setPadding(dp(18), dp(14), dp(18), dp(14));
        new AlertDialog.Builder(this)
                .setTitle("تغيير اسم جهازك")
                .setView(input)
                .setPositiveButton("حفظ", (d, w) -> {
                    String n = input.getText().toString().trim();
                    if (!n.isEmpty()) {
                        deviceName = n;
                        prefs.edit().putString(KEY_DEV_NAME, n).apply();
                        if (discovery != null) discovery.setDeviceName(n);
                        refreshUI();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, "تم النسخ ✓", Toast.LENGTH_SHORT).show();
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
        ll.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(16)));
        return ll;
    }

    private LinearLayout makeTintedCard(int bg, int stroke) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(12), dp(14), dp(12));
        ll.setBackground(UiHelper.roundRectBorder(bg, UiHelper.withAlpha(stroke, 110), dp(1), dp(14)));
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
