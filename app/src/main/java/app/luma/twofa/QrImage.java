package app.luma.twofa;

import android.content.ContentResolver;
import android.graphics.*;
import android.net.Uri;
import java.io.*;

/** Worker-only bitmap I/O. The QR matrix contains the four-module quiet zone. */
final class QrImage {
    static String read(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) throw new IOException();
        opts.inSampleSize = 1;
        opts.inJustDecodeBounds = false;
        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2200)
            opts.inSampleSize *= 2;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        Bitmap b;
        try (InputStream in = resolver.openInputStream(uri)) {
            b = BitmapFactory.decodeStream(in, null, opts);
        }
        if (b == null) throw new IOException();
        int w = b.getWidth(), h = b.getHeight();
        byte[] y;
        try {
            y = new byte[w * h];
            int[] rgb = new int[w * Math.min(h, 16)];
            for (int row = 0; row < h; row += 16) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int count = Math.min(16, h - row);
                b.getPixels(rgb, 0, w, 0, row, w, count);
                Codes.luminance(rgb, w * count, y, row * w);
            }
        } finally {
            b.recycle();
        }
        return new Codes.Reader().photo(y, w, h);
    }

}
