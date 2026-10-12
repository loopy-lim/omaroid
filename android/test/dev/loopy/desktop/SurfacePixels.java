package dev.loopy.desktop;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

/** Reads the displayed Surface, sampling text area above the blinking cursor row. */
final class SurfacePixels {
    private static int noDataRetries;
    static int noDataRetries() { return noDataRetries; }
    static int pixel(DesktopSurface view, int x, int y) throws Exception {
        Bitmap bitmap = copy(view);
        try { return bitmap.getPixel(x, y); }
        finally { bitmap.recycle(); }
    }
    static void awaitDesktopInk(DesktopSurface view) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 25000;
        int lastInk = 0;
        do {
            lastInk = desktopInkSamples(view);
            if (lastInk > 100) return;
            android.os.SystemClock.sleep(100);
        } while (android.os.SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("desktop menu did not reach Surface before keyboard input: ink=" + lastInk
            + " frames=" + NativeBridge.frameCount() + " size=" + view.getWidth() + "x" + view.getHeight()
            + "; " + NativeBridge.diagnostics());
    }
    static int desktopInkSamples(DesktopSurface view) throws Exception {
        Bitmap bitmap = copy(view);
        try {
            int count = 0;
            // Menu or application text, excluding the bar and lower cursor row.
            for (int y = 70; y < Math.min(430, bitmap.getHeight()); y += 2) {
                for (int x = 40; x < Math.min(680, bitmap.getWidth()); x += 2) {
                    int pixel = bitmap.getPixel(x, y);
                    if ((pixel >> 16 & 255) > 130 && (pixel >> 8 & 255) > 130 && (pixel & 255) > 130) count++;
                }
            }
            return count;
        } finally { bitmap.recycle(); }
    }
    private static Bitmap copy(DesktopSurface view) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 6000;
        do {
            Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
            CountDownLatch completed = new CountDownLatch(1);
            int[] result = {-1};
            try {
                PixelCopy.request(view.getHolder().getSurface(), bitmap, code -> {
                    result[0] = code; completed.countDown();
                }, new Handler(Looper.getMainLooper()));
                if (!completed.await(3, TimeUnit.SECONDS))
                    throw new AssertionError("displayed Surface pixel callback timed out");
            } catch (Exception | AssertionError error) {
                bitmap.recycle(); throw error;
            }
            if (result[0] == PixelCopy.SUCCESS) return bitmap;
            bitmap.recycle();
            if (result[0] != PixelCopy.ERROR_SOURCE_NO_DATA)
                throw new AssertionError("cannot read displayed Surface pixels: " + result[0]);
            // A replacement Surface exists before its first queued buffer. Wait for
            // actual readable pixels; a permanently empty Surface still fails.
            noDataRetries++;
            android.os.SystemClock.sleep(50);
        } while (android.os.SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("cannot read displayed Surface pixels: " + PixelCopy.ERROR_SOURCE_NO_DATA
            + " (no queued buffer after 6 seconds); " + NativeBridge.diagnostics());
    }
    static long textHash(DesktopSurface view) throws Exception {
        Bitmap bitmap = copy(view);
        try {
            CRC32 hash = new CRC32();
            int width = Math.min(bitmap.getWidth(), 400);
            int height = bitmap.getHeight() * 3 / 4;
            for (int y = 0; y < height; y += 2) {
                for (int x = 8; x < width; x += 2) {
                    int pixel = bitmap.getPixel(x, y);
                    hash.update(pixel >>> 24); hash.update(pixel >>> 16); hash.update(pixel >>> 8); hash.update(pixel);
                }
            }
            return hash.getValue();
        } finally { bitmap.recycle(); }
    }
    /** Witness pixels inside one Sway window, including windows tiled off the left edge. */
    static long regionHash(DesktopSurface view, int x, int y, int width, int height) throws Exception {
        Bitmap bitmap = copy(view);
        try {
            int left = Math.max(0, x + 8);
            int top = Math.max(0, y + 8);
            int right = Math.min(bitmap.getWidth(), x + width - 8);
            int bottom = Math.min(bitmap.getHeight(), y + height - 8);
            if (left >= right || top >= bottom) throw new AssertionError("Sway window outside displayed Surface");
            CRC32 hash = new CRC32();
            for (int row = top; row < bottom; row += 4) {
                for (int col = left; col < right; col += 4) {
                    int pixel = bitmap.getPixel(col, row);
                    hash.update(pixel >>> 24); hash.update(pixel >>> 16); hash.update(pixel >>> 8); hash.update(pixel);
                }
            }
            return hash.getValue();
        } finally { bitmap.recycle(); }
    }
    /** One test-only failure image; callers choose a fixed app-owned filename. */
    static void saveFailureImage(DesktopSurface view, File destination) throws Exception {
        Bitmap bitmap = copy(view);
        try (FileOutputStream output = new FileOutputStream(destination)) {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                throw new AssertionError("failed to encode failure image");
        } finally { bitmap.recycle(); }
    }
}
