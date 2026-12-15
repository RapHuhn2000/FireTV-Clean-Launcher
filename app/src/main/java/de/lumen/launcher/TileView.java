package de.lumen.launcher;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Eine fokussierbare Kachel: abgerundete Karte mit Beschriftung darunter. */
final class TileView extends LinearLayout {
    private static final float FOCUS_SCALE = 1.08f;
    private static final int ANIMATION_MS = 160;

    final String id;
    private final FrameLayout card;
    private final TextView caption;
    private final float radius;
    private final int stroke;
    private final boolean compact;
    private boolean moving;

    TileView(Context context, String id, String label, int width) {
        super(context);
        this.id = id;
        this.radius = dp(14);
        this.stroke = dp(4);
        this.compact = width < dp(180);

        setOrientation(VERTICAL);
        setFocusable(true);
        setClickable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setContentDescription(label);

        card = new FrameLayout(context);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        card.setClipToOutline(true);
        addView(card, new LayoutParams(width, width * 9 / 16));

        caption = new TextView(context);
        caption.setText(label);
        caption.setTextSize(14);
        caption.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        caption.setGravity(Gravity.CENTER);
        caption.setSingleLine(true);
        caption.setPadding(0, dp(compact ? 6 : 10), 0, 0);
        caption.setTextColor(0xFF8D93A1);
        addView(caption, new LayoutParams(width, LayoutParams.WRAP_CONTENT));

        showPlain(0xFF2A2F3B, null, label, false);
    }

    /** Vollflaechiges TV-Banner der App. */
    void showBanner(Drawable banner) {
        card.removeAllViews();
        card.setBackgroundColor(0xFF1B1F29);
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageDrawable(banner);
        card.addView(image, new FrameLayout.LayoutParams(-1, -1));
    }

    /** Farbige Karte mit Symbol (falls vorhanden) und Name. */
    void showPlain(int color, Drawable icon, String text, boolean dimmed) {
        card.removeAllViews();
        card.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {dimmed ? 0xFF22262F : color, 0xFF151821}));

        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(8), 0, dp(8), 0);
        if (icon != null) {
            ImageView image = new ImageView(getContext());
            image.setImageDrawable(icon);
            int size = dp(compact ? 30 : 40);
            LayoutParams params = new LayoutParams(size, size);
            params.rightMargin = dp(compact ? 8 : 12);
            row.addView(image, params);
        }
        TextView name = new TextView(getContext());
        name.setText(text);
        name.setTextSize(dimmed ? (compact ? 13 : 16) : (compact ? 16 : 20));
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setTextColor(dimmed ? 0xFF8D93A1 : Color.WHITE);
        name.setGravity(Gravity.CENTER);
        row.addView(name);
        card.addView(row, new FrameLayout.LayoutParams(-1, -1));
    }

    void setMoving(boolean value) {
        moving = value;
        applyState(isFocused());
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction,
            android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        applyState(gainFocus);
    }

    private void applyState(boolean focused) {
        float scale = focused ? FOCUS_SCALE : 1f;
        animate().scaleX(scale).scaleY(scale)
                .setDuration(ANIMATION_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        card.setElevation(focused ? dp(12) : 0);
        caption.setTextColor(focused ? Color.WHITE : 0xFF8D93A1);

        if (focused) {
            GradientDrawable ring = new GradientDrawable();
            ring.setColor(Color.TRANSPARENT);
            ring.setCornerRadius(radius);
            // Farbig, damit der Rahmen auch auf weissen Bannern sichtbar bleibt.
            ring.setStroke(stroke, moving ? 0xFFFFC857 : 0xFF6E8BFF);
            card.setForeground(ring);
        } else {
            card.setForeground(null);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
