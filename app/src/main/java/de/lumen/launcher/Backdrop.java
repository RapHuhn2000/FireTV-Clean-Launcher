package de.lumen.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.DisplayMetrics;

import java.util.ArrayList;
import java.util.List;

/**
 * Hintergrund im Stil der Raphlex-App ("aurora" in lib/ui/theme/raphlex_theme.dart):
 * dunkler Verlauf, weiche Randlichter und ein Netz aus Lichtpunkten.
 * Wird einmal in ein Bild gezeichnet und danach nur noch angezeigt.
 */
final class Backdrop {

    static Bitmap render(DisplayMetrics metrics) {
        Bitmap bitmap = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        // Wie in Flutter in dichteunabhaengigen Einheiten zeichnen.
        canvas.scale(metrics.density, metrics.density);
        float w = metrics.widthPixels / metrics.density;
        float h = metrics.heightPixels / metrics.density;

        Paint base = new Paint(Paint.DITHER_FLAG);
        base.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {0xFF05060C, 0xFF090A15, 0xFF0B0817}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, base);

        float m = Math.min(w, h);
        glow(canvas, -w * 0.05f, h * 1.05f, m * 0.9f, 0x2E2DD4BF);
        glow(canvas, w * 1.05f, -h * 0.05f, m * 0.9f, 0x337C3AED);
        glow(canvas, w * 0.55f, h * 0.45f, m * 0.8f, 0x0F818CF8);

        network(canvas, w, h);
        return bitmap;
    }

    private static void glow(Canvas canvas, float x, float y, float radius, int color) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        paint.setShader(new RadialGradient(x, y, radius, color, color & 0x00FFFFFF,
                Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, radius, paint);
    }

    private static void network(Canvas canvas, float w, float h) {
        // Punkte gleichmaessig ueber ein Raster streuen; fester Startwert wie in Raphlex.
        final int cols = 11;
        final int rows = 7;
        float cw = w / cols;
        float ch = h / rows;
        long[] seed = {11};
        List<float[]> nodes = new ArrayList<>();
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (random(seed) < 0.18) {
                    continue;
                }
                float nx = (float) ((x + 0.15 + random(seed) * 0.7) * cw);
                float ny = (float) ((y + 0.15 + random(seed) * 0.7) * ch);
                float r = (float) (1.2 + random(seed) * 2.2);
                nodes.add(new float[] {nx, ny, r});
            }
        }

        float maxDistance = (cw + ch) * 0.75f;
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(0.8f);
        for (int i = 0; i < nodes.size(); i++) {
            for (int j = i + 1; j < nodes.size(); j++) {
                float[] a = nodes.get(i);
                float[] b = nodes.get(j);
                float distance = (float) Math.hypot(a[0] - b[0], a[1] - b[1]);
                if (distance > maxDistance) {
                    continue;
                }
                line.setColor(rgba(120, 200, 230, (1 - distance / maxDistance) * 0.16f));
                canvas.drawLine(a[0], a[1], b[0], b[1], line);
            }
        }

        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (float[] node : nodes) {
            boolean bright = node[2] > 2.8f;
            dot.setColor(rgba(110, 200, 230, bright ? 0.10f : 0.05f));
            canvas.drawCircle(node[0], node[1], node[2] * 3.2f, dot);
            dot.setColor(rgba(150, 215, 240, bright ? 0.55f : 0.32f));
            canvas.drawCircle(node[0], node[1], node[2], dot);
        }
    }

    private static double random(long[] seed) {
        seed[0] = (seed[0] * 1103515245L + 12345L) & 0x7fffffffL;
        return seed[0] / (double) 0x7fffffff;
    }

    private static int rgba(int r, int g, int b, float alpha) {
        return Math.round(alpha * 255) << 24 | r << 16 | g << 8 | b;
    }

    private Backdrop() {
    }
}
