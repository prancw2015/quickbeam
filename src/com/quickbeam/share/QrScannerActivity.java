package com.quickbeam.share;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-screen live camera QR / barcode scanner using ZXing Core 3.4.1.
 * Also supports toggling the camera flash and picking a QR screenshot from gallery.
 */
@SuppressWarnings("deprecation")
public class QrScannerActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {

    public static final String EXTRA_RESULT = "qr_result";
    private static final int REQ_CAMERA = 401;
    private static final int REQ_PICK_IMAGE = 402;

    private SurfaceView surfaceView;
    private Camera camera;
    private boolean flashOn = false;
    private boolean resultDelivered = false;
    private final AtomicBoolean decoding = new AtomicBoolean(false);
    private long lastDecodeMs = 0L;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnClickListener(v -> triggerAutoFocus());
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Center framing square
        View frameBox = new View(this);
        frameBox.setBackground(UiHelper.roundRectBorder(Color.TRANSPARENT, Color.parseColor("#10B981"), UiHelper.dp(this, 3), UiHelper.dp(this, 18)));
        FrameLayout.LayoutParams fbLp = new FrameLayout.LayoutParams(UiHelper.dp(this, 240), UiHelper.dp(this, 240), Gravity.CENTER);
        root.addView(frameBox, fbLp);

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(UiHelper.dp(this, 16), UiHelper.dp(this, 24), UiHelper.dp(this, 16), UiHelper.dp(this, 12));
        top.setBackgroundColor(UiHelper.withAlpha(Color.BLACK, 140));

        TextView title = UiHelper.makeText(this, "مسح الباركود / QR Code", Color.WHITE, 16, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = UiHelper.makePill(this, "إغلاق ✕", Color.parseColor("#334155"), Color.WHITE, 12);
        close.setOnClickListener(v -> finish());
        top.addView(close);

        root.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom controls
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        bottom.setPadding(UiHelper.dp(this, 16), UiHelper.dp(this, 14), UiHelper.dp(this, 16), UiHelper.dp(this, 28));
        bottom.setBackgroundColor(UiHelper.withAlpha(Color.BLACK, 150));

        TextView hint = UiHelper.makeText(this, "وجّه الكاميرا نحو باركود (QR) على الموبايل التاني أو اضغط لتركيز العدسة", Color.parseColor("#E2E8F0"), 12, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, 0, 0, UiHelper.dp(this, 12));
        bottom.addView(hint);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);

        final TextView flashBtn = UiHelper.makePill(this, "الفلاش: إيقاف", Color.parseColor("#1E293B"), Color.WHITE, 12);
        flashBtn.setPadding(UiHelper.dp(this, 16), UiHelper.dp(this, 10), UiHelper.dp(this, 16), UiHelper.dp(this, 10));
        flashBtn.setOnClickListener(v -> {
            toggleFlash();
            flashBtn.setText(flashOn ? "الفلاش: تشغيل" : "الفلاش: إيقاف");
            flashBtn.setBackground(UiHelper.roundRect(flashOn ? Color.parseColor("#D97706") : Color.parseColor("#1E293B"), UiHelper.dp(this, 99)));
        });
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flLp.setMarginEnd(UiHelper.dp(this, 10));
        btnRow.addView(flashBtn, flLp);

        TextView galleryBtn = UiHelper.makePill(this, "من المعرض", Color.parseColor("#059669"), Color.WHITE, 12);
        galleryBtn.setPadding(UiHelper.dp(this, 16), UiHelper.dp(this, 10), UiHelper.dp(this, 16), UiHelper.dp(this, 10));
        galleryBtn.setOnClickListener(v -> pickQrImage());
        btnRow.addView(galleryBtn);

        bottom.addView(btnRow);
        root.addView(bottom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera(surfaceView.getHolder());
            } else {
                Toast.makeText(this, "محتاج صلاحية الكاميرا لمسح الباركود (تقدر تختار صورة من المعرض)", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera(holder);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera(holder);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        stopCamera();
    }

    private void startCamera(SurfaceHolder holder) {
        stopCamera();
        try {
            camera = Camera.open();
            if (camera == null) {
                Toast.makeText(this, "تعذر فتح الكاميرا", Toast.LENGTH_SHORT).show();
                return;
            }
            Camera.Parameters params = camera.getParameters();
            params.setPreviewFormat(ImageFormat.NV21);

            List<String> focusModes = params.getSupportedFocusModes();
            if (focusModes != null) {
                if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                } else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                }
            }

            // Pick a crisp ~720p preview size for fast, accurate QR decoding
            List<Camera.Size> sizes = params.getSupportedPreviewSizes();
            if (sizes != null && !sizes.isEmpty()) {
                Camera.Size best = sizes.get(0);
                int bestDiff = Integer.MAX_VALUE;
                for (Camera.Size s : sizes) {
                    int diff = Math.abs(s.width - 1280) + Math.abs(s.height - 720);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        best = s;
                    }
                }
                params.setPreviewSize(best.width, best.height);
            }

            camera.setParameters(params);
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(holder);
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            Toast.makeText(this, "تعذر تشغيل الكاميرا: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void stopCamera() {
        if (camera != null) {
            try { camera.setPreviewCallback(null); } catch (Exception ignored) {}
            try { camera.stopPreview(); } catch (Exception ignored) {}
            try { camera.release(); } catch (Exception ignored) {}
            camera = null;
        }
    }

    private void triggerAutoFocus() {
        if (camera != null) {
            try { camera.autoFocus((ok, c) -> {}); } catch (Exception ignored) {}
        }
    }

    private void toggleFlash() {
        if (camera == null) return;
        try {
            Camera.Parameters p = camera.getParameters();
            List<String> modes = p.getSupportedFlashModes();
            if (modes != null && modes.contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                flashOn = !flashOn;
                p.setFlashMode(flashOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
                camera.setParameters(p);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, Camera cam) {
        if (resultDelivered || data == null) return;
        long now = System.currentTimeMillis();
        if (now - lastDecodeMs < 180L || !decoding.compareAndSet(false, true)) return;
        lastDecodeMs = now;

        final Camera.Size size;
        try { size = cam.getParameters().getPreviewSize(); }
        catch (Exception e) { decoding.set(false); return; }

        final byte[] copy = data.clone();
        new Thread(() -> {
            try {
                final String text = QrHelper.decodeFromNv21(copy, size.width, size.height);
                if (text != null && !text.isEmpty() && !resultDelivered) {
                    mainHandler.post(() -> returnResult(text));
                }
            } finally {
                decoding.set(false);
            }
        }).start();
    }

    private void pickQrImage() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        try { startActivityForResult(i, REQ_PICK_IMAGE); } catch (Exception ignored) {}
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            new Thread(() -> {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
                    final String text = QrHelper.decodeFromBitmap(bmp);
                    if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                    mainHandler.post(() -> {
                        if (text != null && !text.isEmpty()) {
                            returnResult(text);
                        } else {
                            Toast.makeText(this, "لم يتم العثور على باركود في الصورة", Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> Toast.makeText(this, "تعذر قراءة الصورة", Toast.LENGTH_SHORT).show());
                }
            }).start();
        }
    }

    private void returnResult(String text) {
        if (resultDelivered) return;
        resultDelivered = true;
        stopCamera();
        Intent out = new Intent();
        out.putExtra(EXTRA_RESULT, text);
        setResult(RESULT_OK, out);
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopCamera();
    }
}
