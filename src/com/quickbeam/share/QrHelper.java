package com.quickbeam.share;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/**
 * Real QR Code & barcode generation/decoding powered by ZXing Core 3.4.1.
 * All encoding/decoding happens 100% offline on-device.
 */
public final class QrHelper {

    public static final String PAYLOAD_PREFIX = "QB2|";

    public static final class PairingInfo {
        public final String ip;
        public final int port;
        public final String password;
        public final String deviceName;

        public PairingInfo(String ip, int port, String password, String deviceName) {
            this.ip = ip;
            this.port = port;
            this.password = password;
            this.deviceName = deviceName;
        }
    }

    private QrHelper() {}

    public static String buildPairingPayload(String ip, int port, String password, String deviceName) {
        String encPw = urlEnc(password != null ? password : "");
        String encName = urlEnc(deviceName != null ? deviceName : "QuickBeam");
        return PAYLOAD_PREFIX + ip + "|" + port + "|" + encPw + "|" + encName;
    }

    public static PairingInfo parsePairingPayload(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (!s.startsWith(PAYLOAD_PREFIX)) return null;
        String[] parts = s.substring(PAYLOAD_PREFIX.length()).split("\\|", -1);
        if (parts.length < 3) return null;
        String ip = parts[0].trim();
        if (!NetworkUtils.isValidIpv4(ip)) return null;
        int port;
        try {
            port = Integer.parseInt(parts[1].trim());
            if (port <= 0 || port > 65535) return null;
        } catch (NumberFormatException e) {
            return null;
        }
        String pw = urlDec(parts[2]);
        String name = parts.length >= 4 ? urlDec(parts[3]) : ip;
        if (name.isEmpty()) name = ip;
        return new PairingInfo(ip, port, pw, name);
    }

    public static BitMatrix encodeMatrix(String text, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 2);
        return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
    }

    public static Bitmap generateQrBitmap(String text, int sizePx) {
        try {
            BitMatrix m = encodeMatrix(text, sizePx);
            int w = m.getWidth();
            int h = m.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int offset = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[offset + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    public static String decodeFromRgb(int[] argbPixels, int width, int height) {
        if (argbPixels == null || width <= 0 || height <= 0) return null;
        MultiFormatReader reader = makeReader();
        try {
            RGBLuminanceSource src = new RGBLuminanceSource(width, height, argbPixels);
            Result res = reader.decode(new BinaryBitmap(new HybridBinarizer(src)));
            return res != null ? res.getText() : null;
        } catch (NotFoundException ignored) {
            return null;
        } finally {
            reader.reset();
        }
    }

    public static String decodeFromBitmap(Bitmap bmp) {
        if (bmp == null) return null;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
        return decodeFromRgb(pixels, w, h);
    }

    /**
     * Decodes a QR/barcode from an NV21 camera preview frame.
     * Supports both native sensor orientation and 90-degree rotated center crop
     * so portrait scanning works reliably on Android phones.
     */
    public static String decodeFromNv21(byte[] nv21, int width, int height) {
        if (nv21 == null || width <= 0 || height <= 0) return null;
        MultiFormatReader reader = makeReader();

        // 1. Direct frame decode
        try {
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(
                    nv21, width, height, 0, 0, width, height, false);
            Result r = reader.decode(new BinaryBitmap(new HybridBinarizer(src)));
            if (r != null && r.getText() != null) return r.getText();
        } catch (Exception ignored) {
        } finally {
            reader.reset();
        }

        // 2. Rotated 90° clockwise luminance plane (handles portrait handheld phones)
        try {
            int ySize = width * height;
            if (nv21.length < ySize) return null;
            byte[] rotated = new byte[ySize];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    rotated[x * height + (height - 1 - y)] = nv21[y * width + x];
                }
            }
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(
                    rotated, height, width, 0, 0, height, width, false);
            Result r = reader.decode(new BinaryBitmap(new HybridBinarizer(src)));
            if (r != null && r.getText() != null) return r.getText();
        } catch (Exception ignored) {
        } finally {
            reader.reset();
        }
        return null;
    }

    private static MultiFormatReader makeReader() {
        MultiFormatReader reader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Arrays.asList(
                BarcodeFormat.QR_CODE,
                BarcodeFormat.CODE_128,
                BarcodeFormat.CODE_39,
                BarcodeFormat.EAN_13,
                BarcodeFormat.EAN_8,
                BarcodeFormat.UPC_A,
                BarcodeFormat.DATA_MATRIX
        ));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);
        return reader;
    }

    private static String urlEnc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String urlDec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }
}
