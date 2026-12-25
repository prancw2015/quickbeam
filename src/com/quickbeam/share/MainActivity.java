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
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    private static final int REQ_PICK_FILES = 301;
    private static final int REQ_LEGACY_WRITE = 302;
    private static final int REQ_SCAN_QR = 303;

    private static final int TAB_SEND = 0;
    private static final int TAB_RECEIVE = 1;
    private static final int TAB_HISTORY = 2;

    private static final String PREFS = "quickbeam_prefs";
    private static final String KEY_DEV_ID = "dev_id";
    private static final String KEY_DEV_NAME = "dev_name";
    private static final String KEY_AUTO_ACCEPT = "auto_accept";
    private static final String KEY_FIXED_PW = "fixed_pw";
    private static final String KEY_CUSTOM_PW = "custom_pw";

    // Colors
    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder;
    private int cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimarySoft, cBlue, cBlueSoft;
    private int cWarning, cWarningSoft, cDanger, cDangerSoft;

    private final SecureRandom secureRandom = new SecureRandom();
    private Handler mainHandler;
    private ExecutorService transferExec;
    private HistoryStore historyStore;
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;

    private String deviceId;
    private String deviceName;
    private boolean autoAccept;
    private boolean fixedPassword;
    private boolean showPassword = true;
    private int currentTab = TAB_SEND;

    // Pairing state (explicit verified connection before sending!)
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
    private TransferProtocol.CancelToken activeCancel;

    // Root views
    private LinearLayout rootLayout;
    private LinearLayout headerContainer;
    private LinearLayout pairedBannerContainer;
    private LinearLayout contentContainer;
    private LinearLayout transferCard;
    private ProgressBar transferBar;
    private TextView transferTitleTv;
    private TextView transferMetaTv;

    // In-app updater state
    private volatile boolean checkingUpdate = false;
    private volatile AppUpdater.UpdateInfo availableUpdate = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mainHandler = new Handler(Looper.getMainLooper());
        transferExec = Executors.newCachedThreadPool();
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
        String savedPw = prefs.getString(KEY_CUSTOM_PW, "");
        if (fixedPassword && savedPw != null && savedPw.length() >= 4) {
            pairingPin = savedPw;
        } else {
            regeneratePin();
        }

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
        releaseWakeLock();
        if (transferExec != null) transferExec.shutdownNow();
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

    private void loadColors() {
        cBgScreen = getColor(R.color.bg_screen);
        cBgSurface = getColor(R.color.bg_surface);
        cBgSurfaceAlt = getColor(R.color.bg_surface_alt);
        cBorder = getColor(R.color.border_subtle);
        cTextPrimary = getColor(R.color.text_primary);
        cTextSecondary = getColor(R.color.text_secondary);
        cTextMuted = getColor(R.color.text_muted);
        cPrimary = getColor(R.color.accent_primary);
        cPrimarySoft = getColor(R.color.accent_primary_soft);
        cBlue = getColor(R.color.accent_blue);
        cBlueSoft = getColor(R.color.accent_blue_soft);
        cWarning = getColor(R.color.accent_warning);
        cWarningSoft = getColor(R.color.accent_warning_soft);
        cDanger = getColor(R.color.accent_danger);
        cDangerSoft = getColor(R.color.accent_danger_soft);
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
        headerContainer.setPadding(dp(16), dp(12), dp(16), dp(6));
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

        setContentView(rootLayout);
    }

    // ==================== SERVICES ====================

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
                java.io.File f = new java.io.File(src);
                if (!f.exists()) return null;
                return new TransferProtocol.FileMeta(
                        SelfApkProvider.selfApkFileName(),
                        f.length(),
                        SelfApkProvider.APK_MIME);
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
                        if (currentTab == TAB_HISTORY) refreshUI();
                    });
                }
            }

            @Override
            public void onDownloadEvent(String fileName, long bytes) {
                historyStore.add(new HistoryStore.Record(System.currentTimeMillis(), true, "متصفح ويب", fileName, bytes, true, "", "*/*"));
                mainHandler.post(() -> {
                    if (currentTab == TAB_HISTORY) refreshUI();
                });
            }

            @Override
            public String getDeviceName() {
                return deviceName;
            }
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
                } catch (IOException ignored) {
                }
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
                // Only rotate PIN automatically when not using a fixed custom password
                if (!fixedPassword) {
                    regeneratePin();
                }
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
                socket,
                pairHandler,
                offer -> {
                    senderHolder[0] = offer.senderName;
                    boolean validToken = (pairedToken != null && !pairedToken.isEmpty()
                            && pairedToken.equals(offer.sessionToken));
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

        // null means control packet (PAIR or PING), already handled!
        if (sum == null) return;

        isTransferring = false;
        activeCancel = null;
        releaseWakeLock();

        mainHandler.post(() -> {
            updateTransferCardVisibility();
            if (sum.accepted) {
                if (sum.error == null) {
                    Toast.makeText(this, "تم استلام " + sum.completedFiles + " ملف في Downloads/QuickBeam ("
                            + formatSpeed(sum.avgBytesPerSec) + ")", Toast.LENGTH_LONG).show();
                } else {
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
                openFilePicker();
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
                    Toast.makeText(this, "تم إرسال " + sum.completedFiles + " ملف بنجاح ("
                            + formatSpeed(sum.avgBytesPerSec) + ") ✓", Toast.LENGTH_LONG).show();
                } else {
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

    // ==================== UI ====================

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
        nameRow.addView(UiHelper.makeText(this, getString(R.string.app_name), cTextPrimary, 20, true));
        TextView ver = UiHelper.makePill(this, "v" + AppUpdater.getCurrentVersionName(this), cPrimarySoft, cPrimary, 10);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(6));
        nameRow.addView(ver, vLp);
        tCol.addView(nameRow);
        tCol.addView(UiHelper.makeText(this, getString(R.string.privacy_badge), cTextMuted, 10, false));
        topRow.addView(tCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean hasUpdate = availableUpdate != null;
        ImageView updateIcon = UiHelper.makeIconButton(
                this, R.drawable.ic_update,
                hasUpdate ? cWarning : cBlue,
                hasUpdate ? cWarningSoft : cBlueSoft,
                34, v -> {
                    if (availableUpdate != null) {
                        showUpdateAvailableDialog(availableUpdate);
                    } else {
                        checkForAppUpdate(true);
                    }
                });
        LinearLayout.LayoutParams upLp = (LinearLayout.LayoutParams) updateIcon.getLayoutParams();
        upLp.setMarginEnd(dp(6));
        topRow.addView(updateIcon, upLp);

        ImageView shareAppIcon = UiHelper.makeIconButton(this, R.drawable.ic_send, cPrimary, cPrimarySoft, 34, v -> openShareSelfApkDialog());
        LinearLayout.LayoutParams saLp = (LinearLayout.LayoutParams) shareAppIcon.getLayoutParams();
        saLp.setMarginEnd(dp(6));
        topRow.addView(shareAppIcon, saLp);

        TextView devChip = UiHelper.makePill(this, deviceName, cPrimarySoft, cPrimary, 11);
        devChip.setMaxWidth(dp(140));
        devChip.setSingleLine(true);
        devChip.setEllipsize(TextUtils.TruncateAt.END);
        devChip.setOnClickListener(v -> promptRenameDevice());
        topRow.addView(devChip);
        headerContainer.addView(topRow);

        String ip = NetworkUtils.getLocalIp();
        LinearLayout netPill = new LinearLayout(this);
        netPill.setOrientation(LinearLayout.HORIZONTAL);
        netPill.setGravity(Gravity.CENTER_VERTICAL);
        netPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        int netBg = ip != null ? cPrimarySoft : cWarningSoft;
        int netFg = ip != null ? cPrimary : cWarning;
        netPill.setBackground(UiHelper.rippleRoundRect(netBg, UiHelper.withAlpha(netFg, 40), dp(99)));
        netPill.addView(UiHelper.makeIcon(this, R.drawable.ic_wifi, netFg, 14));
        netPill.addView(UiHelper.makeText(this,
                ip != null ? (" متصل محليًا • IP: " + ip) : " شغّل Wi-Fi أو Hotspot ثم اضغط للتحديث",
                netFg, 11, true));
        netPill.setOnClickListener(v -> {
            if (ip == null) {
                try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); } catch (Exception ignored) {}
            } else {
                refreshUI();
            }
        });
        LinearLayout.LayoutParams npLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        npLp.topMargin = dp(6);
        headerContainer.addView(netPill, npLp);
    }

    private void renderPairedBanner() {
        pairedBannerContainer.removeAllViews();
        if (!isPaired()) {
            pairedBannerContainer.setVisibility(View.GONE);
            return;
        }
        pairedBannerContainer.setVisibility(View.VISIBLE);

        LinearLayout card = makeTintedCard(cPrimarySoft, cPrimary);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String lat = lastPingMs > 0 ? (" • " + lastPingMs + " ms") : "";
        top.addView(UiHelper.makeText(this, "● متصل ومقترن مع: " + pairedPeerName + lat, cPrimary, 13, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ipTv = UiHelper.makeText(this, pairedPeerIp, cTextMuted, 10, false);
        top.addView(ipTv);
        card.addView(top);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(8), 0, 0);

        int qCount;
        synchronized (queuedFiles) { qCount = queuedFiles.size(); }
        TextView sendNow = UiHelper.makeText(this,
                qCount > 0 ? ("إرسال (" + qCount + ")") : "اختيار ملفات",
                Color.WHITE, 12, true);
        sendNow.setGravity(Gravity.CENTER);
        sendNow.setPadding(dp(10), dp(8), dp(10), dp(8));
        sendNow.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(10)));
        sendNow.setOnClickListener(v -> sendQueuedTo(pairedPeerIp, pairedPeerPort, pairedPeerName, pairedToken));
        btns.addView(sendNow, weightLp(0, 4));

        TextView pingBtn = UiHelper.makeText(this, "فحص الاتصال", cBlue, 11, true);
        pingBtn.setGravity(Gravity.CENTER);
        pingBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        pingBtn.setBackground(UiHelper.rippleRoundRect(cBlueSoft, UiHelper.withAlpha(cBlue, 40), dp(10)));
        pingBtn.setOnClickListener(v -> pingConnectedPeer());
        btns.addView(pingBtn, weightLp(3, 3));

        TextView discBtn = UiHelper.makeText(this, "قطع", cDanger, 11, true);
        discBtn.setGravity(Gravity.CENTER);
        discBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        discBtn.setBackground(UiHelper.rippleRoundRect(cDangerSoft, UiHelper.withAlpha(cDanger, 40), dp(10)));
        discBtn.setOnClickListener(v -> {
            clearPairing();
            refreshUI();
            Toast.makeText(this, "تم قطع الاتصال", Toast.LENGTH_SHORT).show();
        });
        btns.addView(discBtn, weightLp(4, 0));

        card.addView(btns);
        pairedBannerContainer.addView(card);
    }

    private void refreshUI() {
        renderHeader();
        renderPairedBanner();
        contentContainer.removeAllViews();

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(16), dp(2), dp(16), dp(10));
        tabs.addView(makeTab("إرسال", TAB_SEND));
        tabs.addView(makeTab("استقبال (QR)", TAB_RECEIVE));
        tabs.addView(makeTab("السجل (" + historyStore.getAll().size() + ")", TAB_HISTORY));
        contentContainer.addView(tabs);

        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(2), dp(16), dp(24));

        if (currentTab == TAB_SEND) renderSendTab(body);
        else if (currentTab == TAB_RECEIVE) renderReceiveTab(body);
        else renderHistoryTab(body);

        sv.addView(body);
        contentContainer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private View makeTab(String label, int idx) {
        boolean active = currentTab == idx;
        TextView tv = UiHelper.makeText(this, label, active ? Color.WHITE : cTextSecondary, 12, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(10), dp(8), dp(10));
        tv.setBackground(UiHelper.rippleRoundRectBorder(
                active ? cPrimary : cBgSurface,
                active ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 50), dp(12)));
        tv.setOnClickListener(v -> {
            currentTab = idx;
            refreshUI();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx < TAB_HISTORY) lp.setMarginEnd(dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void renderSendTab(LinearLayout body) {
        // Explicit pairing quick-prompt when not paired yet
        if (!isPaired()) {
            LinearLayout pairCard = makeCard();
            LinearLayout pTop = new LinearLayout(this);
            pTop.setOrientation(LinearLayout.HORIZONTAL);
            pTop.setGravity(Gravity.CENTER_VERTICAL);
            pTop.addView(UiHelper.makeIcon(this, R.drawable.ic_qr, cPrimary, 22));
            TextView pt = UiHelper.makeText(this, "  الاتصال أولًا (باركود QR أو باسورد)", cTextPrimary, 13, true);
            pTop.addView(pt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pairCard.addView(pTop);

            TextView pd = UiHelper.makeText(this,
                    "امسح باركود (QR) الظاهر في تبويب «استقبال» على الموبايل التاني للاتصال فورًا بدون كتابة، أو ادخل IP والباسورد يدويًا.",
                    cTextSecondary, 11, false);
            pd.setPadding(0, dp(4), 0, dp(10));
            pairCard.addView(pd);

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);

            LinearLayout scanBtn = new LinearLayout(this);
            scanBtn.setOrientation(LinearLayout.HORIZONTAL);
            scanBtn.setGravity(Gravity.CENTER);
            scanBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            scanBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(10)));
            scanBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_qr, Color.WHITE, 16));
            scanBtn.addView(UiHelper.makeText(this, " مسح الباركود", Color.WHITE, 12, true));
            scanBtn.setOnClickListener(v -> openQrScanner());
            btnRow.addView(scanBtn, weightLp(0, 4));

            TextView manualPair = UiHelper.makeText(this, "IP + باسورد", cBlue, 12, true);
            manualPair.setGravity(Gravity.CENTER);
            manualPair.setPadding(dp(12), dp(10), dp(12), dp(10));
            manualPair.setBackground(UiHelper.rippleRoundRect(cBlueSoft, UiHelper.withAlpha(cBlue, 50), dp(10)));
            manualPair.setOnClickListener(v -> promptManualIpPair());
            btnRow.addView(manualPair, weightLp(4, 0));

            pairCard.addView(btnRow);
            body.addView(pairCard, marginBottomLp(10));
        }

        // Nearby devices list
        LinearLayout peersCard = makeCard();
        LinearLayout peerHdr = new LinearLayout(this);
        peerHdr.setOrientation(LinearLayout.HORIZONTAL);
        peerHdr.setGravity(Gravity.CENTER_VERTICAL);
        peerHdr.addView(UiHelper.makeText(this, "الأجهزة القريبة على نفس الشبكة", cTextPrimary, 14, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView manualSend = UiHelper.makeText(this, "إدخال IP", cTextSecondary, 11, true);
        manualSend.setPadding(dp(8), dp(4), dp(8), dp(4));
        manualSend.setBackground(UiHelper.rippleRoundRect(cBgSurfaceAlt, UiHelper.withAlpha(cTextMuted, 40), dp(8)));
        manualSend.setOnClickListener(v -> promptManualIpPair());
        peerHdr.addView(manualSend);
        peersCard.addView(peerHdr);

        if (nearbyPeers.isEmpty()) {
            TextView waiting = UiHelper.makeText(this,
                    "جارٍ البحث تلقائيًا عن أجهزة قريبة...\nتأكد إن «نقل سريع» مفتوح على الموبايل التاني على نفس الـ Wi-Fi أو Hotspot.",
                    cTextMuted, 12, false);
            waiting.setPadding(0, dp(10), 0, dp(2));
            waiting.setLineSpacing(dp(3), 1f);
            peersCard.addView(waiting);
        } else {
            for (final PeerDevice peer : nearbyPeers) {
                boolean isThisPaired = isPaired() && peer.ip.equals(pairedPeerIp);
                LinearLayout pRow = new LinearLayout(this);
                pRow.setOrientation(LinearLayout.HORIZONTAL);
                pRow.setGravity(Gravity.CENTER_VERTICAL);
                pRow.setPadding(dp(10), dp(10), dp(10), dp(10));
                pRow.setBackground(UiHelper.roundRectBorder(
                        isThisPaired ? cPrimarySoft : cBgSurfaceAlt,
                        isThisPaired ? cPrimary : cBorder,
                        dp(isThisPaired ? 2 : 1), dp(12)));
                pRow.addView(UiHelper.makeIcon(this, R.drawable.ic_phone, isThisPaired ? cPrimary : cBlue, 24));

                LinearLayout pInfo = new LinearLayout(this);
                pInfo.setOrientation(LinearLayout.VERTICAL);
                pInfo.setPadding(dp(8), 0, dp(8), 0);
                pInfo.addView(UiHelper.makeText(this, peer.name, cTextPrimary, 13, true));
                pInfo.addView(UiHelper.makeText(this, isThisPaired ? (peer.ip + " • متصل ✓") : peer.ip, cTextMuted, 10, false));
                pRow.addView(pInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (isThisPaired) {
                    TextView sBtn = UiHelper.makePill(this, "إرسال", cPrimary, Color.WHITE, 11);
                    sBtn.setOnClickListener(v -> sendQueuedTo(peer.ip, peer.port, peer.name, pairedToken));
                    pRow.addView(sBtn);
                } else {
                    TextView cBtn = UiHelper.makePill(this, "اتصال برمز", cBlue, Color.WHITE, 11);
                    cBtn.setOnClickListener(v -> connectWithPin(peer.ip, peer.port, peer.name));
                    pRow.addView(cBtn);
                }

                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pLp.topMargin = dp(8);
                peersCard.addView(pRow, pLp);
            }
        }
        body.addView(peersCard, marginBottomLp(10));

        // Queued files card
        LinearLayout pickCard = makeCard();
        LinearLayout pHdr = new LinearLayout(this);
        pHdr.setOrientation(LinearLayout.HORIZONTAL);
        pHdr.setGravity(Gravity.CENTER_VERTICAL);
        int qCount;
        long qBytes;
        synchronized (queuedFiles) {
            qCount = queuedFiles.size();
            qBytes = sumBytes(queuedFiles);
        }
        pHdr.addView(UiHelper.makeText(this,
                qCount == 0 ? "الملفات المحددة للإرسال" : ("ملفات جاهزة: " + qCount + " • " + TransferFile.formatBytes(qBytes)),
                cTextPrimary, 14, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (qCount > 0) {
            TextView clr = UiHelper.makeText(this, "مسح الكل", cDanger, 12, true);
            clr.setPadding(dp(8), dp(4), dp(4), dp(4));
            clr.setOnClickListener(v -> {
                synchronized (queuedFiles) { queuedFiles.clear(); }
                refreshUI();
            });
            pHdr.addView(clr);
        }
        pickCard.addView(pHdr);

        LinearLayout pickBtn = new LinearLayout(this);
        pickBtn.setOrientation(LinearLayout.HORIZONTAL);
        pickBtn.setGravity(Gravity.CENTER);
        pickBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        pickBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        pickBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_add, Color.WHITE, 18));
        pickBtn.addView(UiHelper.makeText(this, qCount == 0 ? " اختيار ملفات (صور، فيديو، APK، PDF...)" : " إضافة ملفات أخرى", Color.WHITE, 12, true));
        pickBtn.setOnClickListener(v -> openFilePicker());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = dp(10);
        pickCard.addView(pickBtn, pbLp);

        if (qCount > 0) {
            List<TransferFile> snap;
            synchronized (queuedFiles) { snap = new ArrayList<>(queuedFiles); }
            int show = Math.min(snap.size(), 6);
            for (int i = 0; i < show; i++) {
                final TransferFile f = snap.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(8), dp(8));
                row.setBackground(UiHelper.roundRect(cBgSurfaceAlt, dp(10)));
                TextView nm = UiHelper.makeText(this, f.name, cTextPrimary, 12, true);
                nm.setSingleLine(true);
                nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(UiHelper.makeText(this, TransferFile.formatBytes(f.sizeBytes) + "  ", cTextMuted, 11, false));
                TextView rm = UiHelper.makeText(this, "✕", cDanger, 13, true);
                rm.setPadding(dp(6), dp(2), dp(6), dp(2));
                rm.setOnClickListener(v -> {
                    synchronized (queuedFiles) { queuedFiles.remove(f); }
                    refreshUI();
                });
                row.addView(rm);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = dp(6);
                pickCard.addView(row, rLp);
            }
            if (snap.size() > show) {
                TextView more = UiHelper.makeText(this, "... و" + (snap.size() - show) + " ملفات أخرى", cTextMuted, 11, false);
                more.setPadding(0, dp(6), 0, 0);
                pickCard.addView(more);
            }
        }
        body.addView(pickCard, marginBottomLp(10));

        body.addView(buildWebShareCard(), marginBottomLp(10));

        // Share QuickBeam APK card
        LinearLayout shareCard = makeTintedCard(cPrimarySoft, cPrimary);
        LinearLayout scRow = new LinearLayout(this);
        scRow.setOrientation(LinearLayout.HORIZONTAL);
        scRow.setGravity(Gravity.CENTER_VERTICAL);
        scRow.addView(UiHelper.makeIcon(this, R.drawable.ic_send, cPrimary, 22));
        LinearLayout scTxt = new LinearLayout(this);
        scTxt.setOrientation(LinearLayout.VERTICAL);
        scTxt.setPadding(dp(10), 0, dp(8), 0);
        scTxt.addView(UiHelper.makeText(this, "إرسال تطبيق «نقل سريع» نفسه", cPrimary, 13, true));
        scTxt.addView(UiHelper.makeText(this, "ابعته لموبايل تاني بالباركود أو البلوتوث أو واتساب", cTextSecondary, 11, false));
        scRow.addView(scTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        scRow.addView(UiHelper.makePill(this, "إرسال APK", cPrimary, Color.WHITE, 11));
        shareCard.addView(scRow);
        shareCard.setOnClickListener(v -> openShareSelfApkDialog());
        body.addView(shareCard, marginBottomLp(10));

        // Online GitHub in-app update card
        boolean hasUpd = availableUpdate != null;
        LinearLayout updCard = makeTintedCard(hasUpd ? cWarningSoft : cBlueSoft, hasUpd ? cWarning : cBlue);
        LinearLayout ucRow = new LinearLayout(this);
        ucRow.setOrientation(LinearLayout.HORIZONTAL);
        ucRow.setGravity(Gravity.CENTER_VERTICAL);
        ucRow.addView(UiHelper.makeIcon(this, R.drawable.ic_update, hasUpd ? cWarning : cBlue, 22));
        LinearLayout ucTxt = new LinearLayout(this);
        ucTxt.setOrientation(LinearLayout.VERTICAL);
        ucTxt.setPadding(dp(10), 0, dp(8), 0);
        String ucTitle = hasUpd
                ? ("تحديث جديد متاح: v" + availableUpdate.versionName)
                : (checkingUpdate ? "جارٍ البحث عن تحديثات..." : "تحديث التطبيق أونلاين");
        String ucSub = hasUpd
                ? "اضغط للتنزيل والتثبيت المباشر من داخل التطبيق"
                : ("الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this) + " • عبر GitHub");
        ucTxt.addView(UiHelper.makeText(this, ucTitle, hasUpd ? cWarning : cBlue, 13, true));
        ucTxt.addView(UiHelper.makeText(this, ucSub, cTextSecondary, 11, false));
        ucRow.addView(ucTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ucRow.addView(UiHelper.makePill(this,
                hasUpd ? "تحديث الآن" : "فحص",
                hasUpd ? cWarning : cBlue, Color.WHITE, 11));
        updCard.addView(ucRow);
        updCard.setOnClickListener(v -> {
            if (availableUpdate != null) {
                showUpdateAvailableDialog(availableUpdate);
            } else {
                checkForAppUpdate(true);
            }
        });
        body.addView(updCard);
    }

    private void renderReceiveTab(LinearLayout body) {
        String ip = NetworkUtils.getLocalIp();
        LinearLayout card = makeCard();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));

        TextView pinLbl = UiHelper.makeText(this, "امسح الباركود أو أدخل الباسورد للاتصال بهذا الجهاز", cTextSecondary, 12, true);
        pinLbl.setGravity(Gravity.CENTER);
        card.addView(pinLbl);

        // Live scannable QR code encoding IP + port + password + deviceName
        if (ip != null) {
            String payload = QrHelper.buildPairingPayload(ip, tcpPort, pairingPin, deviceName);
            android.graphics.Bitmap qr = QrHelper.generateQrBitmap(payload, dp(200));
            if (qr != null) {
                LinearLayout qrWrap = new LinearLayout(this);
                qrWrap.setGravity(Gravity.CENTER);
                qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
                qrWrap.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(16)));
                ImageView qrIv = new ImageView(this);
                qrIv.setImageBitmap(qr);
                qrWrap.addView(qrIv, new LinearLayout.LayoutParams(dp(190), dp(190)));
                LinearLayout.LayoutParams qwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qwLp.topMargin = dp(10);
                card.addView(qrWrap, qwLp);
            }
        }

        // Password / PIN display with show/hide toggle
        String displayed = showPassword ? pairingPin : pairingPin.replaceAll(".", "•");
        LinearLayout pwRow = new LinearLayout(this);
        pwRow.setOrientation(LinearLayout.HORIZONTAL);
        pwRow.setGravity(Gravity.CENTER);
        pwRow.setPadding(dp(18), dp(10), dp(14), dp(10));
        pwRow.setBackground(UiHelper.roundRectBorder(cPrimarySoft, cPrimary, dp(2), dp(14)));
        pwRow.addView(UiHelper.makeIcon(this, R.drawable.ic_lock, cPrimary, 18));
        TextView pwTv = UiHelper.makeText(this, "  " + displayed + "  ", cPrimary, 26, true);
        pwRow.addView(pwTv);
        TextView eyeBtn = UiHelper.makeText(this, showPassword ? "إخفاء" : "إظهار", cBlue, 11, true);
        eyeBtn.setPadding(dp(8), dp(4), dp(6), dp(4));
        eyeBtn.setOnClickListener(v -> { showPassword = !showPassword; refreshUI(); });
        pwRow.addView(eyeBtn);

        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwLp.topMargin = dp(12);
        card.addView(pwRow, pwLp);

        // Change password + random PIN buttons
        LinearLayout pwBtns = new LinearLayout(this);
        pwBtns.setOrientation(LinearLayout.HORIZONTAL);
        pwBtns.setPadding(0, dp(10), 0, 0);

        TextView changePwBtn = UiHelper.makeText(this, "تغيير الباسورد", Color.WHITE, 12, true);
        changePwBtn.setGravity(Gravity.CENTER);
        changePwBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        changePwBtn.setBackground(UiHelper.rippleRoundRect(cBlue, UiHelper.withAlpha(Color.WHITE, 60), dp(10)));
        changePwBtn.setOnClickListener(v -> promptChangePassword());
        pwBtns.addView(changePwBtn, weightLp(0, 4));

        TextView randBtn = UiHelper.makeText(this, "رمز عشوائي جديد", cPrimary, 12, true);
        randBtn.setGravity(Gravity.CENTER);
        randBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        randBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 50), dp(10)));
        randBtn.setOnClickListener(v -> {
            fixedPassword = false;
            prefs.edit().putBoolean(KEY_FIXED_PW, false).apply();
            regeneratePin();
            refreshUI();
            Toast.makeText(this, "تم توليد رمز عشوائي جديد", Toast.LENGTH_SHORT).show();
        });
        pwBtns.addView(randBtn, weightLp(4, 0));
        card.addView(pwBtns, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Fixed password toggle
        TextView fixedBtn = UiHelper.makeText(this,
                fixedPassword ? "✓ تثبيت الباسورد دائمًا: مفعّل (لا يتغير بعد الإقران)" : "تثبيت الباسورد دائمًا: موقّف (يتغير تلقائيًا)",
                fixedPassword ? cPrimary : cTextSecondary, 11, true);
        fixedBtn.setGravity(Gravity.CENTER);
        fixedBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        fixedBtn.setBackground(UiHelper.rippleRoundRectBorder(
                fixedPassword ? cPrimarySoft : cBgSurfaceAlt,
                fixedPassword ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 40), dp(10)));
        fixedBtn.setOnClickListener(v -> {
            fixedPassword = !fixedPassword;
            prefs.edit().putBoolean(KEY_FIXED_PW, fixedPassword)
                    .putString(KEY_CUSTOM_PW, pairingPin).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fxLp.topMargin = dp(8);
        card.addView(fixedBtn, fxLp);

        TextView dn = UiHelper.makeText(this, "اسم جهازك: " + deviceName, cTextSecondary, 12, false);
        dn.setPadding(0, dp(8), 0, 0);
        card.addView(dn);

        if (ip != null) {
            TextView ipBox = UiHelper.makePill(this, "IP: " + ip + " • منفذ " + tcpPort + " (اضغط للنسخ)", cBgSurfaceAlt, cBlue, 11);
            LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ipLp.topMargin = dp(8);
            ipBox.setOnClickListener(v -> copyText("IP", ip));
            card.addView(ipBox, ipLp);
        }

        TextView autoBtn = UiHelper.makeText(this,
                autoAccept ? "✓ القبول التلقائي لغير المقترنين: مفعّل" : "القبول التلقائي لغير المقترنين: موقّف",
                autoAccept ? Color.WHITE : cTextSecondary, 11, true);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        autoBtn.setBackground(UiHelper.rippleRoundRect(
                autoAccept ? cPrimary : cBgSurfaceAlt, UiHelper.withAlpha(cPrimary, 50), dp(10)));
        autoBtn.setOnClickListener(v -> {
            autoAccept = !autoAccept;
            prefs.edit().putBoolean(KEY_AUTO_ACCEPT, autoAccept).apply();
            refreshUI();
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(10);
        card.addView(autoBtn, aLp);

        body.addView(card, marginBottomLp(10));

        body.addView(buildWebShareCard(), marginBottomLp(10));

        LinearLayout tip = makeTintedCard(cPrimarySoft, cPrimary);
        tip.addView(UiHelper.makeText(this, "لأقصى سرعة بدون راوتر (50+ MB/s)", cPrimary, 12, true));
        TextView tt = UiHelper.makeText(this,
                "افتح Hotspot على موبايل (يفضل 5GHz) ووصّل التاني عليها، ثم امسح الباركود أو أدخل الباسورد لتثبيت الاتصال فورًا.",
                cTextPrimary, 11, false);
        tt.setLineSpacing(dp(3), 1f);
        tt.setPadding(0, dp(4), 0, 0);
        tip.addView(tt);
        body.addView(tip);
    }

    private View buildWebShareCard() {
        LinearLayout webCard = makeCard();
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.addView(UiHelper.makeIcon(this, R.drawable.ic_globe, cBlue, 22));
        hdr.addView(UiHelper.makeText(this, "  مشاركة بالمتصفح (آيفون / كمبيوتر بدون تطبيق)", cTextPrimary, 13, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        webCard.addView(hdr);

        boolean running = webServer != null && webServer.isRunning();
        String ip = NetworkUtils.getLocalIp();
        if (running && ip != null) {
            final String url = "http://" + ip + ":" + webServer.getPort();
            TextView desc = UiHelper.makeText(this, "افتح الرابط ده في متصفح الجهاز التاني للتحميل أو الرفع:", cTextSecondary, 12, false);
            desc.setPadding(0, dp(8), 0, dp(6));
            webCard.addView(desc);

            LinearLayout urlRow = new LinearLayout(this);
            urlRow.setOrientation(LinearLayout.HORIZONTAL);
            urlRow.setGravity(Gravity.CENTER_VERTICAL);
            urlRow.setPadding(dp(12), dp(8), dp(8), dp(8));
            urlRow.setBackground(UiHelper.roundRectBorder(cBlueSoft, cBlue, dp(1), dp(10)));
            TextView uTv = UiHelper.makeText(this, url, cBlue, 14, true);
            uTv.setTextIsSelectable(true);
            urlRow.addView(uTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            urlRow.addView(UiHelper.makeIconButton(this, R.drawable.ic_copy, cBlue, Color.TRANSPARENT, 34, v -> copyText("URL", url)));
            webCard.addView(urlRow);

            android.graphics.Bitmap webQr = QrHelper.generateQrBitmap(url, dp(160));
            if (webQr != null) {
                LinearLayout qrBox = new LinearLayout(this);
                qrBox.setGravity(Gravity.CENTER);
                qrBox.setPadding(dp(8), dp(8), dp(8), dp(8));
                qrBox.setBackground(UiHelper.roundRectBorder(Color.WHITE, cBorder, dp(1), dp(12)));
                ImageView qiv = new ImageView(this);
                qiv.setImageBitmap(webQr);
                qrBox.addView(qiv, new LinearLayout.LayoutParams(dp(146), dp(146)));
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qlp.gravity = Gravity.CENTER_HORIZONTAL;
                qlp.topMargin = dp(10);
                webCard.addView(qrBox, qlp);
            }
        } else {
            TextView desc = UiHelper.makeText(this, "شغّل سيرفر محلي مؤقت عشان أي جهاز يتبادل معاك الملفات من المتصفح فورًا.", cTextMuted, 11, false);
            desc.setPadding(0, dp(6), 0, dp(2));
            webCard.addView(desc);
        }

        TextView toggle = UiHelper.makeText(this, running ? "إيقاف سيرفر المتصفح" : "تشغيل سيرفر المتصفح الآن", Color.WHITE, 12, true);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(14), dp(10), dp(14), dp(10));
        toggle.setBackground(UiHelper.rippleRoundRect(running ? cDanger : cBlue, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        toggle.setOnClickListener(v -> {
            if (running) {
                webServer.stop();
            } else {
                if (NetworkUtils.getLocalIp() == null) {
                    Toast.makeText(this, "وصّل Wi-Fi أو افتح Hotspot الأول", Toast.LENGTH_SHORT).show();
                } else if (!webServer.start()) {
                    Toast.makeText(this, "تعذر تشغيل سيرفر المتصفح", Toast.LENGTH_SHORT).show();
                }
            }
            refreshUI();
        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(10);
        webCard.addView(toggle, tLp);
        return webCard;
    }

    private void renderHistoryTab(LinearLayout body) {
        List<HistoryStore.Record> list = historyStore.getAll();
        if (list.isEmpty()) {
            LinearLayout empty = makeCard();
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(dp(20), dp(30), dp(20), dp(30));
            empty.addView(UiHelper.makeIcon(this, R.drawable.ic_history, cTextMuted, 36));
            TextView et = UiHelper.makeText(this, "لا يوجد سجل نقل بعد", cTextPrimary, 15, true);
            et.setPadding(0, dp(8), 0, 0);
            empty.addView(et);
            body.addView(empty);
            return;
        }

        TextView clear = UiHelper.makeText(this, "مسح السجل", cDanger, 12, true);
        clear.setGravity(Gravity.END);
        clear.setPadding(dp(6), dp(2), dp(6), dp(8));
        clear.setOnClickListener(v -> { historyStore.clear(); refreshUI(); });
        body.addView(clear);

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (final HistoryStore.Record r : list) {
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
            if (r.verified) top.addView(UiHelper.makeText(this, "✓", cPrimary, 13, true));
            row.addView(top);

            TextView meta = UiHelper.makeText(this,
                    TransferFile.formatBytes(r.sizeBytes) + " • " + r.peerName + " • " + sdf.format(new Date(r.timestampMs)),
                    cTextMuted, 11, false);
            meta.setPadding(0, dp(4), 0, 0);
            row.addView(meta);

            if (!r.outgoing && !r.uriString.isEmpty()) {
                row.setOnClickListener(v -> {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(Uri.parse(r.uriString), r.mimeType);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(i);
                    } catch (Exception e) {
                        Toast.makeText(this, "الملف محفوظ في Downloads/QuickBeam", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            body.addView(row, marginBottomLp(8));
        }
    }

    // ==================== DIALOGS & INTENTS ====================

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK_FILES);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح منتقي الملفات", Toast.LENGTH_SHORT).show();
        }
    }

    private void openQrScanner() {
        Intent intent = new Intent(this, QrScannerActivity.class);
        startActivityForResult(intent, REQ_SCAN_QR);
    }

    private void openShareSelfApkDialog() {
        final String apkPath = getApplicationInfo().sourceDir;
        long apkSize = 0L;
        if (apkPath != null) {
            java.io.File f = new java.io.File(apkPath);
            if (f.exists()) apkSize = f.length();
        }
        String[] options = new String[]{
                "📲 باركود QR للتحميل المباشر (بدون إنترنت)",
                "📤 مشاركة عبر تطبيق آخر (بلوتوث / واتساب / تيليجرام / Quick Share)",
                "➕ إضافة التطبيق لقائمة الإرسال (لإرساله لجهاز مقترن)",
                "💾 حفظ نسخة APK في Downloads/QuickBeam"
        };
        new AlertDialog.Builder(this)
                .setTitle("إرسال تطبيق «نقل سريع» (" + TransferFile.formatBytes(apkSize) + ")")
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        showSelfApkQrDialog();
                    } else if (which == 1) {
                        shareSelfApkViaSystem();
                    } else if (which == 2) {
                        addSelfApkToQueue();
                    } else if (which == 3) {
                        saveSelfApkCopy();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void showSelfApkQrDialog() {
        String ip = NetworkUtils.getLocalIp();
        if (ip == null) {
            Toast.makeText(this, "شغّل Wi-Fi أو افتح Hotspot الأول عشان الموبايل التاني يقدر يحمّله", Toast.LENGTH_LONG).show();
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

        TextView hint = UiHelper.makeText(this,
                "خلّي الموبايل التاني يصوّر الباركود بكاميرته العادية (على نفس الـ Wi-Fi / Hotspot) وهيحمّل التطبيق فورًا:",
                cTextSecondary, 12, false);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint);

        android.graphics.Bitmap qr = QrHelper.generateQrBitmap(apkUrl, dp(220));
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

        TextView urlTv = UiHelper.makePill(this, apkUrl, cBlueSoft, cBlue, 11);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = dp(10);
        box.addView(urlTv, uLp);

        refreshUI();
        new AlertDialog.Builder(this)
                .setTitle("تحميل «نقل سريع» بالباركود")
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
            startActivity(Intent.createChooser(send, "إرسال تطبيق «نقل سريع» عبر..."));
        } catch (Exception e) {
            Toast.makeText(this, "تعذر فتح مشاركة النظام: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void addSelfApkToQueue() {
        String src = getApplicationInfo().sourceDir;
        if (src == null || src.isEmpty()) {
            Toast.makeText(this, "تعذر الوصول لملف التطبيق", Toast.LENGTH_SHORT).show();
            return;
        }
        java.io.File f = new java.io.File(src);
        if (!f.exists()) return;
        Uri uri = SelfApkProvider.selfApkUri();
        synchronized (queuedFiles) {
            boolean exists = false;
            for (TransferFile tf : queuedFiles) {
                if (uri.equals(tf.uri)) { exists = true; break; }
            }
            if (!exists) {
                queuedFiles.add(new TransferFile(uri, SelfApkProvider.selfApkFileName(), f.length(), SelfApkProvider.APK_MIME));
            }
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
                if (src == null || src.isEmpty()) throw new IOException("ملف التطبيق غير متاح");
                target = StorageHelper.openDownloadSink(MainActivity.this, SelfApkProvider.selfApkFileName(), SelfApkProvider.APK_MIME);
                try (InputStream is = new java.io.FileInputStream(src)) {
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        target.stream.write(buf, 0, n);
                    }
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
                    done ? ("تم حفظ نسخة في: " + path) : "تعذر حفظ نسخة APK",
                    Toast.LENGTH_LONG).show());
        });
    }

    private void promptChangePassword() {
        final EditText input = new EditText(this);
        input.setHint("باسورد أو رمز جديد (4 إلى 12 حرف/رقم)");
        input.setText(pairingPin);
        input.setSelection(pairingPin.length());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        input.setGravity(Gravity.CENTER);
        input.setPadding(dp(18), dp(14), dp(18), dp(14));

        new AlertDialog.Builder(this)
                .setTitle("تغيير الباسورد / رمز الإقران")
                .setMessage("اكتب أي باسورد أو رقم من 4 إلى 12 حرف/رقم (سيتم تثبيته وتحديث الباركود تلقائيًا):")
                .setView(input)
                .setPositiveButton("حفظ وتثبيت", (d, w) -> {
                    String np = input.getText().toString().trim();
                    if (np.length() < 4) {
                        Toast.makeText(this, "الباسورد لازم يكون 4 حروف أو أرقام على الأقل", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    pairingPin = np;
                    fixedPassword = true;
                    prefs.edit().putBoolean(KEY_FIXED_PW, true)
                            .putString(KEY_CUSTOM_PW, np).apply();
                    refreshUI();
                    Toast.makeText(this, "تم تغيير الباسورد وتحديث الباركود ✓", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) uris.add(cd.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            addUrisToQueue(uris);
            refreshUI();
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
                boolean dup = false;
                for (TransferFile existing : queuedFiles) {
                    if (existing.uri.equals(u)) { dup = true; break; }
                }
                if (!dup) queuedFiles.add(StorageHelper.resolveUri(this, u));
            }
        }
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
                .setMessage("ادخل البيانات الظاهرة في تبويب «استقبال» على الموبايل التاني:")
                .setView(form)
                .setPositiveButton("اتصال وإقران", (d, w) -> {
                    String ip = ipInput.getText().toString().trim();
                    String pin = pinInput.getText().toString().trim();
                    if (!NetworkUtils.isValidIpv4(ip)) {
                        Toast.makeText(this, "عنوان IP غير صالح", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (pin.length() < 4) {
                        Toast.makeText(this, "الباسورد لازم يكون 4 حروف أو أرقام على الأقل", Toast.LENGTH_SHORT).show();
                        return;
                    }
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
            Toast.makeText(this, "تم النسخ: " + text, Toast.LENGTH_SHORT).show();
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

    // ==================== IN-APP UPDATER ====================

    private void checkForAppUpdate(final boolean userInitiated) {
        if (checkingUpdate) {
            if (userInitiated) {
                Toast.makeText(this, "جارٍ فحص التحديثات بالفعل...", Toast.LENGTH_SHORT).show();
            }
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
                if (isFinishing() || isDestroyed()) return;
                refreshUI();
                showUpdateAvailableDialog(info);
            }

            @Override
            public void onUpToDate() {
                checkingUpdate = false;
                availableUpdate = null;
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
        String sizeStr = info.assetSizeBytes > 0 ? TransferFile.formatBytes(info.assetSizeBytes) : "غير معروف";
        String msg = "الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this)
                + "\nالإصدار الجديد: v" + info.versionName
                + "\nالحجم: " + sizeStr
                + "\n\nأبرز التغييرات:\n" + info.releaseNotes;

        new AlertDialog.Builder(this)
                .setTitle(info.releaseTitle != null && !info.releaseTitle.isEmpty()
                        ? info.releaseTitle
                        : ("تحديث جديد v" + info.versionName))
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
                .setTitle("تنزيل تحديث QuickBeam v" + info.versionName)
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
            public void onReadyToInstall(java.io.File apkFile) {
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, "تم تنزيل التحديث ✓ جارٍ فتح المثبّت...", Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ==================== SMALL HELPERS ====================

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
        ll.setPadding(dp(14), dp(14), dp(14), dp(14));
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
