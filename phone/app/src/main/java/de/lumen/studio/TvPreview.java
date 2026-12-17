package de.lumen.studio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Vorschau des Fernsehers: Kacheln antippen zum Gestalten, lange druecken und ziehen zum Verschieben. */
final class TvPreview extends View {
    interface Host {
        List<Model.Tile> tiles();
        Model.Tile selected();
        Bitmap picture(Model.Tile tile);
        String name(Model.Tile tile);
        boolean missing(Model.Tile tile);
        void selectTile(Model.Tile tile);
        void moved();
    }

    private final Host host;
    private Bitmap background;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            Model.Tile tile = host.selected();
            if (down < 0 || tile == null) return;
            dragging = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    };
    private boolean dragging;
    private int down = -1;
    private float downX, downY;

    TvPreview(Context context, Host host) {
        super(context);
        this.host = host;
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setTextAlign(Paint.Align.CENTER);
    }

    void setBackground(Bitmap bitmap) { background = bitmap; invalidate(); }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, width * 9 / 16);
    }

    private boolean compact() { return host.tiles().size() > 8; }

    /** Feld des i-ten Elements in Pixeln dieser Ansicht (Raster 4 Spalten, 960 x 540 Einheiten). */
    private RectF cell(int i, int count) {
        float s = getWidth() / 960f;
        int rows = (count + 3) / 4;
        float cellH = compact() ? 128 : 156;
        float availTop = 92, availH = 540 - 92 - 18;
        float gridH = rows * cellH;
        float k = Math.min(1f, availH / gridH);
        float gridW = 864 * k;
        float left = (960 - gridW) / 2f;
        float top = availTop + (availH - gridH * k) / 2f;
        float cw = gridW / 4f, ch = cellH * k;
        int col = i % 4, row = i / 4;
        return new RectF((left + col * cw) * s, (top + row * ch) * s, (left + (col + 1) * cw) * s, (top + (row + 1) * ch) * s);
    }

    private int hit(float x, float y) {
        int n = host.tiles().size();
        RectF first = cell(0, n);
        int rows = (n + 3) / 4;
        RectF last = cell(rows * 4 - 1, n);
        float left = first.left, right = last.right, top = first.top, bottom = last.bottom;
        int col = (int) Math.max(0, Math.min(3, (x - left) / ((right - left) / 4f)));
        int row = (int) Math.max(0, Math.min(rows - 1, (y - top) / ((bottom - top) / rows)));
        return row * 4 + col;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float s = getWidth() / 960f;
        Path round = new Path();
        round.addRoundRect(new RectF(0, 0, getWidth(), getHeight()), 14 * s, 14 * s, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(round);
        if (background != null) canvas.drawBitmap(background, null, new RectF(0, 0, getWidth(), getHeight()), paint);
        text.setColor(0xCCF5EFE8);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(30 * s);
        canvas.drawText(new SimpleDateFormat("HH:mm", Locale.GERMANY).format(new Date()), 912 * s, 62 * s, text);
        text.setTextAlign(Paint.Align.CENTER);

        List<Model.Tile> tiles = host.tiles();
        boolean compact = compact();
        for (int i = 0; i < tiles.size(); i++) {
            Model.Tile tile = tiles.get(i);
            RectF cell = cell(i, tiles.size());
            boolean active = tile == host.selected();
            float cw = cell.width(), ch = cell.height();
            // Kachel mit Rand: 196 x 110 Einheiten innerhalb des Feldes
            float faceW = (compact ? 164 : 196) * s * (cw / (216 * s));
            float faceH = faceW * 110f / 196f;
            float x = cell.centerX() - faceW / 2f, y = cell.top + (compact ? 2 : 6) * s * (cw / (216 * s)) + 4 * s;
            float radius = 14 * s * (cw / (216 * s));
            canvas.save();
            if (dragging && active) {
                canvas.scale(1.08f, 1.08f, cell.centerX(), cell.centerY());
                paint.setAlpha(190);
            }
            Path clip = new Path();
            clip.addRoundRect(new RectF(x, y, x + faceW, y + faceH), radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            canvas.translate(x, y);
            Art.face(canvas, faceW, faceH, tile, host.picture(tile), host.name(tile), host.missing(tile));
            canvas.restore();
            if (active) {
                Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
                ring.setStyle(Paint.Style.STROKE);
                ring.setStrokeWidth(4 * s * (cw / (216 * s)));
                ring.setColor(dragging ? 0xFFFFC857 : 0xFFF2A65A);
                canvas.drawRoundRect(new RectF(x - ring.getStrokeWidth() / 2, y - ring.getStrokeWidth() / 2,
                        x + faceW + ring.getStrokeWidth() / 2, y + faceH + ring.getStrokeWidth() / 2),
                        radius + 2 * s, radius + 2 * s, ring);
            }
            text.setColor(active ? 0xFFFFFFFF : 0xFFB8ABC4);
            text.setTextSize(14 * s * (cw / (216 * s)));
            String name = host.name(tile);
            if (name.length() > 20) name = name.substring(0, 19) + "\u2026";
            canvas.drawText(name, cell.centerX(), y + faceH + 22 * s * (cw / (216 * s)), text);
            paint.setAlpha(255);
            canvas.restore();
        }
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int n = host.tiles().size();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int i = hit(e.getX(), e.getY());
                if (i >= n) return true;
                down = i;
                downX = e.getX();
                downY = e.getY();
                host.selectTile(host.tiles().get(i));
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) removeCallbacks(longPress);
                    return true;
                }
                Model.Tile tile = host.selected();
                List<Model.Tile> tiles = host.tiles();
                int from = tiles.indexOf(tile);
                int to = Math.min(n - 1, hit(e.getX(), e.getY()));
                if (from >= 0 && to != from) {
                    tiles.remove(from);
                    tiles.add(to, tile);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                boolean moved = dragging;
                dragging = false;
                down = -1;
                getParent().requestDisallowInterceptTouchEvent(false);
                invalidate();
                if (moved) host.moved();
                return true;
        }
        return super.onTouchEvent(e);
    }
}
