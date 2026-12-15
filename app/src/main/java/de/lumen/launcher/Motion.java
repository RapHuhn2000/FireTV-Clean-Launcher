package de.lumen.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Build;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Animierter Hintergrund (GIF oder stummes Video in Schleife). Laeuft nur, solange die Startseite
 * vorne ist, damit andere Apps Speicher und Videodecoder fuer sich haben.
 */
final class Motion {
    private static final String TAG = "Lumen";
    private static final int DIM = 0x80000000;

    private final FrameLayout frame;
    private View picture;
    private View shade;
    private MediaPlayer player;

    Motion(FrameLayout frame) {
        this.frame = frame;
    }

    static File file(Context context) {
        return new File(context.getFilesDir(), "background.motion");
    }

    private static boolean isGif(File file) {
        byte[] head = new byte[3];
        try (FileInputStream in = new FileInputStream(file)) {
            return in.read(head) == 3 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F';
        } catch (IOException e) {
            return false;
        }
    }

    void start(boolean dim) {
        stop();
        Context context = frame.getContext();
        File file = file(context);
        if (!file.isFile()) {
            return;
        }
        if (isGif(file)) {
            picture = gif(context, file);
        } else {
            picture = video(context, file);
        }
        if (picture == null) {
            return;
        }
        ViewGroup.LayoutParams full = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        frame.addView(picture, 0, full);
        if (dim) {
            shade = new View(context);
            shade.setBackgroundColor(DIM);
            frame.addView(shade, 1, full);
        }
    }

    void stop() {
        if (player != null) {
            player.release();
            player = null;
        }
        if (picture != null) {
            frame.removeView(picture);
            picture = null;
        }
        if (shade != null) {
            frame.removeView(shade);
            shade = null;
        }
    }

    /** Bewegte GIFs gibt es erst ab Android 9; davor bleibt das Standbild stehen. */
    private static View gif(Context context, File file) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null;
        }
        try {
            Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file));
            ImageView view = new ImageView(context);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setImageDrawable(drawable);
            if (drawable instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) drawable).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                ((AnimatedImageDrawable) drawable).start();
            }
            return view;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "GIF nicht lesbar", e);
            return null;
        }
    }

    private View video(Context context, final File file) {
        final TextureView view = new TextureView(context);
        view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                play(view, new Surface(texture), file);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
                // Vollbild, aendert sich nicht.
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture texture) {
                // Jedes Einzelbild; nichts zu tun.
            }
        });
        return view;
    }

    private void play(final TextureView view, Surface surface, File file) {
        try {
            final MediaPlayer next = new MediaPlayer();
            next.setSurface(surface);
            next.setDataSource(file.getAbsolutePath());
            next.setLooping(true);
            next.setVolume(0f, 0f);
            next.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer source, int width, int height) {
                    crop(view, width, height);
                }
            });
            next.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer source) {
                    source.start();
                }
            });
            player = next;
            next.prepareAsync();
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Video nicht abspielbar", e);
        }
    }

    /** Fuellt den Bildschirm und schneidet den Ueberstand ab, statt zu verzerren. */
    private static void crop(TextureView view, int width, int height) {
        if (width <= 0 || height <= 0 || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return;
        }
        float scale = Math.max(view.getWidth() / (float) width, view.getHeight() / (float) height);
        Matrix matrix = new Matrix();
        matrix.setScale(width * scale / view.getWidth(), height * scale / view.getHeight(),
                view.getWidth() / 2f, view.getHeight() / 2f);
        view.setTransform(matrix);
    }

    /** Standbild fuer den Uebergang und als Ersatz, falls die Animation nicht laeuft. */
    static void saveStill(Context context, boolean dim, File target) throws IOException {
        File file = file(context);
        Bitmap first = null;
        if (isGif(file)) {
            first = BitmapFactory.decodeFile(file.getAbsolutePath());
        } else {
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(file.getAbsolutePath());
                first = reader.getFrameAtTime(0);
            } catch (RuntimeException e) {
                Log.w(TAG, "Kein Standbild", e);
            } finally {
                reader.release();
            }
        }
        if (first == null) {
            throw new IOException("Animation nicht lesbar");
        }
        Bitmap still = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(still);
        float scale = Math.max(1920f / first.getWidth(), 1080f / first.getHeight());
        int width = Math.round(first.getWidth() * scale);
        int height = Math.round(first.getHeight() * scale);
        int left = (1920 - width) / 2;
        int top = (1080 - height) / 2;
        canvas.drawBitmap(first, null, new Rect(left, top, left + width, top + height), null);
        if (dim) {
            canvas.drawColor(DIM);
        }
        try (FileOutputStream out = new FileOutputStream(target)) {
            still.compress(Bitmap.CompressFormat.JPEG, 92, out);
        }
        first.recycle();
        still.recycle();
    }
}
