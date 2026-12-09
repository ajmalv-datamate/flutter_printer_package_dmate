package com.dmate.printer_package;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Printer integration for Urovo / i9200 handheld POS terminals using
 * android.device.PrinterManager via reflection so no compile-time JAR is required.
 */
public class UrovoI9200PrinterIntegration {

    private static final String TAG = "UrovoI9200Printer";
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onSuccess();
        void onFailure(String errorCode, String message);
    }

    public void printBitmap(Activity activity, Bitmap bitmap, Callback callback) {
        executor.submit(() -> {
            Object printerManager = null;
            Class<?> pmClass = null;
            try {
                pmClass = Class.forName("android.device.PrinterManager");
                printerManager = pmClass.getDeclaredConstructor().newInstance();

                Method openMethod = pmClass.getMethod("open");
                Object openRes = openMethod.invoke(printerManager);
                if (openRes instanceof Integer && ((Integer) openRes) != 0) {
                    postFailure(callback, "UROVO_OPEN_ERROR", "Failed to open i9200 printer (code " + openRes + ")");
                    return;
                }

                // Check paper / printer status if available
                try {
                    Method statusMethod = pmClass.getMethod("getStatus");
                    Object statusObj = statusMethod.invoke(printerManager);
                    if (statusObj instanceof Integer) {
                        int status = (Integer) statusObj;
                        if (status == -1) {
                            postFailure(callback, "NO_PAPER", "i9200 printer is out of paper");
                            return;
                        } else if (status == -2) {
                            postFailure(callback, "OVERHEAT", "i9200 printer head overheated");
                            return;
                        }
                    }
                } catch (NoSuchMethodException ignored) {
                }

                // Set maximum print darkness/gray level for crisp thermal output
                try {
                    Method setGrayLevel = pmClass.getMethod("setGrayLevel", int.class);
                    setGrayLevel.invoke(printerManager, 4);
                } catch (NoSuchMethodException ignored) {
                }

                Bitmap crispBitmap = toHighContrastMonochrome(bitmap, 200);
                int width = crispBitmap.getWidth();
                int height = crispBitmap.getHeight() + 40;

                Method setupPage = pmClass.getMethod("setupPage", int.class, int.class);
                setupPage.invoke(printerManager, width, height);

                Method drawBitmap = pmClass.getMethod("drawBitmap", Bitmap.class, int.class, int.class);
                drawBitmap.invoke(printerManager, crispBitmap, 0, 0);

                Method printPage = pmClass.getMethod("printPage", int.class);
                Object printRes = printPage.invoke(printerManager, 0);
                if (printRes instanceof Integer && ((Integer) printRes) != 0) {
                    postFailure(callback, "UROVO_PRINT_ERROR", "i9200 printPage failed (code " + printRes + ")");
                    return;
                }

                // Feed a small amount of paper so receipt clears the cutter
                try {
                    Method paperFeed = pmClass.getMethod("paperFeed", int.class);
                    paperFeed.invoke(printerManager, 16);
                } catch (NoSuchMethodException ignored) {
                }

                mainHandler.post(callback::onSuccess);
            } catch (ClassNotFoundException e) {
                Log.e(TAG, "Urovo PrinterManager not found on this device", e);
                postFailure(callback, "UROVO_NOT_FOUND", "Urovo i9200 PrinterManager service not found on this device.");
            } catch (Exception e) {
                Log.e(TAG, "Urovo i9200 print error", e);
                String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                postFailure(callback, "UROVO_PRINT_ERROR", "i9200 print error: " + msg);
            } finally {
                if (printerManager != null && pmClass != null) {
                    try {
                        Method closeMethod = pmClass.getMethod("close");
                        closeMethod.invoke(printerManager);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void postFailure(Callback callback, String code, String message) {
        mainHandler.post(() -> callback.onFailure(code, message));
    }

    /**
     * Converts anti-aliased / gray pixels below [threshold] into pure black so
     * thermal printing produces bold, crisp strokes without faint/dotted edges.
     */
    private Bitmap toHighContrastMonochrome(Bitmap src, int threshold) {
        int width = src.getWidth();
        int height = src.getHeight();
        int[] pixels = new int[width * height];
        src.getPixels(pixels, 0, width, 0, 0, width, height);

        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            int lum = (r * 299 + g * 587 + b * 114) / 1000;
            pixels[i] = (lum < threshold) ? Color.BLACK : Color.WHITE;
        }

        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        out.setPixels(pixels, 0, width, 0, 0, width, height);
        return out;
    }
}
