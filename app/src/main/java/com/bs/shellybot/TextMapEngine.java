package com.bs.shellybot;

import java.util.Arrays;

/**
 * Converts live screen frames into a structured 32x14 ASCII text map ('.' floor, '#' wall,
 * '~' water/acid, '*' bush, 'X' poison gas, 'B' box, 'E' enemy, '@' Shelly) using
 * feet-anchored floor auto-calibration, then runs real A* / Dijkstra pathfinding and
 * wall line-of-sight checks directly on the text map.
 */
public final class TextMapEngine {

    public static final int GW = 32;
    public static final int GH = 14;
    public static final float MAP_X0 = 0.06f;
    public static final float MAP_X1 = 0.94f;
    public static final float MAP_Y0 = 0.11f;
    public static final float MAP_Y1 = 0.89f;

    public static final class SceneText {
        public final char[] grid = new char[GW * GH];
        public int selfGx = GW / 2;
        public int selfGy = GH / 2;
        public boolean calibrated;
        public int floorR;
        public int floorG;
        public int floorB;
        public boolean enemyLos = true;
        public boolean boxLos = true;
        // Latest A* path (up to 64 cell indices) for live radar visualization
        public final int[] lastPath = new int[64];
        public int lastPathLen = 0;

        public char at(int gx, int gy) {
            if (gx < 0 || gx >= GW || gy < 0 || gy >= GH) return '#';
            return grid[gy * GW + gx];
        }

        public float cellCenterNx(int gx) {
            return MAP_X0 + ((gx + 0.5f) / GW) * (MAP_X1 - MAP_X0);
        }

        public float cellCenterNy(int gy) {
            return MAP_Y0 + ((gy + 0.5f) / GH) * (MAP_Y1 - MAP_Y0);
        }

        public int nxToGx(float nx) {
            return clampInt((int) (((nx - MAP_X0) / (MAP_X1 - MAP_X0)) * GW), 0, GW - 1);
        }

        public int nyToGy(float ny) {
            return clampInt((int) (((ny - MAP_Y0) / (MAP_Y1 - MAP_Y0)) * GH), 0, GH - 1);
        }

        public String formatCompactAscii() {
            StringBuilder sb = new StringBuilder(GH * (GW + 1));
            for (int gy = 0; gy < GH; gy++) {
                int off = gy * GW;
                for (int gx = 0; gx < GW; gx++) {
                    sb.append(grid[off + gx]);
                }
                if (gy < GH - 1) sb.append('\n');
            }
            return sb.toString();
        }
    }

    public static final class PathStep {
        public boolean found;
        public float dirX;
        public float dirY;
        public int steps;
        public int targetGx;
        public int targetGy;
    }

    private boolean hasFloorCalib = false;
    private float floorR = 90f;
    private float floorG = 65f;
    private float floorB = 90f;

    private final int[] hist = new int[16 * 16 * 16];
    private final long[] sumR = new long[16 * 16 * 16];
    private final long[] sumG = new long[16 * 16 * 16];
    private final long[] sumB = new long[16 * 16 * 16];

    private final int[] dist = new int[GW * GH];
    private final int[] parent = new int[GW * GH];
    private final boolean[] closed = new boolean[GW * GH];

    public SceneText build(int[] argb, int w, int h, ShellyVision.Observation obs, BotConfig cfg) {
        SceneText st = new SceneText();
        Arrays.fill(st.grid, '.');
        if (argb == null || w < 32 || h < 32) {
            return st;
        }

        calibrateFloorAroundFeet(argb, w, h, obs.selfX, obs.selfY, cfg);
        st.calibrated = hasFloorCalib;
        st.floorR = Math.round(floorR);
        st.floorG = Math.round(floorG);
        st.floorB = Math.round(floorB);

        int fr = st.floorR;
        int fg = st.floorG;
        int fb = st.floorB;

        // Classify every cell on the 32x14 arena text grid
        for (int gy = 0; gy < GH; gy++) {
            float ny0 = MAP_Y0 + (gy / (float) GH) * (MAP_Y1 - MAP_Y0);
            float ny1 = MAP_Y0 + ((gy + 1) / (float) GH) * (MAP_Y1 - MAP_Y0);
            int y0 = clampInt((int) (h * ny0), 0, h - 1);
            int y1 = clampInt((int) (h * ny1), y0 + 1, h);

            for (int gx = 0; gx < GW; gx++) {
                float nx0 = MAP_X0 + (gx / (float) GW) * (MAP_X1 - MAP_X0);
                float nx1 = MAP_X0 + ((gx + 1) / (float) GW) * (MAP_X1 - MAP_X0);
                float cnx = 0.5f * (nx0 + nx1);
                float cny = 0.5f * (ny0 + ny1);

                // HUD buttons occlude walls underneath; mark opaque '#' so A* never routes blindly through hidden walls under joysticks
                if (isHudZone(cnx, cny, cfg)) {
                    st.grid[gy * GW + gx] = '#';
                    continue;
                }

                int x0 = clampInt((int) (w * nx0), 0, w - 1);
                int x1 = clampInt((int) (w * nx1), x0 + 1, w);
                int floorHits = 0;
                int bushHits = 0;
                int waterHits = 0;
                int gasHits = 0;
                int tot = 0;

                for (int y = y0; y < y1; y += 2) {
                    int row = y * w;
                    for (int x = x0; x < x1; x += 2) {
                        tot++;
                        int c = argb[row + x];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;

                        boolean isAcid = g > 185 && r < 72 && b > 35 && b < 115 && (g - r) > 130 && (g - b) > 95;
                        boolean isBlueW = b > g + 22 && b > 150 && r < 95 && (b - r) > 95;
                        boolean isGas = g > 205 && r > 118 && r < 198 && b > 105 && b < 178
                                && (g - r) > 42 && (g - b) > 52;
                        boolean isBush = !isAcid && !isBlueW && !isGas
                                && ShellyVision.isBushPixel(r, g, b, false);

                        if (isGas) {
                            gasHits++;
                        } else if (isAcid || isBlueW) {
                            waterHits++;
                        } else if (isBush) {
                            bushHits++;
                        } else if (hasFloorCalib) {
                            int diff = Math.abs(r - fr) + Math.abs(g - fg) + Math.abs(b - fb);
                            if (diff < 64) {
                                floorHits++;
                            }
                        } else {
                            floorHits++;
                        }
                    }
                }

                char ch = '#';
                if (tot == 0) {
                    ch = '.';
                } else if (gasHits > tot * 0.24f) {
                    ch = 'X';
                } else if (waterHits > tot * 0.20f) {
                    ch = '~';
                } else if (bushHits > tot * 0.24f) {
                    ch = '*';
                } else if (floorHits > tot * 0.28f) {
                    ch = '.';
                }
                st.grid[gy * GW + gx] = ch;
            }
        }

        // Block out-of-bounds decorative border trees/terrain past clamped camera edges
        if (obs.selfX < 0.43f) {
            int cutGx = st.nxToGx(Math.max(MAP_X0, obs.selfX - 0.08f));
            for (int gy = 0; gy < GH; gy++) {
                for (int gx = 0; gx < cutGx; gx++) {
                    if (st.grid[gy * GW + gx] == '*') st.grid[gy * GW + gx] = '#';
                }
            }
        }
        if (obs.selfX > 0.57f) {
            int cutGx = st.nxToGx(Math.min(MAP_X1, obs.selfX + 0.08f));
            for (int gy = 0; gy < GH; gy++) {
                for (int gx = cutGx + 1; gx < GW; gx++) {
                    if (st.grid[gy * GW + gx] == '*') st.grid[gy * GW + gx] = '#';
                }
            }
        }
        if (obs.selfY < 0.42f) {
            int cutGy = st.nyToGy(Math.max(MAP_Y0, obs.selfY - 0.08f));
            for (int gy = 0; gy < cutGy; gy++) {
                for (int gx = 0; gx < GW; gx++) {
                    if (st.grid[gy * GW + gx] == '*') st.grid[gy * GW + gx] = '#';
                }
            }
        }
        if (obs.selfY > 0.58f) {
            int cutGy = st.nyToGy(Math.min(MAP_Y1, obs.selfY + 0.08f));
            for (int gy = cutGy + 1; gy < GH; gy++) {
                for (int gx = 0; gx < GW; gx++) {
                    if (st.grid[gy * GW + gx] == '*') st.grid[gy * GW + gx] = '#';
                }
            }
        }

        // Stamp Shelly '@' and clear her own sprite footprint so her pink jacket never acts as a wall
        st.selfGx = st.nxToGx(obs.selfX);
        st.selfGy = st.nyToGy(obs.selfY);
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int gx = st.selfGx + dx;
                int gy = st.selfGy + dy;
                if (gx >= 0 && gx < GW && gy >= 0 && gy < GH && st.grid[gy * GW + gx] == '#') {
                    // Only clear Shelly's immediate center cell; keep adjacent walls intact!
                    if (dx == 0 && dy == 0) {
                        st.grid[gy * GW + gx] = '.';
                    }
                }
            }
        }
        st.grid[st.selfGy * GW + st.selfGx] = '@';

        // Stamp Power Cube box 'B' and Enemy 'E' (clearing their own sprite cell so A* can reach them)
        int boxGx = -1, boxGy = -1;
        if (obs.hasPowerBox) {
            boxGx = st.nxToGx(obs.boxX);
            boxGy = st.nyToGy(obs.boxY);
            if (!(boxGx == st.selfGx && boxGy == st.selfGy)) {
                st.grid[boxGy * GW + boxGx] = 'B';
            }
            st.boxLos = hasLineOfSight(st, st.selfGx, st.selfGy, boxGx, boxGy);
        }
        if (obs.hasEnemy) {
            int ex = st.nxToGx(obs.enemyX);
            int ey = st.nyToGy(obs.enemyY);
            if (!(ex == st.selfGx && ey == st.selfGy)) {
                st.grid[ey * GW + ex] = 'E';
            }
            st.enemyLos = hasLineOfSight(st, st.selfGx, st.selfGy, ex, ey);
        }

        return st;
    }

    private void calibrateFloorAroundFeet(int[] argb, int w, int h, float selfX, float selfY, BotConfig cfg) {
        Arrays.fill(hist, 0);
        Arrays.fill(sumR, 0L);
        Arrays.fill(sumG, 0L);
        Arrays.fill(sumB, 0L);

        int sx0 = clampInt((int) ((selfX - 0.14f) * w), 16, w - 16);
        int sx1 = clampInt((int) ((selfX + 0.14f) * w), sx0 + 1, w - 15);
        int sy0 = clampInt((int) ((selfY - 0.16f) * h), 16, h - 16);
        int sy1 = clampInt((int) ((selfY + 0.18f) * h), sy0 + 1, h - 15);

        for (int y = sy0; y < sy1; y++) {
            float ny = y / (float) h;
            int row = y * w;
            int rowBelow = Math.min(h - 1, y + 2) * w;
            for (int x = sx0; x < sx1; x++) {
                float nx = x / (float) w;
                if (isHudZone(nx, ny, cfg)) continue;
                float dx = nx - selfX;
                float dy = ny - selfY;
                // Exclude Shelly's own body & neon-green foot ring
                if (Math.abs(dx) < 0.036f && dy > -0.095f && dy < 0.055f) continue;

                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;

                // Exclude acid, blue water, gas, bushes, wooden crates, crimson HP bars
                if (g > 185 && r < 72 && b > 35 && b < 115 && (g - r) > 130) continue;
                if (b > g + 22 && b > 150 && r < 95 && (b - r) > 95) continue;
                if (g > 205 && r > 118 && r < 198 && b > 105 && b < 178 && (g - r) > 42) continue;
                if (ShellyVision.isBushPixel(r, g, b, false)) continue;
                if (r > 185 && g > 105 && g < 182 && b < 135 && (r - g) > 45) continue;
                if (r > 165 && g < 65 && b < 110 && (r - g) > 100) continue;

                // Floor tiles are smooth; 3D walls & edges have higher local gradient
                int c2 = argb[row + Math.min(w - 1, x + 2)];
                int c3 = argb[rowBelow + x];
                int grad = Math.abs(r - ((c2 >> 16) & 0xFF)) + Math.abs(g - ((c2 >> 8) & 0xFF)) + Math.abs(b - (c2 & 0xFF))
                        + Math.abs(r - ((c3 >> 16) & 0xFF)) + Math.abs(g - ((c3 >> 8) & 0xFF)) + Math.abs(b - (c3 & 0xFF));
                if (grad > 24) continue;

                int bin = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
                hist[bin]++;
                sumR[bin] += r;
                sumG[bin] += g;
                sumB[bin] += b;
            }
        }

        int bestBin = -1;
        int bestCnt = 0;
        for (int i = 0; i < hist.length; i++) {
            if (hist[i] > bestCnt) {
                bestCnt = hist[i];
                bestBin = i;
            }
        }
        // Only update floor calibration when we have a solid floor sample (keeps calibration when hiding inside bushes!)
        if (bestBin >= 0 && bestCnt >= 70) {
            float nr = sumR[bestBin] / (float) bestCnt;
            float ng = sumG[bestBin] / (float) bestCnt;
            float nb = sumB[bestBin] / (float) bestCnt;
            if (!hasFloorCalib) {
                floorR = nr;
                floorG = ng;
                floorB = nb;
                hasFloorCalib = true;
            } else {
                floorR = floorR * 0.72f + nr * 0.28f;
                floorG = floorG * 0.72f + ng * 0.28f;
                floorB = floorB * 0.72f + nb * 0.28f;
            }
        }
    }

    /**
     * Dijkstra / A* pathfinding on the 32x14 ASCII text map.
     * Routes cleanly around '#' walls and '~' water with wall-clearance preference.
     * goalMode: 1 = nearest reachable '*' bush, 2 = target coordinate (goalGx, goalGy),
     * 3 = nearest safe open corridor toward map center (for exploration/AFK escape).
     */
    public PathStep findPath(SceneText st, int goalMode, int goalGx, int goalGy, float aspect) {
        PathStep res = new PathStep();
        if (st == null) return res;

        final int N = GW * GH;
        Arrays.fill(dist, Integer.MAX_VALUE);
        Arrays.fill(parent, -1);
        Arrays.fill(closed, false);

        int startIdx = st.selfGy * GW + st.selfGx;
        dist[startIdx] = 0;

        int foundGoal = -1;
        int bestFallback = -1;
        int bestFallbackScore = Integer.MAX_VALUE;

        // 8-directional offsets (4 cardinal + 4 diagonal)
        final int[] dxArr = {1, -1, 0, 0, 1, -1, 1, -1};
        final int[] dyArr = {0, 0, 1, -1, 1, 1, -1, -1};
        final int[] stepCost = {10, 10, 10, 10, 14, 14, 14, 14};

        for (int iter = 0; iter < N; iter++) {
            int u = -1;
            int bestD = Integer.MAX_VALUE;
            for (int i = 0; i < N; i++) {
                if (!closed[i] && dist[i] < bestD) {
                    bestD = dist[i];
                    u = i;
                }
            }
            if (u < 0) break;
            closed[u] = true;

            int ux = u % GW;
            int uy = u / GW;

            if (goalMode == 1) {
                // Nearest reachable bush '*' (preferring an interior bush cell surrounded by '*')
                if (u != startIdx && st.grid[u] == '*' && isRealBushCell(st, ux, uy)) {
                    foundGoal = u;
                    break;
                }
            } else if (goalMode == 2) {
                int manh = Math.abs(ux - goalGx) + Math.abs(uy - goalGy);
                if (manh <= 1) {
                    foundGoal = u;
                    break;
                }
                int score = manh * 25 + bestD / 3;
                if (u != startIdx && score < bestFallbackScore) {
                    bestFallbackScore = score;
                    bestFallback = u;
                }
            } else if (goalMode == 3) {
                // Safe open cell away from gas & close to desired direction (goalGx, goalGy)
                if (u != startIdx && st.grid[u] != 'X') {
                    int hDist = Math.abs(ux - goalGx) + Math.abs(uy - goalGy);
                    int score = hDist * 18 + (hasAdjacentObstacle(st, ux, uy) ? 14 : 0);
                    if (score < bestFallbackScore) {
                        bestFallbackScore = score;
                        bestFallback = u;
                    }
                }
            }

            for (int k = 0; k < 8; k++) {
                int vx = ux + dxArr[k];
                int vy = uy + dyArr[k];
                if (vx < 1 || vx >= GW - 1 || vy < 0 || vy >= GH) continue;
                int v = vy * GW + vx;
                if (closed[v]) continue;

                char cell = st.grid[v];
                boolean isTargetCell = (goalMode == 2 && Math.abs(vx - goalGx) <= 1 && Math.abs(vy - goalGy) <= 1);
                if ((cell == '#' || cell == '~') && !isTargetCell) {
                    continue;
                }
                // Prevent diagonal corner-cutting through solid walls/water
                if (k >= 4) {
                    char c1 = st.grid[uy * GW + vx];
                    char c2 = st.grid[vy * GW + ux];
                    if (c1 == '#' || c1 == '~' || c2 == '#' || c2 == '~') {
                        continue;
                    }
                }

                int extra = 0;
                if (cell == 'X') {
                    extra = 120;
                } else if (hasAdjacentObstacle(st, vx, vy)) {
                    extra = 8; // keep comfortable clearance from walls & water corners
                }
                int nd = bestD + stepCost[k] + extra;
                if (nd < dist[v]) {
                    dist[v] = nd;
                    parent[v] = u;
                }
            }
        }

        int goal = foundGoal >= 0 ? foundGoal : bestFallback;
        if (goal < 0 || goal == startIdx) {
            st.lastPathLen = 0;
            return res;
        }

        // Reconstruct path from start -> goal
        int len = 0;
        int cur = goal;
        int[] rev = new int[GW * GH];
        while (cur >= 0 && cur != startIdx && len < rev.length) {
            rev[len++] = cur;
            cur = parent[cur];
        }
        if (len == 0) {
            st.lastPathLen = 0;
            return res;
        }

        // Store path forward in SceneText for live overlay drawing
        st.lastPathLen = Math.min(len, st.lastPath.length);
        for (int i = 0; i < st.lastPathLen; i++) {
            st.lastPath[i] = rev[len - 1 - i];
        }

        // Aim 2-3 cells ahead along the A* path for smooth corner rounding
        int lookIdx = st.lastPath[Math.min(st.lastPathLen - 1, st.lastPathLen >= 3 ? 2 : 0)];
        int lx = lookIdx % GW;
        int ly = lookIdx / GW;
        float dx = (st.cellCenterNx(lx) - st.cellCenterNx(st.selfGx)) * aspect;
        float dy = st.cellCenterNy(ly) - st.cellCenterNy(st.selfGy);
        float mag = (float) Math.hypot(dx, dy);
        if (mag > 0.001f) {
            res.found = true;
            res.dirX = dx / mag;
            res.dirY = dy / mag;
            res.steps = len;
            res.targetGx = goal % GW;
            res.targetGy = goal / GW;
        }
        return res;
    }

    /**
     * Bresenham raycast on the ASCII text map: '#' walls block Shelly's shotgun,
     * while '~' water and '*' bushes allow shots straight through!
     */
    public static boolean hasLineOfSight(SceneText st, int x0, int y0, int x1, int y1) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        int cx = x0;
        int cy = y0;
        int wallHits = 0;

        boolean targetIsBox = st.at(x1, y1) == 'B';
        while (true) {
            if (!(cx == x0 && cy == y0) && !(cx == x1 && cy == y1)) {
                // Ignore '#' on the Power Cube box's own 1-tile 3D crate border so boxLos stays true when directly in front of a crate!
                boolean ownBoxBorder = targetIsBox && (Math.abs(cx - x1) + Math.abs(cy - y1) <= 1);
                // Any solid '#' wall cell between player and target blocks normal shots (even 1-tile walls right next to us!)
                if (!ownBoxBorder && st.at(cx, cy) == '#') {
                    return false;
                }
            }
            if (cx == x1 && cy == y1) break;
            int e2 = err << 1;
            if (e2 > -dy) {
                err -= dy;
                cx += sx;
            }
            if (e2 < dx) {
                err += dx;
                cy += sy;
            }
        }
        return true;
    }

    private static boolean isRealBushCell(SceneText st, int gx, int gy) {
        int nb = 0;
        if (st.at(gx - 1, gy) == '*') nb++;
        if (st.at(gx + 1, gy) == '*') nb++;
        if (st.at(gx, gy - 1) == '*') nb++;
        if (st.at(gx, gy + 1) == '*') nb++;
        return nb >= 1;
    }

    private static boolean hasAdjacentObstacle(SceneText st, int gx, int gy) {
        char a = st.at(gx - 1, gy);
        char b = st.at(gx + 1, gy);
        char c = st.at(gx, gy - 1);
        char d = st.at(gx, gy + 1);
        return a == '#' || a == '~' || b == '#' || b == '~'
                || c == '#' || c == '~' || d == '#' || d == '~';
    }

    private static boolean isHudZone(float nx, float ny, BotConfig cfg) {
        if (ny < 0.11f || (nx < 0.25f && ny > 0.56f) || (nx > 0.61f && ny > 0.60f)
                || (nx > 0.41f && nx < 0.63f && ny > 0.86f)) {
            return true;
        }
        if (cfg == null) return false;
        if (cfg.overlayNx0 >= -0.05f
                && nx >= cfg.overlayNx0 && nx <= cfg.overlayNx1
                && ny >= cfg.overlayNy0 && ny <= cfg.overlayNy1) {
            return true;
        }
        return cfg.showRadar && cfg.radarHudNx0 >= -0.05f
                && nx >= cfg.radarHudNx0 && nx <= cfg.radarHudNx1
                && ny >= cfg.radarHudNy0 && ny <= cfg.radarHudNy1;
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
