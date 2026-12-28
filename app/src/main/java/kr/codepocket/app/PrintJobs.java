package kr.codepocket.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Shared print-rendering helpers for MainActivity and HistoryActivity. */
final class PrintJobs {
    private PrintJobs() {}

    static FrontLabel tryFrontLabel(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try { return new FrontLabel(raw); }
        catch (IllegalArgumentException e) { return null; }
    }

    static String visibleCaption(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder visible = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 32) visible.append((char) (0x2400 + c));
            else visible.append(c == 127 ? '␡' : c);
        }
        return visible.toString();
    }

    static int captionBand(int height) {
        return Math.max(10, Math.min(height / 4, 64));
    }

    static void drawCaption(Bitmap image, String caption, int band) {
        int w = image.getWidth(), h = image.getHeight();
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.BLACK);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.MONOSPACE);
        ink.setTextSize(band * 0.78f);
        float measured = ink.measureText(caption);
        if (measured > w * 0.92f) ink.setTextSize(ink.getTextSize() * w * 0.92f / measured);
        new Canvas(image).drawText(caption, w / 2f, h - band / 2f - (ink.ascent() + ink.descent()) / 2, ink);
    }

    static byte[] brotherSymbol(Symbol target, int lengthMm, String caption) {
        Bitmap page = null;
        try {
            int height = D600Raster.HEIGHT;
            int band = (caption == null || caption.isEmpty()) ? 0 : captionBand(height);
            int[] pixels = D600Raster.generatedPixels(target, lengthMm, height - band);
            int width = pixels.length / height;
            if (band > 0) {
                page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                page.setPixels(pixels, 0, width, 0, 0, width, height);
                drawCaption(page, caption, band);
                page.getPixels(pixels, 0, width, 0, 0, width, height);
            }
            return D600Raster.encode(pixels, width);
        } finally {
            if (page != null) page.recycle();
        }
    }

    static byte[] zebraSymbol(Symbol target, ZebraZpl.LabelSpec spec, String caption, int dpi) {
        Bitmap page = null;
        try {
            int paperWidthDots = ZebraZpl.mmToDots(spec.widthMm, dpi);
            int paperHeightDots = ZebraZpl.mmToDots(spec.paperHeightMm, dpi);
            int originX = ZebraZpl.mmToOffsetDots(spec.leftMm, dpi);
            int printWidthDots = Math.min(ZebraZpl.mmToDots(spec.printWidthMm(), dpi),
                Math.max(1, paperWidthDots - originX));
            int logicalW = spec.rotate90 ? paperHeightDots : printWidthDots;
            int logicalH = spec.rotate90 ? printWidthDots : paperHeightDots;
            String areaDesc = spec.rotate90
                ? spec.paperHeightMm + "×" + spec.printWidthMm() + " mm"
                : spec.printWidthMm() + "×" + spec.paperHeightMm + " mm";
            int band = (caption == null || caption.isEmpty()) ? 0 : Math.max(10, Math.min(logicalH / 4, dpi / 3));
            int[] pixels = ZebraZpl.generatedPixels(target, logicalW, logicalH, dpi, logicalH - band, areaDesc);
            if (band > 0) {
                page = Bitmap.createBitmap(logicalW, logicalH, Bitmap.Config.ARGB_8888);
                page.setPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
                drawCaption(page, caption, band);
                page.getPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
            }
            if (spec.rotate90) {
                pixels = ZebraZpl.rotateClockwise(pixels, logicalW, logicalH);
            }
            return ZebraZpl.encodeGraphic(pixels, printWidthDots, paperHeightDots,
                paperWidthDots, paperHeightDots, originX, 0);
        } finally {
            if (page != null) page.recycle();
        }
    }

    static byte[] brotherFrontLabel(Context context, FrontLabel front) throws Exception {
        Bitmap image = null;
        try {
            image = renderBrotherPdf(context, front.pdf(true), true);
            int[] pixels = new int[D600Raster.WIDTH * D600Raster.HEIGHT];
            image.getPixels(pixels, 0, D600Raster.WIDTH, 0, 0, D600Raster.WIDTH, D600Raster.HEIGHT);
            return D600Raster.encode(pixels);
        } finally {
            if (image != null) image.recycle();
        }
    }

    static byte[] zebraFrontLabel(Context context, FrontLabel front,
                                  ZebraZpl.LabelSpec spec, int dpi) throws Exception {
        Bitmap image = null;
        try {
            int paperWidthDots = ZebraZpl.mmToDots(spec.widthMm, dpi);
            int paperHeightDots = ZebraZpl.mmToDots(spec.paperHeightMm, dpi);
            int originX = ZebraZpl.mmToOffsetDots(spec.leftMm, dpi);
            int printWidthDots = Math.min(ZebraZpl.mmToDots(spec.printWidthMm(), dpi),
                Math.max(1, paperWidthDots - originX));
            int logicalW = spec.rotate90 ? paperHeightDots : printWidthDots;
            int logicalH = spec.rotate90 ? printWidthDots : paperHeightDots;
            image = renderZebraPdf(context, front.pdf(dpi, false), logicalW, logicalH, dpi);
            int[] pixels = new int[logicalW * logicalH];
            image.getPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
            if (spec.rotate90) {
                pixels = ZebraZpl.rotateClockwise(pixels, logicalW, logicalH);
            }
            return ZebraZpl.encodeGraphic(pixels, printWidthDots, paperHeightDots,
                paperWidthDots, paperHeightDots, originX, 0);
        } finally {
            if (image != null) image.recycle();
        }
    }

    static Bitmap renderBrotherPdf(Context context, byte[] pdf, boolean print) throws IOException {
        File file = File.createTempFile("front-label-", ".pdf", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(pdf); }
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(fd);
                 PdfRenderer.Page page = renderer.openPage(0)) {
                int width = print ? D600Raster.WIDTH : FrontLabel.WIDTH_MM * 24;
                int height = print ? D600Raster.HEIGHT : FrontLabel.HEIGHT_MM * 24;
                Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                Matrix scale = new Matrix();
                float factor = print ? 180f / 72 : 24 * 25.4f / 72;
                scale.setScale(factor, factor);
                if (print) scale.postTranslate(0, -21); // 24 mm spans 170 dots, with 128 printable in the middle.
                page.render(image, null, scale, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                return image;
            }
        } finally { file.delete(); }
    }

    static Bitmap renderZebraPdf(Context context, byte[] pdf, int width, int height, int dpi) throws IOException {
        File file = File.createTempFile("front-label-zpl-", ".pdf", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(pdf); }
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(fd);
                 PdfRenderer.Page page = renderer.openPage(0)) {
                Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                float pdfDotsW = FrontLabel.WIDTH_MM * dpi / 25.4f;
                float pdfDotsH = FrontLabel.HEIGHT_MM * dpi / 25.4f;
                float fit = Math.min(1f, Math.min(width / pdfDotsW, height / pdfDotsH));
                float scaleFactor = (dpi / 72f) * fit;
                float dx = Math.round((width - pdfDotsW * fit) / 2f);
                float dy = Math.round((height - pdfDotsH * fit) / 2f);
                Matrix matrix = new Matrix();
                matrix.setScale(scaleFactor, scaleFactor);
                matrix.postTranslate(dx, dy);
                page.render(image, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                return image;
            }
        } finally { file.delete(); }
    }
}
