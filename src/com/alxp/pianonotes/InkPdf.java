package com.alxp.pianonotes;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.util.ArrayList;
import java.util.List;

final class InkPdf {
    private InkPdf() {}

    static Bitmap readBackground(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth != 1000 || bounds.outHeight != 1414) return null;
        return BitmapFactory.decodeFile(file.getPath());
    }

    static List<String> render(Context context, Uri uri) throws IOException {
        List<String> pages = new ArrayList<>();
        boolean complete = false;
        try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (descriptor == null) throw new IOException("Could not read PDF");
            try (PdfRenderer renderer = new PdfRenderer(descriptor)) {
                if (renderer.getPageCount() < 1 || renderer.getPageCount() > 64)
                    throw new IOException("Choose a PDF with 1 to 64 pages");
                long bytes = 0;
                for (int i = 0; i < renderer.getPageCount(); i++) {
                    try (PdfRenderer.Page page = renderer.openPage(i)) {
                        Bitmap image = Bitmap.createBitmap(1000, 1414, Bitmap.Config.ARGB_8888);
                        try {
                            image.eraseColor(Color.WHITE);
                            Matrix transform = new Matrix();
                            transform.setRectToRect(new RectF(0, 0, page.getWidth(), page.getHeight()),
                                    new RectF(0, 0, image.getWidth(), image.getHeight()), Matrix.ScaleToFit.CENTER);
                            page.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            String name = Attachments.newName("jpg");
                            File file = Attachments.file(context, name);
                            pages.add(name);
                            try (OutputStream output = new FileOutputStream(file)) {
                                if (!image.compress(Bitmap.CompressFormat.JPEG, 90, output))
                                    throw new IOException("Could not save page");
                            }
                            bytes += file.length();
                            if (bytes > 32L * 1024 * 1024) throw new IOException("Rendered pages exceed 32 MiB");
                        } finally {
                            image.recycle();
                        }
                    }
                }
            }
            complete = true;
            return pages;
        } finally {
            if (!complete) discard(context, pages);
        }
    }

    static void discard(Context context, List<String> names) {
        for (String name : names) Attachments.file(context, name).delete();
    }
}
