package com.bs.shellybot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Hardware-accelerated GPU screen recorder (EGL14 + GLES2 + SurfaceTexture + MediaCodec Surface).
 * Fans out ONE existing VirtualDisplay to BOTH:
 *   1) crisp 1280px 24fps H.264 MP4 encoder (Movies/ShellyBot), and
 *   2) the existing ImageReader for live bot vision.
 * Never calls MediaProjection.createVirtualDisplay() a second time (no Android 14 re-prompt).
 */
public final class ScreenRecorderHelper {

    private static final String MIME_AVC = "video/avc";
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VERT_SRC =
            "attribute vec4 aPos;\n" +
            "attribute vec4 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vTex = (uTexMatrix * aTex).xy;\n" +
            "}\n";

    private static final String FRAG_SRC =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES uTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uTex, vTex);\n" +
            "}\n";

    private static final float[] QUAD_COORDS = {
            -1f, -1f,  0f, 0f,
             1f, -1f,  1f, 0f,
            -1f,  1f,  0f, 1f,
             1f,  1f,  1f, 1f
    };

    private HandlerThread glThread;
    private Handler glHandler;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private ParcelFileDescriptor pfd;
    private Uri mediaUri;
    private File legacyFile;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private volatile boolean recording = false;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface encoderEglSurface = EGL14.EGL_NO_SURFACE;
    private EGLSurface visionEglSurface = EGL14.EGL_NO_SURFACE;
    private Surface encoderInputSurface;
    private SurfaceTexture inputSt;
    private Surface inputSurface;
    private int oesTexId = 0;
    private int program = 0;
    private int aPosLoc = -1;
    private int aTexLoc = -1;
    private int uTexMatrixLoc = -1;
    private FloatBuffer quadBuf;
    private final float[] texMatrix = new float[16];

    private ByteBuffer visionReadBuf;
    private int[] latestVisionArgb;
    private final Object visionFrameLock = new Object();
    private volatile long latestVisionSeq = 0L;
    private long consumedVisionSeq = 0L;

    private int recW = 0;
    private int recH = 0;
    private int visionW = 320;
    private int visionH = 148;
    private long startNs = 0L;
    private long lastPtsNs = -1L;
    private long lastVisionDrawNs = 0L;
    private int encodedSamples = 0;
    private volatile String lastError = "";
    private String lastSavedLabel = "";

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    public boolean isRecording() {
        return recording;
    }

    public Surface getInputSurface() {
        return inputSurface;
    }

    public int getWidth() {
        return recW;
    }

    public int getHeight() {
        return recH;
    }

    public boolean copyLatestVisionFrame(int[] dst, int expectedW, int expectedH) {
        if (!recording || dst == null || expectedW != visionW || expectedH != visionH) {
            return false;
        }
        long seq = latestVisionSeq;
        if (seq == 0L || seq == consumedVisionSeq) {
            return false;
        }
        synchronized (visionFrameLock) {
            if (latestVisionArgb == null || latestVisionArgb.length != dst.length) {
                return false;
            }
            System.arraycopy(latestVisionArgb, 0, dst, 0, dst.length);
            consumedVisionSeq = latestVisionSeq;
            return true;
        }
    }

    public int getElapsedSeconds() {
        if (!recording || startNs <= 0L) return 0;
        return Math.max(0, (int) ((System.nanoTime() - startNs) / 1_000_000_000L));
    }

    public String start(final Context ctx, int width, int height,
                        final Surface visionSurface, int vW, int vH) {
        if (recording) return null;
        final int w = Math.max(640, Math.min(1280, width)) & ~15;
        final int h = Math.max(288, Math.min(720, height)) & ~15;
        visionW = Math.max(160, vW);
        visionH = Math.max(96, vH);

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        final String fileName = "shelly_bot_" + stamp + ".mp4";

        glThread = new HandlerThread("ShellyGlRecorder");
        glThread.start();
        glHandler = new Handler(glThread.getLooper());

        final String[] initError = new String[1];
        final Object lock = new Object();
        final boolean[] done = new boolean[1];

        glHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    initOnGlThread(ctx, w, h, visionSurface, fileName);
                } catch (Throwable t) {
                    initError[0] = "Помилка зйомки: " + t.getClass().getSimpleName() + ": " + t.getMessage();
                    releaseOnGlThread();
                    deleteOutputFile(ctx);
                } finally {
                    synchronized (lock) {
                        done[0] = true;
                        lock.notifyAll();
                    }
                }
            }
        });

        synchronized (lock) {
            while (!done[0]) {
                try {
                    lock.wait(3000L);
                    break;
                } catch (InterruptedException ignored) {
                }
            }
        }

        if (initError[0] != null) {
            quitGlThread();
            return initError[0];
        }
        if (!recording) {
            quitGlThread();
            return "Помилка зйомки: тайм-аут запуску кодека";
        }
        return null;
    }

    private void initOnGlThread(Context ctx, int w, int h, Surface visionSurface, String fileName) throws Exception {
        MediaFormat fmt = MediaFormat.createVideoFormat(MIME_AVC, w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 24);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        codec = MediaCodec.createEncoderByType(MIME_AVC);
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoderInputSurface = codec.createInputSurface();
        codec.start();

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

        // EGL14 setup
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw new IllegalStateException("EGL_NO_DISPLAY");
        }
        int[] vers = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, vers, 0, vers, 1)) {
            throw new IllegalStateException("eglInitialize failed");
        }

        int[] attribList = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            throw new IllegalStateException("eglChooseConfig failed");
        }
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IllegalStateException("eglCreateContext failed");
        }

        int[] surfAttribs = {EGL14.EGL_NONE};
        encoderEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encoderInputSurface, surfAttribs, 0);
        if (encoderEglSurface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("encoder eglCreateWindowSurface failed");
        }
        boolean visionIsPbuffer = false;
        if (visionSurface != null && visionSurface.isValid()) {
            try {
                visionEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], visionSurface, surfAttribs, 0);
            } catch (Throwable ignored) {
                visionEglSurface = EGL14.EGL_NO_SURFACE;
            }
            if (visionEglSurface == EGL14.EGL_NO_SURFACE) {
                int[] rgbAttribs = {
                        EGL14.EGL_RED_SIZE, 8,
                        EGL14.EGL_GREEN_SIZE, 8,
                        EGL14.EGL_BLUE_SIZE, 8,
                        EGL14.EGL_ALPHA_SIZE, 8,
                        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_NONE
                };
                EGLConfig[] vConfigs = new EGLConfig[1];
                int[] vNum = new int[1];
                if (EGL14.eglChooseConfig(eglDisplay, rgbAttribs, 0, vConfigs, 0, 1, vNum, 0) && vNum[0] > 0) {
                    try {
                        visionEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, vConfigs[0], visionSurface, surfAttribs, 0);
                    } catch (Throwable ignored) {
                        visionEglSurface = EGL14.EGL_NO_SURFACE;
                    }
                }
            }
        }
        if (visionEglSurface == EGL14.EGL_NO_SURFACE) {
            // Guaranteed fallback: offscreen Pbuffer + glReadPixels (~0.3ms for 320x148)
            int[] pbCfgAttribs = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE
            };
            EGLConfig[] pbConfigs = new EGLConfig[1];
            int[] pbNum = new int[1];
            if (EGL14.eglChooseConfig(eglDisplay, pbCfgAttribs, 0, pbConfigs, 0, 1, pbNum, 0) && pbNum[0] > 0) {
                int[] pbAttribs = {EGL14.EGL_WIDTH, visionW, EGL14.EGL_HEIGHT, visionH, EGL14.EGL_NONE};
                try {
                    visionEglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, pbConfigs[0], pbAttribs, 0);
                    visionIsPbuffer = (visionEglSurface != EGL14.EGL_NO_SURFACE);
                } catch (Throwable ignored) {
                    visionEglSurface = EGL14.EGL_NO_SURFACE;
                }
            }
        }
        if (visionIsPbuffer) {
            visionReadBuf = ByteBuffer.allocateDirect(visionW * visionH * 4).order(ByteOrder.nativeOrder());
            latestVisionArgb = new int[visionW * visionH];
        } else {
            visionReadBuf = null;
            latestVisionArgb = null;
        }
        latestVisionSeq = 0L;
        consumedVisionSeq = 0L;

        if (!EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)) {
            throw new IllegalStateException("eglMakeCurrent failed");
        }

        initGlProgram();

        int[] texIds = new int[1];
        GLES20.glGenTextures(1, texIds, 0);
        oesTexId = texIds[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        inputSt = new SurfaceTexture(oesTexId);
        inputSt.setDefaultBufferSize(w, h);
        inputSurface = new Surface(inputSt);

        recW = w;
        recH = h;
        trackIndex = -1;
        muxerStarted = false;
        encodedSamples = 0;
        lastError = "";
        startNs = System.nanoTime();
        lastPtsNs = -1L;
        lastVisionDrawNs = 0L;
        recording = true;

        inputSt.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture st) {
                drawFrameOnGlThread();
            }
        }, glHandler);
    }

    private void drawFrameOnGlThread() {
        if (!recording || inputSt == null || eglDisplay == EGL14.EGL_NO_DISPLAY) return;
        try {
            if (!EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)) {
                return;
            }
            inputSt.updateTexImage();
            inputSt.getTransformMatrix(texMatrix);

            long nowNs = System.nanoTime();
            long ptsNs = Math.max(0L, nowNs - startNs);
            if (ptsNs <= lastPtsNs) {
                ptsNs = lastPtsNs + 16_666_666L;
            }
            lastPtsNs = ptsNs;

            // 1. Hardware-encode full crisp frame (up to 1280px, real-time ~24-30fps)
            drawQuad(recW, recH);
            EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, ptsNs);
            EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface);
            drainEncoder(false);

            // 2. Also feed the bot's 320px vision (~8 fps) so bot keeps playing live with full screen vision
            if (visionEglSurface != EGL14.EGL_NO_SURFACE && (nowNs - lastVisionDrawNs) >= 120_000_000L) {
                lastVisionDrawNs = nowNs;
                if (EGL14.eglMakeCurrent(eglDisplay, visionEglSurface, visionEglSurface, eglContext)) {
                    drawQuad(visionW, visionH);
                    if (visionReadBuf != null && latestVisionArgb != null) {
                        visionReadBuf.clear();
                        GLES20.glReadPixels(0, 0, visionW, visionH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, visionReadBuf);
                        synchronized (visionFrameLock) {
                            for (int y = 0; y < visionH; y++) {
                                int srcOff = y * visionW * 4;
                                int dstRow = (visionH - 1 - y) * visionW;
                                for (int x = 0; x < visionW; x++) {
                                    int i = srcOff + (x << 2);
                                    int r = visionReadBuf.get(i) & 0xFF;
                                    int g = visionReadBuf.get(i + 1) & 0xFF;
                                    int b = visionReadBuf.get(i + 2) & 0xFF;
                                    latestVisionArgb[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                                }
                            }
                            latestVisionSeq++;
                        }
                    } else {
                        EGL14.eglSwapBuffers(eglDisplay, visionEglSurface);
                    }
                }
            }
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private void initGlProgram() {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERT_SRC);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAG_SRC);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);

        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex");
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix");

        ByteBuffer bb = ByteBuffer.allocateDirect(QUAD_COORDS.length * 4);
        bb.order(ByteOrder.nativeOrder());
        quadBuf = bb.asFloatBuffer();
        quadBuf.put(QUAD_COORDS);
        quadBuf.position(0);
    }

    private static int compileShader(int type, String src) {
        int sh = GLES20.glCreateShader(type);
        GLES20.glShaderSource(sh, src);
        GLES20.glCompileShader(sh);
        return sh;
    }

    private void drawQuad(int vpW, int vpH) {
        GLES20.glViewport(0, 0, vpW, vpH);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);

        quadBuf.position(0);
        GLES20.glEnableVertexAttribArray(aPosLoc);
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf);

        quadBuf.position(2);
        GLES20.glEnableVertexAttribArray(aTexLoc);
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf);

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    public String stop(final Context ctx) {
        if (!recording && glHandler == null) return null;
        recording = false;
        final String saved = lastSavedLabel;
        final int[] stats = new int[2]; // [samples, hadMuxer]

        Handler h = glHandler;
        if (h != null) {
            final Object lock = new Object();
            final boolean[] done = new boolean[1];
            h.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (inputSt != null) {
                            inputSt.setOnFrameAvailableListener(null);
                        }
                        if (codec != null) {
                            codec.signalEndOfInputStream();
                            drainEncoder(true);
                        }
                    } catch (Throwable t) {
                        lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                    }
                    stats[0] = encodedSamples;
                    stats[1] = muxerStarted ? 1 : 0;
                    releaseOnGlThread();
                    synchronized (lock) {
                        done[0] = true;
                        lock.notifyAll();
                    }
                }
            });
            synchronized (lock) {
                while (!done[0]) {
                    try {
                        lock.wait(2500L);
                        break;
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        } else {
            stats[0] = encodedSamples;
            stats[1] = muxerStarted ? 1 : 0;
            releaseOnGlThread();
        }
        quitGlThread();

        if (stats[1] == 0 || stats[0] <= 0) {
            deleteOutputFile(ctx);
            startNs = 0L;
            lastPtsNs = -1L;
            return "ПОМИЛКА: 0 кадрів" + (lastError.isEmpty() ? "" : " (" + lastError + ")");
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
        lastPtsNs = -1L;
        return saved + " (" + recW + "x" + recH + ", " + stats[0] + " кадрів)";
    }

    private void drainEncoder(boolean waitForEos) {
        if (codec == null || muxer == null) return;
        long timeoutUs = waitForEos ? 10_000L : 0L;
        for (int tries = 0; tries < (waitForEos ? 100 : 16); tries++) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) break;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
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

    private void releaseOnGlThread() {
        if (inputSt != null) {
            try { inputSt.setOnFrameAvailableListener(null); } catch (Throwable ignored) {}
            try { inputSt.release(); } catch (Throwable ignored) {}
            inputSt = null;
        }
        if (inputSurface != null) {
            try { inputSurface.release(); } catch (Throwable ignored) {}
            inputSurface = null;
        }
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
        if (encoderInputSurface != null) {
            try { encoderInputSurface.release(); } catch (Throwable ignored) {}
            encoderInputSurface = null;
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (visionEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, visionEglSurface);
                visionEglSurface = EGL14.EGL_NO_SURFACE;
            }
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, encoderEglSurface);
                encoderEglSurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
            pfd = null;
        }
        program = 0;
        oesTexId = 0;
    }

    private void quitGlThread() {
        HandlerThread t = glThread;
        glThread = null;
        glHandler = null;
        if (t != null) {
            try {
                t.quitSafely();
                t.join(1000L);
            } catch (Throwable ignored) {
            }
        }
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
}
