package com.bs.shellybot;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * On-device PylaAI ONNX Runtime neural vision engine (CC BY-NC 4.0 models from PylaAI/PylaAI):
 * - mainInGameModel.onnx (YOLO26 pose, 640x384): player + enemy + spawnable with exact ground foot keypoint
 * - tileDetector.onnx (YOLO26 semantic, 832x480): 15-class terrain segmentation (ground, wall, bush, water, out_of_bounds, gas)
 */
public final class PylaOnnxDetector {

    private static final int ENT_W = 640;
    private static final int ENT_H = 384;
    private static final int TILE_W = 832;
    private static final int TILE_H = 480;
    private static final float ENT_CONF_PLAYER = 0.42f;
    private static final float ENT_CONF_ENEMY = 0.50f;
    private static final float ELEM_CONF_BOX = 0.36f;
    private static final float ELEM_CONF_CUBE = 0.28f;
    private static final float PAD_VAL = 114f / 255f;

    public static final class PylaResult {
        public boolean hasPlayer;
        public float playerX = 0.50f;
        public float playerY = 0.50f;
        public float playerConf;

        public boolean hasEnemy;
        public float enemyX;
        public float enemyY;
        public float enemyConf;

        public boolean hasElementsModel;
        public boolean hasPowerBox;
        public float boxX;
        public float boxY;
        public float boxConf;

        public boolean hasPowerCube;
        public float cubeX;
        public float cubeY;
        public float cubeConf;

        public boolean hasTileMap;
        public final char[] grid = new char[TextMapEngine.GW * TextMapEngine.GH];
        public boolean playerInBush;
        public boolean hasBush;
        public float bushX;
        public float bushY;
        public boolean inPoisonGas;
        public float gasPushX;
        public float gasPushY;

        public long timestampMs;
        public long tileTimestampMs;
        public int lastInferMs;
        public int entMs;
        public int elemMs;
        public int tileMs;
    }

    private OrtEnvironment env;
    private OrtSession entitySession;
    private OrtSession elemSession;
    private OrtSession tileSession;

    private volatile boolean ready = false;
    private volatile boolean closed = false;
    private volatile String statusText = "Завантаження PylaAI...";
    private volatile String lastError = "";
    private volatile PylaResult latestResult = null;

    private static final class TileSnapshot {
        final byte[] classIds;
        final float[] conf;
        final float[] meta;
        final int tileMs;
        final long frameMs;

        TileSnapshot(byte[] classIds, float[] conf, float[] meta, int tileMs, long frameMs) {
            this.classIds = classIds;
            this.conf = conf;
            this.meta = meta;
            this.tileMs = tileMs;
            this.frameMs = frameMs;
        }
    }

    private final AtomicBoolean workerBusy = new AtomicBoolean(false);
    private ExecutorService workerExec;
    private long lastTileRunMs = 0L;
    private long lastElemRunMs = 0L;
    private boolean lastRanTile = false;
    private volatile TileSnapshot latestTile = null;
    private boolean cachedHasElemModel = false;
    private boolean cachedHasBox = false;
    private float cachedBoxX, cachedBoxY, cachedBoxConf;
    private boolean cachedHasCube = false;
    private float cachedCubeX, cachedCubeY, cachedCubeConf;

    // Pre-allocated input tensor buffers (single sequential worker -> zero cache thrashing & zero GC churn!)
    private final float[] entInputBuf = new float[3 * ENT_H * ENT_W];
    private final float[] tileInputBuf = new float[3 * TILE_H * TILE_W];
    private int[] workerFrameCopy = null;

    public boolean isReady() {
        return ready && !closed;
    }

    public String getStatusText() {
        return lastError.isEmpty() ? statusText : (statusText + " | ERR: " + lastError);
    }

    public PylaResult getLatestFreshResult(long nowMs) {
        PylaResult r = latestResult;
        if (r == null) return null;
        if (nowMs - r.timestampMs > 4500L) return null;
        return r;
    }

    public void initAsync(final Context ctx) {
        if (ctx == null || ready || closed) return;
        final Context appCtx = ctx.getApplicationContext();
        workerExec = Executors.newSingleThreadExecutor();
        workerExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    statusText = "Підготовка PylaAI моделей...";
                    File dir = new File(appCtx.getFilesDir(), "pyla_models");
                    if (!dir.exists()) dir.mkdirs();
                    File entFile = ensureModelFile(appCtx, "mainInGameModel.onnx", new File(dir, "mainInGameModel.onnx"), 1, 3);
                    File elemFile = ensureModelFile(appCtx, "gamemodeElementsModel.onnx", new File(dir, "gamemodeElementsModel.onnx"), 2, 3);
                    File tileFile = ensureModelFile(appCtx, "tileDetector.onnx", new File(dir, "tileDetector.onnx"), 3, 3);
                    statusText = "Ініціалізація PylaAI ONNX...";
                    initFromFiles(entFile, tileFile, elemFile);
                } catch (Throwable t) {
                    statusText = "PylaAI fallback: " + t.getClass().getSimpleName();
                    ready = false;
                }
            }
        });
    }

    public void initFromFiles(File entFile, File tileFile) throws Exception {
        File autoElem = entFile != null ? new File(entFile.getParentFile(), "gamemodeElementsModel.onnx") : null;
        initFromFiles(entFile, tileFile, (autoElem != null && autoElem.exists()) ? autoElem : null);
    }

    public void initFromFiles(File entFile, File tileFile, File elemFile) throws Exception {
        if (entFile == null || !entFile.exists() || tileFile == null || !tileFile.exists()) {
            throw new IllegalStateException("PylaAI ONNX models missing");
        }
        env = OrtEnvironment.getEnvironment();
        int cpus = Math.max(2, Runtime.getRuntime().availableProcessors());
        // Single sequential worker with 3 XNNPACK threads eliminates cache/bandwidth thrashing on mobile SoCs!
        int threads = Math.min(3, Math.max(2, cpus / 2));

        OrtSession.SessionOptions opts = createFastOptions(threads);
        boolean hasXnn = tryEnableXnnpack(opts, threads);

        entitySession = env.createSession(entFile.getAbsolutePath(), opts);
        if (elemFile != null && elemFile.exists()) {
            elemSession = env.createSession(elemFile.getAbsolutePath(), opts);
        }
        tileSession = env.createSession(tileFile.getAbsolutePath(), opts);
        ready = true;
        statusText = "PylaAI ONNX (" + (hasXnn ? "XNN " : "") + threads + "T" + (elemSession != null ? "+Куби" : "") + ")";
    }

    private static OrtSession.SessionOptions createFastOptions(int threads) throws Exception {
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        opts.setIntraOpNumThreads(threads);
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        return opts;
    }

    private static boolean tryEnableXnnpack(OrtSession.SessionOptions opts, int threads) {
        try {
            opts.addXnnpack(Collections.singletonMap("intra_op_num_threads", String.valueOf(threads)));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void submitFrameAsync(int[] argb, final int w, final int h, final long nowMs) {
        if (!ready || closed || workerExec == null || argb == null || w < 32 || h < 32) return;
        if (!workerBusy.compareAndSet(false, true)) return;

        int len = w * h;
        if (workerFrameCopy == null || workerFrameCopy.length < len) {
            workerFrameCopy = new int[len];
        }
        System.arraycopy(argb, 0, workerFrameCopy, 0, len);
        final int[] frameRef = workerFrameCopy;

        workerExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!closed && ready) {
                        // Fair alternation: refresh terrain every ~680ms (camera-scroll compensated at 30fps in between!) without starving elem!
                        boolean tileDue = (latestTile == null) || ((nowMs - lastTileRunMs) >= 680L);
                        boolean elemDue = elemSession != null && (!cachedHasElemModel || ((nowMs - lastElemRunMs) >= 750L));
                        boolean runElem = elemDue && (!tileDue || lastRanTile);
                        boolean runTile = tileDue && !runElem;
                        PylaResult res = runInferenceInternal(frameRef, w, h, nowMs, runTile, runElem);
                        if (runTile) {
                            lastTileRunMs = res.timestampMs;
                            lastRanTile = true;
                        } else if (runElem) {
                            lastElemRunMs = res.timestampMs;
                            lastRanTile = false;
                        }
                        latestResult = res;
                        lastError = "";
                    }
                } catch (Throwable t) {
                    lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                } finally {
                    workerBusy.set(false);
                }
            }
        });
    }

    public PylaResult inferSync(int[] argb, int w, int h, long nowMs) throws Exception {
        if (!ready) throw new IllegalStateException("PylaOnnxDetector not initialized");
        return runInferenceInternal(argb, w, h, nowMs, true, true);
    }

    public void close() {
        closed = true;
        ready = false;
        if (workerExec != null) {
            try { workerExec.shutdownNow(); } catch (Throwable ignored) {}
            workerExec = null;
        }
        try { if (entitySession != null) entitySession.close(); } catch (Throwable ignored) {}
        try { if (elemSession != null) elemSession.close(); } catch (Throwable ignored) {}
        try { if (tileSession != null) tileSession.close(); } catch (Throwable ignored) {}
        entitySession = null;
        elemSession = null;
        tileSession = null;
    }

    private PylaResult runInferenceInternal(int[] argb, int w, int h, long nowMs, boolean runTile, boolean runElem) throws Exception {
        long t0 = System.nanoTime();
        PylaResult res = new PylaResult();
        Arrays.fill(res.grid, '.');
        res.timestampMs = nowMs;

        // 1. Entity + Ground Keypoint Model (mainInGameModel.onnx: [1, 13, 5040])
        //    + Gamemode Elements Model (gamemodeElementsModel.onnx: [1, 11, 5040], reuses exact same 640x384 eIn tensor!)
        float[] em = new float[5];
        letterboxArgb(argb, w, h, ENT_W, ENT_H, entInputBuf, em);
        OnnxTensor eIn = OnnxTensor.createTensor(env, FloatBuffer.wrap(entInputBuf), new long[]{1, 3, ENT_H, ENT_W});
        OrtSession.Result eOut = null;
        OrtSession.Result gOut = null;
        try {
            long te0 = System.nanoTime();
            eOut = entitySession.run(Collections.singletonMap("images", eIn));
            float[][] ch = ((float[][][]) eOut.get(0).getValue())[0]; // [13][anchors]
            decodeEntities(ch, em, res);
            res.entMs = (int) ((System.nanoTime() - te0) / 1_000_000L);

            if (elemSession != null) {
                if (runElem) {
                    long tg0 = System.nanoTime();
                    gOut = elemSession.run(Collections.singletonMap("images", eIn));
                    float[][] gch = ((float[][][]) gOut.get(0).getValue())[0]; // [11][anchors]
                    decodeGamemodeElements(gch, em, res);
                    res.elemMs = (int) ((System.nanoTime() - tg0) / 1_000_000L);
                    cachedHasElemModel = true;
                    cachedHasBox = res.hasPowerBox;
                    cachedBoxX = res.boxX;
                    cachedBoxY = res.boxY;
                    cachedBoxConf = res.boxConf;
                    cachedHasCube = res.hasPowerCube;
                    cachedCubeX = res.cubeX;
                    cachedCubeY = res.cubeY;
                    cachedCubeConf = res.cubeConf;
                    lastElemRunMs = nowMs;
                } else if (cachedHasElemModel) {
                    res.hasElementsModel = true;
                    boolean freshElem = (nowMs - lastElemRunMs) <= 1800L;
                    if (freshElem) {
                        res.hasPowerBox = cachedHasBox;
                        res.boxX = cachedBoxX;
                        res.boxY = cachedBoxY;
                        res.boxConf = cachedBoxConf;
                        res.hasPowerCube = cachedHasCube;
                        res.cubeX = cachedCubeX;
                        res.cubeY = cachedCubeY;
                        res.cubeConf = cachedCubeConf;
                    }
                }
            }
        } finally {
            if (gOut != null) gOut.close();
            if (eOut != null) eOut.close();
            eIn.close();
        }

        // 2. Semantic Terrain Segmentation (staggered on single worker, stamped with exact capture frameMs for 30fps scroll compensation!)
        if (runTile) {
            latestTile = runTileSegmentationInternal(argb, w, h, nowMs);
            lastTileRunMs = nowMs;
        }
        TileSnapshot snap = latestTile;
        if (snap != null) {
            res.tileMs = snap.tileMs;
            res.tileTimestampMs = snap.frameMs;
            decodeTerrainMap(snap.classIds, snap.conf, snap.meta, res);
        }

        res.lastInferMs = (int) ((System.nanoTime() - t0) / 1_000_000L);
        // Stamp completion time so long inferences never expire immediately!
        res.timestampMs = nowMs + res.lastInferMs;
        return res;
    }

    private TileSnapshot runTileSegmentationInternal(int[] argb, int w, int h, long frameMs) throws Exception {
        long tt0 = System.nanoTime();
        float[] meta = new float[5];
        letterboxArgb(argb, w, h, TILE_W, TILE_H, tileInputBuf, meta);
        OnnxTensor tIn = OnnxTensor.createTensor(env, FloatBuffer.wrap(tileInputBuf), new long[]{1, 3, TILE_H, TILE_W});
        OrtSession.Result tOut = null;
        try {
            tOut = tileSession.run(Collections.singletonMap("images", tIn));
            byte[][][] cids = (byte[][][]) tOut.get("class_ids").get().getValue();
            float[][][] confs = tOut.get("confidence").isPresent()
                    ? (float[][][]) tOut.get("confidence").get().getValue() : null;
            byte[] flatCids = new byte[TILE_H * TILE_W];
            float[] flatConf = confs != null ? new float[TILE_H * TILE_W] : null;
            for (int y = 0; y < TILE_H; y++) {
                System.arraycopy(cids[0][y], 0, flatCids, y * TILE_W, TILE_W);
                if (confs != null) {
                    System.arraycopy(confs[0][y], 0, flatConf, y * TILE_W, TILE_W);
                }
            }
            int ms = (int) ((System.nanoTime() - tt0) / 1_000_000L);
            return new TileSnapshot(flatCids, flatConf, meta, ms, frameMs);
        } finally {
            if (tOut != null) tOut.close();
            tIn.close();
        }
    }

    private static void decodeEntities(float[][] ch, float[] em, PylaResult res) {
        int anchors = ch[0].length;
        List<float[]> dets = new ArrayList<>();
        for (int i = 0; i < anchors; i++) {
            int bestCls = 0;
            float bestScore = ch[4][i];
            for (int c = 1; c < 6; c++) {
                float sc = ch[4 + c][i];
                if (sc > bestScore) {
                    bestScore = sc;
                    bestCls = c;
                }
            }
            // Classes: 0=player, 2=enemy, 4=enemy_spawnable
            float thresh = (bestCls == 0) ? ENT_CONF_PLAYER : ENT_CONF_ENEMY;
            if ((bestCls == 0 || bestCls == 2 || bestCls == 4) && bestScore >= thresh) {
                float cx = ch[0][i];
                float cy = ch[1][i];
                float bw = ch[2][i];
                float bh = ch[3][i];
                float kx = ch[10][i];
                float ky = ch[11][i];
                float kc = ch[12][i];
                dets.add(new float[]{cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f,
                        bestScore, bestCls, kx, ky, kc});
            }
        }
        Collections.sort(dets, new Comparator<float[]>() {
            @Override
            public int compare(float[] a, float[] b) {
                return Float.compare(b[4], a[4]);
            }
        });

        List<float[]> kept = new ArrayList<>();
        for (float[] d : dets) {
            boolean dup = false;
            for (float[] k : kept) {
                if (Math.round(k[5]) == Math.round(d[5]) && iou(k, d) > 0.55f) {
                    dup = true;
                    break;
                }
            }
            if (!dup) kept.add(d);
        }

        // First find highest-confidence player (class 0)
        for (float[] d : kept) {
            if (Math.round(d[5]) == 0) {
                float fx = d[8] > 0.3f ? d[6] : 0.5f * (d[0] + d[2]);
                float fy = d[8] > 0.3f ? d[7] : (d[1] + 0.78f * (d[3] - d[1]));
                res.hasPlayer = true;
                res.playerX = clamp((fx - em[1]) / em[3], 0.06f, 0.94f);
                res.playerY = clamp((fy - em[2]) / em[4], 0.12f, 0.90f);
                res.playerConf = d[4];
                break;
            }
        }

        // Find closest enemy (class 2) or enemy_spawnable (class 4) to player
        float bestRange = 99f;
        for (float[] d : kept) {
            int cls = Math.round(d[5]);
            if (cls != 2 && cls != 4) continue;
            float fx = d[8] > 0.3f ? d[6] : 0.5f * (d[0] + d[2]);
            float fy = d[8] > 0.3f ? d[7] : (d[1] + 0.78f * (d[3] - d[1]));
            float nx = clamp((fx - em[1]) / em[3], 0.04f, 0.96f);
            float ny = clamp((fy - em[2]) / em[4], 0.06f, 0.94f);
            float r = ShellyVision.computeShellyRange(nx - res.playerX, ny - res.playerY);
            // Slightly prefer real enemy brawlers (cls 2) over turrets/spawnables (cls 4)
            float scoreRange = (cls == 4) ? (r + 0.12f) : r;
            if (scoreRange < bestRange) {
                bestRange = scoreRange;
                res.hasEnemy = true;
                res.enemyX = nx;
                res.enemyY = ny;
                res.enemyConf = d[4];
            }
        }
    }

    /**
     * Decodes PylaGamemodeElementsDetectorV1.onnx output [11][5040]:
     * cx, cy, w, h, 4 classes (0=ball, 1=power_cube, 2=box, 3=teammate_indicator), ground point (kx, ky, kv).
     */
    private static void decodeGamemodeElements(float[][] ch, float[] em, PylaResult res) {
        res.hasElementsModel = true;
        int anchors = ch[0].length;
        List<float[]> dets = new ArrayList<>();
        for (int i = 0; i < anchors; i++) {
            float cubeSc = ch[5][i]; // class 1 = power_cube
            float boxSc = ch[6][i];  // class 2 = box (Power Cube crate)
            int cls;
            float sc;
            if (cubeSc >= boxSc) {
                cls = 1;
                sc = cubeSc;
            } else {
                cls = 2;
                sc = boxSc;
            }
            float thresh = (cls == 1) ? ELEM_CONF_CUBE : ELEM_CONF_BOX;
            if (sc >= thresh) {
                float cx = ch[0][i];
                float cy = ch[1][i];
                float bw = ch[2][i];
                float bh = ch[3][i];
                float kx = ch[8][i];
                float ky = ch[9][i];
                float kv = ch[10][i];
                dets.add(new float[]{cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f,
                        sc, cls, kx, ky, kv});
            }
        }
        if (dets.isEmpty()) return;

        Collections.sort(dets, new Comparator<float[]>() {
            @Override
            public int compare(float[] a, float[] b) {
                return Float.compare(b[4], a[4]);
            }
        });
        List<float[]> kept = new ArrayList<>();
        for (float[] d : dets) {
            boolean dup = false;
            for (float[] k : kept) {
                if (Math.round(k[5]) == Math.round(d[5]) && iou(k, d) > 0.50f) {
                    dup = true;
                    break;
                }
            }
            if (!dup) kept.add(d);
        }

        float bestBoxR = 99f;
        float bestCubeR = 99f;
        for (float[] d : kept) {
            int cls = Math.round(d[5]);
            float fx = d[8] > 0.3f ? d[6] : 0.5f * (d[0] + d[2]);
            float fy = d[8] > 0.3f ? d[7] : 0.5f * (d[1] + d[3]);
            float nx = clamp((fx - em[1]) / em[3], 0.04f, 0.96f);
            float ny = clamp((fy - em[2]) / em[4], 0.08f, 0.92f);
            float r = ShellyVision.computeShellyRange(nx - res.playerX, ny - res.playerY);
            if (cls == 2 && r < bestBoxR) {
                bestBoxR = r;
                res.hasPowerBox = true;
                res.boxX = nx;
                res.boxY = ny;
                res.boxConf = d[4];
            } else if (cls == 1 && r < bestCubeR) {
                bestCubeR = r;
                res.hasPowerCube = true;
                res.cubeX = nx;
                res.cubeY = ny;
                res.cubeConf = d[4];
            }
        }
    }

    private static void decodeTerrainMap(byte[] cids, float[] confs, float[] tm, PylaResult res) {
        res.hasTileMap = true;
        float padX = tm[1];
        float padY = tm[2];
        float newW = tm[3];
        float newH = tm[4];

        // 1. Sample 3x3 sub-grid per cell from PylaAI's 832x480 segmentation map with confidence gating:
        //    Classes: 0=ground, 1=wall, 2=bush, 3=rope_fence, 4=water, 5=out_of_bounds,
        //             6=indestructible_wall, 13=fragile, 14=gas
        //    High-confidence bush gating (conf >= 0.62, >= 5/9 votes, wall wins at >= 3/9) prevents green pipes from acting as bushes!
        int nearGasHits = 0;
        float minGasRange = 9.0f;
        float gPushX = 0f;
        float gPushY = 0f;
        float cellSpanX = (TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0) / TextMapEngine.GW;
        float cellSpanY = (TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0) / TextMapEngine.GH;

        for (int gy = 0; gy < TextMapEngine.GH; gy++) {
            float ny = TextMapEngine.MAP_Y0 + (gy + 0.5f) * cellSpanY;
            for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                float nx = TextMapEngine.MAP_X0 + (gx + 0.5f) * cellSpanX;

                int wallVotes = 0;
                int oobVotes = 0;
                int bushVotes = 0;
                int waterVotes = 0;
                int gasVotes = 0;
                for (int sy = -1; sy <= 1; sy++) {
                    int py = clampInt(Math.round(padY + (ny + sy * cellSpanY * 0.28f) * newH), 0, TILE_H - 1);
                    int rowOff = py * TILE_W;
                    for (int sx = -1; sx <= 1; sx++) {
                        int px = clampInt(Math.round(padX + (nx + sx * cellSpanX * 0.28f) * newW), 0, TILE_W - 1);
                        int off = rowOff + px;
                        int cid = cids[off] & 0xFF;
                        float cf = confs != null ? confs[off] : 1.0f;
                        if (cid == 14 && cf >= 0.34f) {
                            gasVotes++;
                        } else if (cid == 4 && cf >= 0.48f) {
                            waterVotes++;
                        } else if (cid == 1 || cid == 3 || cid == 6 || cid == 13) {
                            wallVotes++;
                        } else if (cid == 5) {
                            oobVotes++;
                        } else if (cid == 2 && cf >= 0.62f) {
                            bushVotes++;
                        }
                    }
                }

                char ch = '.';
                if (gasVotes >= 3) {
                    ch = 'X';
                    float dx = nx - res.playerX;
                    float dy = ny - res.playerY;
                    float r = ShellyVision.computeShellyRange(dx, dy);
                    if (r < minGasRange) minGasRange = r;
                    if (r < 0.95f) {
                        float wgt = (1.00f - r);
                        gPushX -= (dx / Math.max(0.05f, r)) * wgt;
                        gPushY -= (dy / Math.max(0.05f, r)) * wgt;
                        if (r < 0.42f) nearGasHits++;
                    }
                } else if (wallVotes >= 2) {
                    // Solid walls/pipes/fences win at >=2/9 (catches thin horizontal green pipes that water/ground otherwise ate!)
                    ch = '#';
                } else if (waterVotes >= 4) {
                    ch = '~';
                } else if (oobVotes >= 5 && nx >= 0.10f && nx <= 0.90f) {
                    // Real arena border fence (ignores 10% black pillarbox bars on ultrawide phones!)
                    ch = '#';
                } else if (bushVotes >= 5) {
                    ch = '*';
                }
                res.grid[gy * TextMapEngine.GW + gx] = ch;
            }
        }

        res.inPoisonGas = nearGasHits >= 2;
        float gMag = (float) Math.hypot(gPushX, gPushY);
        // Scale gas repulsion by actual proximity of the NEAREST gas tile so 20 far-away edge gas cells (r>0.72)
        // NEVER trigger panic "Вихід із газу!" during a close fight!
        float targetGasMag = res.inPoisonGas ? 1.85f
                : (minGasRange < 0.62f ? 0.95f : (minGasRange < 0.78f ? 0.35f : 0.14f));
        if (gMag > 0.001f) {
            float scale = Math.min(targetGasMag, gMag) / gMag;
            gPushX *= scale;
            gPushY *= scale;
        }
        res.gasPushX = gPushX;
        res.gasPushY = gPushY;

        // 2. Check exact neural bush occupancy right at Shelly's ground foot keypoint!
        int fpx = clampInt(Math.round(padX + res.playerX * newW), 0, TILE_W - 1);
        int fpy = clampInt(Math.round(padY + res.playerY * newH), 0, TILE_H - 1);
        int footBush = 0;
        int footTot = 0;
        for (int dy = -12; dy <= 12; dy += 6) {
            int y = clampInt(fpy + dy, 0, TILE_H - 1);
            int rOff = y * TILE_W;
            for (int dx = -12; dx <= 12; dx += 6) {
                int x = clampInt(fpx + dx, 0, TILE_W - 1);
                footTot++;
                int off = rOff + x;
                if ((cids[off] & 0xFF) == 2 && (confs == null || confs[off] >= 0.62f)) footBush++;
            }
        }
        res.playerInBush = footTot > 0 && footBush >= 8;

        // 3. Nearest neural bush cluster centroid on the 32x14 grid
        float bestBushR = 9f;
        for (int gy = 0; gy < TextMapEngine.GH; gy++) {
            for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                if (res.grid[gy * TextMapEngine.GW + gx] != '*') continue;
                float nx = TextMapEngine.MAP_X0 + ((gx + 0.5f) / TextMapEngine.GW) * (TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0);
                float ny = TextMapEngine.MAP_Y0 + ((gy + 0.5f) / TextMapEngine.GH) * (TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0);
                float r = ShellyVision.computeShellyRange(nx - res.playerX, ny - res.playerY);
                if (r > 0.12f && r < bestBushR) {
                    bestBushR = r;
                    res.hasBush = true;
                    res.bushX = nx;
                    res.bushY = ny;
                }
            }
        }
    }

    private static void letterboxArgb(int[] argb, int srcW, int srcH,
                                      int inW, int inH, float[] outChw, float[] meta) {
        float scale = Math.min(inW / (float) srcW, inH / (float) srcH);
        int newW = Math.round(srcW * scale);
        int newH = Math.round(srcH * scale);
        int padX = (inW - newW) / 2;
        int padY = (inH - newH) / 2;
        meta[0] = scale;
        meta[1] = padX;
        meta[2] = padY;
        meta[3] = newW;
        meta[4] = newH;

        int hw = inW * inH;
        Arrays.fill(outChw, PAD_VAL);
        float inv255 = 1f / 255f;
        float xRatio = srcW / (float) Math.max(1, newW);
        float yRatio = srcH / (float) Math.max(1, newH);

        for (int y = 0; y < newH; y++) {
            int sy = Math.min(srcH - 1, (int) (y * yRatio));
            int srcRow = sy * srcW;
            int dstRow = (y + padY) * inW + padX;
            for (int x = 0; x < newW; x++) {
                int sx = Math.min(srcW - 1, (int) (x * xRatio));
                int c = argb[srcRow + sx];
                int idx = dstRow + x;
                outChw[idx] = ((c >> 16) & 0xFF) * inv255;
                outChw[hw + idx] = ((c >> 8) & 0xFF) * inv255;
                outChw[2 * hw + idx] = (c & 0xFF) * inv255;
            }
        }
    }

    private static final String MODELS_RELEASE_TAG = "pyla-models-v1";

    private File ensureModelFile(Context ctx, String modelName, File dst, int idx, int total) throws Exception {
        if (dst.exists() && dst.length() > 1_000_000L) {
            return dst;
        }
        try {
            InputStream in = ctx.getAssets().open("models/" + modelName);
            writeStreamAtomic(in, dst, -1, idx, total, false);
            return dst;
        } catch (FileNotFoundException notBundled) {
            // Models live in permanent GitHub release so APK updates stay ~6 MB
        }
        String slug = GitHubUpdater.parseRepoSlug(BotConfig.get().githubRepo);
        if (slug.isEmpty()) {
            slug = "volod4ik4-code/shelly-bot";
        }
        String urlStr = "https://github.com/" + slug + "/releases/download/" + MODELS_RELEASE_TAG + "/" + modelName;
        statusText = "Завантаження AI " + idx + "/" + total + "...";
        HttpURLConnection conn = openModelConnection(urlStr);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Model HTTP " + code + " (" + modelName + ")");
            }
            long totalBytes = conn.getContentLength();
            writeStreamAtomic(new BufferedInputStream(conn.getInputStream()), dst, totalBytes, idx, total, true);
        } finally {
            conn.disconnect();
        }
        if (dst.length() < 1_000_000L) {
            dst.delete();
            throw new IllegalStateException("Model truncated: " + modelName);
        }
        return dst;
    }

    private static HttpURLConnection openModelConnection(String urlStr) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "ShellyBot-Android-Models");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IllegalStateException("Empty redirect for model");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("Too many redirects for model");
    }

    private void writeStreamAtomic(InputStream in, File dst, long totalBytes, int idx, int total, boolean showPct) throws Exception {
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[65536];
            long read = 0L;
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                read += n;
                if (showPct && totalBytes > 0L) {
                    int pct = (int) Math.min(100L, (read * 100L) / totalBytes);
                    if (pct != lastPct && (pct % 10 == 0 || pct == 100)) {
                        lastPct = pct;
                        statusText = "Завантаження AI " + idx + "/" + total + " (" + pct + "%)...";
                    }
                }
            }
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            throw new IllegalStateException("Cannot rename ONNX model " + dst.getName());
        }
    }

    private static float iou(float[] a, float[] b) {
        float x1 = Math.max(a[0], b[0]);
        float y1 = Math.max(a[1], b[1]);
        float x2 = Math.min(a[2], b[2]);
        float y2 = Math.min(a[3], b[3]);
        float inter = Math.max(0f, x2 - x1) * Math.max(0f, y2 - y1);
        float area = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter;
        return area > 0f ? (inter / area) : 0f;
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
