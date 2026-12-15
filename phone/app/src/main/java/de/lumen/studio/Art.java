package de.lumen.studio;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.util.ArrayList;
import java.util.List;

/** Zeichnet Kacheln und Hintergruende so, wie sie auf dem Fernseher aussehen und auf den Stick gehen. */
final class Art {
    private Art() { }

    static final float TILE_W = 196, TILE_H = 110;

    /**
     * Inhalt einer Kachel in 196 x 110 Einheiten. picture: eigenes Bild oder App-Banner (oder null).
     * missing: App ist auf dem Stick nicht installiert.
     */
    static void face(Canvas c, float width, float height, Model.Tile tile, Bitmap picture, String name, boolean missing) {
        c.save();
        c.scale(width / TILE_W, height / TILE_H);
        if (picture != null) {
            c.clipRect(0, 0, TILE_W, TILE_H);
            cover(c, picture, TILE_W, TILE_H);
        } else {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            int color = missing ? 0xFF22262F : parse(tile.color, 0xFF2A2F3B);
            p.setShader(new LinearGradient(0, 0, TILE_W, TILE_H, color, 0xFF151821, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, TILE_W, TILE_H, p);
            String label = Model.SETTINGS.equals(tile.id) && !"color".equals(tile.mode) ? "\u2630  " + name : name;
            if (missing) label += "\nNicht installiert";
            TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.setColor(missing ? 0xFF8D93A1 : Color.WHITE);
            t.setTextSize(missing ? 15 : 20);
            int w = (int) TILE_W - 20;
            StaticLayout layout = new StaticLayout(label, t, w, Layout.Alignment.ALIGN_CENTER, 1f, 0f, false);
            c.translate(10, (TILE_H - layout.getHeight()) / 2f);
            layout.draw(c);
        }
        c.restore();
    }

    private static void cover(Canvas c, Bitmap b, float w, float h) {
        float scale = Math.max(w / b.getWidth(), h / b.getHeight());
        float bw = b.getWidth() * scale, bh = b.getHeight() * scale;
        RectF dst = new RectF((w - bw) / 2, (h - bh) / 2, (w - bw) / 2 + bw, (h - bh) / 2 + bh);
        c.drawBitmap(b, null, dst, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
    }

    /** Kachel als 640 x 360 Bild fuer den Stick (ohne abgerundete Ecken, die macht der Fernseher). */
    static Bitmap exportTile(Model.Tile tile, Bitmap picture, String name) {
        Bitmap bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        face(new Canvas(bitmap), 640, 360, tile, picture, name, false);
        return bitmap;
    }

    /** Eigener Hintergrund in 1920 x 1080: Farbverlauf oder Bild (zugeschnitten), optional abgedunkelt. */
    static Bitmap customBackground(Model m, Bitmap picture) {
        Bitmap bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        if ("color".equals(m.background) || picture == null) {
            Paint p = new Paint(Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, 1920, 1080, parse(m.backgroundColor, 0xFF3B3F8F), 0xFF05060C, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, 1920, 1080, p);
        } else {
            cover(c, picture, 1920, 1080);
            if (!m.backgroundBright) c.drawColor(0x80000000);
        }
        return bitmap;
    }

    /** Der Original-Hintergrund von Lumen (wie am PC und am Fernseher). */
    static Bitmap backdrop(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        final float w = 960, h = 540;
        c.scale(width / w, height / h);
        Paint base = new Paint(Paint.DITHER_FLAG);
        base.setShader(new LinearGradient(0, 0, 0, h, new int[] {0xFF05060C, 0xFF090A15, 0xFF0B0817}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, base);
        glow(c, -w * 0.05f, h * 1.05f, h * 0.9f, 0x2E2DD4BF);
        glow(c, w * 1.05f, -h * 0.05f, h * 0.9f, 0x337C3AED);
        glow(c, w * 0.55f, h * 0.45f, h * 0.8f, 0x0F818CF8);

        long[] seed = {11};
        final int cols = 11, rows = 7;
        float cw = w / cols, ch = h / rows;
        List<float[]> nodes = new ArrayList<float[]>();
        for (int y = 0; y < rows; y++)
            for (int x = 0; x < cols; x++) {
                if (random(seed) < 0.18) continue;
                float nx = (float) ((x + 0.15 + random(seed) * 0.7) * cw);
                float ny = (float) ((y + 0.15 + random(seed) * 0.7) * ch);
                nodes.add(new float[] {nx, ny, (float) (1.2 + random(seed) * 2.2)});
            }
        float max = (cw + ch) * 0.75f;
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(0.8f);
        for (int i = 0; i < nodes.size(); i++)
            for (int j = i + 1; j < nodes.size(); j++) {
                float[] a = nodes.get(i), b = nodes.get(j);
                float d = (float) Math.hypot(a[0] - b[0], a[1] - b[1]);
                if (d > max) continue;
                line.setColor(Math.round((1 - d / max) * 0.16f * 255) << 24 | 120 << 16 | 200 << 8 | 230);
                c.drawLine(a[0], a[1], b[0], b[1], line);
            }
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (float[] n : nodes) {
            boolean bright = n[2] > 2.8f;
            dot.setColor((bright ? 26 : 13) << 24 | 110 << 16 | 200 << 8 | 230);
            c.drawCircle(n[0], n[1], n[2] * 3.2f, dot);
            dot.setColor((bright ? 140 : 82) << 24 | 150 << 16 | 215 << 8 | 240);
            c.drawCircle(n[0], n[1], n[2], dot);
        }
        return bitmap;
    }

    private static void glow(Canvas c, float x, float y, float radius, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new RadialGradient(x, y, radius, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, radius, p);
    }

    private static double random(long[] seed) {
        seed[0] = (seed[0] * 1103515245L + 12345L) & 0x7fffffffL;
        return seed[0] / (double) 0x7fffffff;
    }

    static int parse(String hex, int fallback) {
        try { return Color.parseColor(hex); } catch (Exception e) { return fallback; }
    }

    /** Bild nur so gross laden, wie noetig (spart Speicher). */
    static Bitmap load(String path, int maxSide) {
        if (path == null) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0) return null;
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeFile(path, o);
        } catch (Throwable t) {
            return null;
        }
    }
}
