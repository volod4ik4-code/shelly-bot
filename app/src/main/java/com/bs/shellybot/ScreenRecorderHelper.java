package com.bs.shellybot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.ImageFormat;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Encodes frames directly from OverlayBotService's single existing VirtualDisplay/ImageReader
 * into a landscape H.264 MP4 in Movies/ShellyBot.
 * Never calls MediaProjection.createVirtualDisplay() a second time (avoids Android 14/Samsung re-prompts).
 */
public final class ScreenRecorderHelper {

    private static final String MIME_AVC = "video/avc";

    private MediaCodec codec;
    private MediaMuxer muxer;
    private ParcelFileDescriptor pfd;
    private Uri mediaUri;
    private File legacyFile;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private boolean recording = false;
    private int recW = 0;
    private int recH = 0;
    private int inputStride = 0;
    private int inputSliceH = 0;
    private int chosenColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
    private long startNs = 0L;
    private long lastPtsUs = -1L;
    private int framesQueued = 0;
    private int encodedSamples = 0;
    private String lastError = "";
    private String lastSavedLabel = "";

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    public boolean isRecording() {
        return recording;
    }

    public int getWidth() {
        return recW;
    }

    public int getHeight() {
        return recH;
    }

    public int getElapsedSeconds() {
        if (!recording || startNs <= 0L) return 0;
        return Math.max(0, (int) ((System.nanoTime() - startNs) / 1_000_000_000L));
    }

    public String getLastSavedLabel() {
        return lastSavedLabel;
    }

    public String start(Context ctx, int width, int height) {
        if (recording) return null;
        // Align to 16px so hardware H.264 encoders (Exynos/Snapdragon) have clean stride/slice-height
        int w = Math.max(320, width) & ~15;
        int h = Math.max(144, height) & ~15;

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String fileName = "shelly_bot_" + stamp + ".mp4";

        try {
            chosenColorFormat = pickColorFormat();
            MediaFormat fmt = MediaFormat.createVideoFormat(MIME_AVC, w, h);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, chosenColorFormat);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 1_500_000);
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 10);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            codec = MediaCodec.createEncoderByType(MIME_AVC);
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            inputStride = w;
            inputSliceH = h;
            try {
                MediaFormat inFmt = codec.getInputFormat();
                if (inFmt.containsKey(MediaFormat.KEY_STRIDE)) {
                    inputStride = Math.max(w, inFmt.getInteger(MediaFormat.KEY_STRIDE));
                }
                if (inFmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) {
                    inputSliceH = Math.max(h, inFmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT));
                }
            } catch (Throwable ignored) {
            }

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
                pfd = cr.openFileDescriptor(mediaUri, "rw");
                if (pfd == null) {
                    throw new IllegalStateException("Не вдалося відкрити файл для запису");
                }
                muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                lastSavedLabel = "Movies/ShellyBot/" + fileName;
            } else {
                File dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ShellyBot");
                if (!dir.exists()) dir.mkdirs();
                legacyFile = new File(dir, fileName);
                muxer = new MediaMuxer(legacyFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                lastSavedLabel = legacyFile.getAbsolutePath();
            }

            recW = w;
            recH = h;
            trackIndex = -1;
            muxerStarted = false;
            framesQueued = 0;
            encodedSamples = 0;
            lastError = "";
            startNs = System.nanoTime();
            lastPtsUs = -1L;
            recording = true;
            return null;
        } catch (Throwable t) {
            cleanupFailed(ctx);
            return "Помилка зйомки: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    /**
     * Feeds one ARGB_8888 pixel frame (from the existing ImageReader) into the H.264 encoder.
     */
    public void encodeFrame(int[] argb, int srcW, int srcH) {
        if (!recording || codec == null || argb == null || srcW < 2 || srcH < 2) return;
        try {
            int inIdx = codec.dequeueInputBuffer(10_000L);
            if (inIdx >= 0) {
                long ptsUs = Math.max(0L, (System.nanoTime() - startNs) / 1000L);
                if (ptsUs <= lastPtsUs) {
                    ptsUs = lastPtsUs + 33_333L;
                }
                lastPtsUs = ptsUs;

                int bytes = 0;
                if (chosenColorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                    Image img = codec.getInputImage(inIdx);
                    if (img != null && img.getFormat() == ImageFormat.YUV_420_888) {
                        fillYuv420Image(img, argb, srcW, srcH, recW, recH);
                        bytes = recW * recH * 3 / 2;
                    }
                } else {
                    ByteBuffer buf = codec.getInputBuffer(inIdx);
                    if (buf != null) {
                        if (chosenColorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                            bytes = fillI420Buffer(buf, argb, srcW, srcH, recW, recH, inputStride, inputSliceH);
                        } else {
                            bytes = fillNv12Buffer(buf, argb, srcW, srcH, recW, recH, inputStride, inputSliceH);
                        }
                    }
                }
                if (bytes > 0) {
                    codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0);
                    framesQueued++;
                } else {
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0);
                }
            }
            drainEncoder(false);
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    public String stop(Context ctx) {
        if (!recording) return null;
        recording = false;
        String saved = lastSavedLabel;
        try {
            if (codec != null) {
                int inIdx = codec.dequeueInputBuffer(15_000L);
                if (inIdx >= 0) {
                    long ptsUs = lastPtsUs < 0 ? 0L : lastPtsUs + 33_333L;
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                }
                drainEncoder(true);
            }
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        int finalSamples = encodedSamples;
        int finalQueued = framesQueued;
        boolean hadMuxer = muxerStarted;
        releaseAll();

        if (!hadMuxer || finalSamples <= 0) {
            deleteOutputFile(ctx);
            startNs = 0L;
            lastPtsUs = -1L;
            return "ПОМИЛКА: 0 кадрів (всього подано " + finalQueued
                    + (lastError.isEmpty() ? "" : ", " + lastError) + ")";
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaUri != null) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.IS_PENDING, 0);
                ctx.getContentResolver().update(mediaUri, cv, null, null);
            } catch (Throwable ignored) {
            }
            mediaUri = null;
        }
        startNs = 0L;
        lastPtsUs = -1L;
        return saved + " (" + finalSamples + " кадрів)";
    }

    private static int pickColorFormat() {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                boolean supportsAvc = false;
                for (String t : info.getSupportedTypes()) {
                    if (MIME_AVC.equalsIgnoreCase(t)) {
                        supportsAvc = true;
                        break;
                    }
                }
                if (!supportsAvc) continue;
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(MIME_AVC);
                boolean hasPlanar = false;
                for (int cf : caps.colorFormats) {
                    if (cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
                        return cf;
                    }
                    if (cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                        hasPlanar = true;
                    }
                }
                if (hasPlanar) {
                    return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar;
                }
            }
        } catch (Throwable ignored) {
        }
        return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
    }

    private void drainEncoder(boolean waitForEos) {
        if (codec == null || muxer == null) return;
        long timeoutUs = waitForEos ? 10_000L : 0L;
        for (int tries = 0; tries < (waitForEos ? 80 : 16); tries++) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) break;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    trackIndex = muxer.addTrack(outFmt);
                    muxer.start();
                    muxerStarted = true;
                }
            } else if (outIdx >= 0) {
                ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                if (outBuf != null && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (muxerStarted && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset);
                        outBuf.limit(bufferInfo.offset + bufferInfo.size);
                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo);
                        encodedSamples++;
                    }
                }
                boolean eos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIdx, false);
                if (eos) break;
            }
        }
    }

    private static void fillYuv420Image(Image img, int[] argb, int srcW, int srcH, int dstW, int dstH) {
        Image.Plane[] planes = img.getPlanes();
        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();

        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPix = planes[2].getPixelStride();

        for (int j = 0; j < dstH; j++) {
            int sy = (j * srcH) / dstH;
            int srcOff = sy * srcW;
            int yBase = j * yRow;
            int uvRowIdx = j >> 1;
            int uBase = uvRowIdx * uRow;
            int vBase = uvRowIdx * vRow;

            for (int i = 0; i < dstW; i++) {
                int sx = (i * srcW) / dstW;
                int px = argb[srcOff + sx];
                int r = (px >> 16) & 0xFF;
                int g = (px >> 8) & 0xFF;
                int b = px & 0xFF;

                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yBuf.put(yBase + i * yPix, (byte) clampByte(y));

                if ((j & 1) == 0 && (i & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int ci = i >> 1;
                    uBuf.put(uBase + ci * uPix, (byte) clampByte(u));
                    vBuf.put(vBase + ci * vPix, (byte) clampByte(v));
                }
            }
        }
    }

    private static int fillNv12Buffer(ByteBuffer buf, int[] argb, int srcW, int srcH,
                                      int dstW, int dstH, int stride, int sliceH) {
        buf.clear();
        int cap = buf.capacity();
        int ySize = stride * sliceH;
        int totalNeeded = Math.min(cap, ySize + stride * (dstH >> 1));
        for (int j = 0; j < dstH; j++) {
            int sy = (j * srcH) / dstH;
            int srcOff = sy * srcW;
            int yRow = j * stride;
            int uvRow = ySize + (j >> 1) * stride;
            for (int i = 0; i < dstW; i++) {
                int sx = (i * srcW) / dstW;
                int px = argb[srcOff + sx];
                int r = (px >> 16) & 0xFF;
                int g = (px >> 8) & 0xFF;
                int b = px & 0xFF;
                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                int yPos = yRow + i;
                if (yPos < cap) buf.put(yPos, (byte) clampByte(y));
                if ((j & 1) == 0 && (i & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int uvPos = uvRow + i;
                    if (uvPos + 1 < cap) {
                        buf.put(uvPos, (byte) clampByte(u));
                        buf.put(uvPos + 1, (byte) clampByte(v));
                    }
                }
            }
        }
        buf.position(0);
        buf.limit(totalNeeded);
        return totalNeeded;
    }

    private static int fillI420Buffer(ByteBuffer buf, int[] argb, int srcW, int srcH,
                                      int dstW, int dstH, int stride, int sliceH) {
        buf.clear();
        int cap = buf.capacity();
        int ySize = stride * sliceH;
        int cStride = stride >> 1;
        int cSliceH = sliceH >> 1;
        int uStart = ySize;
        int vStart = ySize + cStride * cSliceH;
        int totalNeeded = Math.min(cap, vStart + cStride * (dstH >> 1));
        for (int j = 0; j < dstH; j++) {
            int sy = (j * srcH) / dstH;
            int srcOff = sy * srcW;
            int yRow = j * stride;
            int cRow = (j >> 1) * cStride;
            for (int i = 0; i < dstW; i++) {
                int sx = (i * srcW) / dstW;
                int px = argb[srcOff + sx];
                int r = (px >> 16) & 0xFF;
                int g = (px >> 8) & 0xFF;
                int b = px & 0xFF;
                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                int yPos = yRow + i;
                if (yPos < cap) buf.put(yPos, (byte) clampByte(y));
                if ((j & 1) == 0 && (i & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int ci = i >> 1;
                    int uPos = uStart + cRow + ci;
                    int vPos = vStart + cRow + ci;
                    if (uPos < cap) buf.put(uPos, (byte) clampByte(u));
                    if (vPos < cap) buf.put(vPos, (byte) clampByte(v));
                }
            }
        }
        buf.position(0);
        buf.limit(totalNeeded);
        return totalNeeded;
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private void cleanupFailed(Context ctx) {
        recording = false;
        releaseAll();
        deleteOutputFile(ctx);
        startNs = 0L;
        lastPtsUs = -1L;
    }

    private void deleteOutputFile(Context ctx) {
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
    }

    private void releaseAll() {
        if (muxer != null) {
            if (muxerStarted) {
                try { muxer.stop(); } catch (Throwable ignored) {}
            }
            try { muxer.release(); } catch (Throwable ignored) {}
            muxer = null;
            muxerStarted = false;
        }
        if (codec != null) {
            try { codec.stop(); } catch (Throwable ignored) {}
            try { codec.release(); } catch (Throwable ignored) {}
            codec = null;
        }
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
            pfd = null;
        }
    }
}
