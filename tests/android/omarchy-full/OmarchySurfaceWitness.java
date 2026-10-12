package dev.loopy.desktop;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Public fixture pixels from the actual Android producer. */
final class OmarchySurfaceWitness {
    /** Sample the actual mapped Qt layer, independently of bar/work-area placement. */
    static JSONObject orientation(Surface surface, android.graphics.Rect bounds) throws Exception {
        if (bounds.left < 0 || bounds.top < 0 || bounds.right > 640 || bounds.bottom > 360
                || bounds.width() < 16 || bounds.height() < 16)
            throw new AssertionError("mapped public orientation layer must fit the actual output");
        Bitmap pixels = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        try {
            CountDownLatch completed = new CountDownLatch(1); int[] code = {-1};
            PixelCopy.request(surface, pixels, value -> { code[0] = value; completed.countDown(); },
                new Handler(Looper.getMainLooper()));
            if (!completed.await(3, TimeUnit.SECONDS) || code[0] != PixelCopy.SUCCESS)
                throw new AssertionError("mapped public orientation Surface must be readable");
            int topRed = 0, bottomGreen = 0, topGreen = 0, bottomRed = 0;
            int yTop = bounds.top + bounds.height() / 4, yBottom = bounds.top + bounds.height() * 3 / 4;
            for (int fraction : new int[]{1, 4, 7}) {
                int x = bounds.left + bounds.width() * fraction / 8;
                int top = pixels.getPixel(x, yTop) & 0xffffff, bottom = pixels.getPixel(x, yBottom) & 0xffffff;
                if (top == 0xff0000) topRed++;
                if (bottom == 0x00ff00) bottomGreen++;
                if (top == 0x00ff00) topGreen++;
                if (bottom == 0xff0000) bottomRed++;
            }
            return new JSONObject().put("pixel_copy_code", code[0])
                .put("orientation_top_red", topRed).put("orientation_bottom_green", bottomGreen)
                .put("orientation_top_green", topGreen).put("orientation_bottom_red", bottomRed)
                .put("sample_y_top", yTop).put("sample_y_bottom", yBottom)
                .put("physical_layer_left", bounds.left).put("physical_layer_top", bounds.top)
                .put("physical_layer_right", bounds.right).put("physical_layer_bottom", bounds.bottom);
        } finally { pixels.recycle(); }
    }

    /** One bounded fixture image to diagnose pointer selection and output geometry. */
    static void captureFocus(Surface surface, java.nio.file.Path destination) throws Exception {
        Bitmap pixels = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        try {
            CountDownLatch completed = new CountDownLatch(1); int[] code = {-1};
            PixelCopy.request(surface, pixels, value -> { code[0] = value; completed.countDown(); },
                new Handler(Looper.getMainLooper()));
            if (!completed.await(3, TimeUnit.SECONDS) || code[0] != PixelCopy.SUCCESS)
                throw new AssertionError("owned editing Surface capture must complete");
            try (java.io.OutputStream output = java.nio.file.Files.newOutputStream(destination,
                    java.nio.file.StandardOpenOption.CREATE_NEW)) {
                if (!pixels.compress(Bitmap.CompressFormat.PNG, 100, output))
                    throw new AssertionError("owned editing Surface capture encoding failed");
            }
        } finally { pixels.recycle(); }
    }

    static JSONObject read(Surface surface) throws Exception {
        Bitmap pixels = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        try {
            CountDownLatch completed = new CountDownLatch(1); int[] code = {-1};
            PixelCopy.request(surface, pixels, value -> { code[0] = value; completed.countDown(); },
                new Handler(Looper.getMainLooper()));
            if (!completed.await(3, TimeUnit.SECONDS)) throw new AssertionError("actual Surface pixel callback");
            JSONObject report = new JSONObject().put("pixel_copy_code", code[0]);
            if (code[0] != PixelCopy.SUCCESS) return report;
            int background = 0, foreground = 0;
            for (int y = 16; y < 344; y += 4) for (int x = 16; x < 624; x += 4) {
                int pixel = pixels.getPixel(x, y);
                if ((pixel & 0xffffff) == 0x001122) background++;
                if ((pixel >> 16 & 255) > 180 && (pixel >> 8 & 255) > 180 && (pixel & 255) > 180) foreground++;
            }
            int topRed = 0, bottomGreen = 0, topGreen = 0, bottomRed = 0;
            for (int x : new int[]{80, 320, 560}) {
                if ((pixels.getPixel(x, 48) & 0xffffff) == 0xff0000) topRed++;
                if ((pixels.getPixel(x, 312) & 0xffffff) == 0x00ff00) bottomGreen++;
                if ((pixels.getPixel(x, 48) & 0xffffff) == 0x00ff00) topGreen++;
                if ((pixels.getPixel(x, 312) & 0xffffff) == 0xff0000) bottomRed++;
            }
            return report.put("terminal_background_samples", background).put("terminal_text_samples", foreground)
                .put("orientation_top_red", topRed).put("orientation_bottom_green", bottomGreen)
                .put("orientation_top_green", topGreen).put("orientation_bottom_red", bottomRed)
                .put("center_argb", Integer.toHexString(pixels.getPixel(320, 180)));
        } finally { pixels.recycle(); }
    }
}
