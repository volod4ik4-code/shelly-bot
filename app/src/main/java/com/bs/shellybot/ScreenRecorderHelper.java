package com.bs.shellybot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Records crisp landscape MP4 video of the game + bot overlay into Movies/ShellyBot
 * using the active MediaProjection session (no audio, no extra permissions on Android 10+).
 */
public final class ScreenRecorderHelper {

    private MediaRecorder recorder;
    private VirtualDisplay virtualDisplay;
    private ParcelFileDescriptor pfd;
    private Uri mediaUri;
    private File legacyFile;
    private long startMs = 0L;
    private String lastSavedLabel = "";

    public boolean isRecording() {
        return recorder != null;
    }

    public int getElapsedSeconds() {
        if (recorder == null || startMs <= 0L) return 0;
        return Math.max(0, (int) ((System.currentTimeMillis() - startMs) / 1000L));
    }

    public String getLastSavedLabel() {
        return lastSavedLabel;
    }

    public String start(Context ctx, MediaProjection projection, int screenW, int screenH, int dpi) {
        if (recorder != null) return null;
        if (projection == null) {
            return "Спочатку запусти бота з дозволом запису екрана";
        }

        // Always record landscape, scaled cleanly to max 960px wide with even dimensions
        int rawW = Math.max(screenW, screenH);
        int rawH = Math.min(screenW, screenH);
        int recW = Math.min(960, rawW) & ~1;
        int recH = Math.max(360, (int) Math.round((double) recW * rawH / rawW)) & ~1;

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String fileName = "shelly_bot_" + stamp + ".mp4";

        try {
            recorder = Build.VERSION.SDK_INT >= 31
                    ? new MediaRecorder(ctx)
                    : new MediaRecorder();
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(recW, recH);
            recorder.setVideoFrameRate(20);
            recorder.setVideoEncodingBitRate(2_500_000);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ShellyBot");
                cv.put(MediaStore.Video.Media.IS_PENDING, 1);
                mediaUri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                if (mediaUri == null) {
                    throw new IllegalStateException("Не вдалося створити файл у Галереї");
                }
                pfd = cr.openFileDescriptor(mediaUri, "w");
                if (pfd == null) {
                    throw new IllegalStateException("Не вдалося відкрити файл для запису");
                }
                recorder.setOutputFile(pfd.getFileDescriptor());
                lastSavedLabel = "Галерея → Movies/ShellyBot/" + fileName;
            } else {
                File dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ShellyBot");
                if (!dir.exists()) dir.mkdirs();
                legacyFile = new File(dir, fileName);
                recorder.setOutputFile(legacyFile.getAbsolutePath());
                lastSavedLabel = legacyFile.getAbsolutePath();
            }

            recorder.prepare();
            virtualDisplay = projection.createVirtualDisplay(
                    "ShellyBotRecorder",
                    recW, recH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    recorder.getSurface(),
                    null, null);
            recorder.start();
            startMs = System.currentTimeMillis();
            return null;
        } catch (Throwable t) {
            cleanupFailed(ctx);
            return "Помилка зйомки: " + t.getMessage();
        }
    }

    public String stop(Context ctx) {
        if (recorder == null) return null;
        String saved = lastSavedLabel;
        try {
            recorder.stop();
        } catch (Throwable ignored) {
        }
        releaseRecorderOnly();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaUri != null) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.IS_PENDING, 0);
                ctx.getContentResolver().update(mediaUri, cv, null, null);
            } catch (Throwable ignored) {
            }
            mediaUri = null;
        }
        startMs = 0L;
        return saved;
    }

    private void cleanupFailed(Context ctx) {
        releaseRecorderOnly();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaUri != null) {
            try {
                ctx.getContentResolver().delete(mediaUri, null, null);
            } catch (Throwable ignored) {
            }
            mediaUri = null;
        }
        if (legacyFile != null && legacyFile.exists()) {
            try {
                legacyFile.delete();
            } catch (Throwable ignored) {
            }
            legacyFile = null;
        }
        startMs = 0L;
    }

    private void releaseRecorderOnly() {
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Throwable ignored) {}
            virtualDisplay = null;
        }
        if (recorder != null) {
            try { recorder.reset(); } catch (Throwable ignored) {}
            try { recorder.release(); } catch (Throwable ignored) {}
            recorder = null;
        }
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
            pfd = null;
        }
    }
}
