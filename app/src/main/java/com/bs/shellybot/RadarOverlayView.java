package com.bs.shellybot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * Full-transparency AI debug radar & Ukrainian telemetry HUD:
 * - Highlights detected bushes (*), walls (#), water (~), and poison gas (X) right on the arena
 * - Draws live A* path polyline, Shelly 45% (3400/6480) & 100% (680) damage rings, and joystick vector
 * - Simultaneously labels enemy + LOS wall status, Power Cube box, nearest bush, and UI auto-tap targets
 * - Renders a detailed 8-line Ukrainian diagnostic panel explaining everything the bot sees and decides
 */
public final class RadarOverlayView extends View {

    public static final int BOT_VISION_BG_COLOR = 0xFF0B0A14;

    private final Paint selfPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint botBgPaint = new Paint();
    private final Paint floorGridPaint = new Paint();
    private final Paint outerConePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint killZonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pathPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bushPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bushFillPaint = new Paint();
    private final Paint wallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wallFillPaint = new Paint();
    private final Paint waterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint waterFillPaint = new Paint();
    private final Paint gasPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gasFillPaint = new Paint();
    private final Paint enemyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint labelBgPaint = new Paint();
    private final Paint labelTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudBgPaint = new Paint();
    private final Paint hudBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudTitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint asciiTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF coneRect = new RectF();
    private final RectF tmpRect = new RectF();

    private ShellyVision.Observation obs;
    private ShellyBrain.Decision dec;
    private String pylaStatus = "";
    private boolean botActive = false;
    private int screenFullW = 0;
    private int screenFullH = 0;
    private final int[] winLoc = new int[2];

    public RadarOverlayView(Context context) {
        super(context);
        // ALL radar overlay colors use B >= 170 so MediaProjection capture NEVER triggers
        // yellow/green self-HP (B<155), crimson enemy/box HP (B<112), or green bush (B<115)!
        selfPaint.setStyle(Paint.Style.STROKE);
        selfPaint.setStrokeWidth(2.6f);
        selfPaint.setColor(0xDD80E5FF);

        botBgPaint.setStyle(Paint.Style.FILL);
        botBgPaint.setColor(BOT_VISION_BG_COLOR);

        floorGridPaint.setStyle(Paint.Style.STROKE);
        floorGridPaint.setStrokeWidth(1.0f);
        floorGridPaint.setColor(0xFF1C1A2E);

        outerConePaint.setStyle(Paint.Style.STROKE);
        outerConePaint.setStrokeWidth(1.4f);
        outerConePaint.setColor(0x3880E5FF);

        killZonePaint.setStyle(Paint.Style.STROKE);
        killZonePaint.setStrokeWidth(2.0f);
        killZonePaint.setColor(0x8880E5FF);

        pathPaint.setStyle(Paint.Style.STROKE);
        pathPaint.setStrokeWidth(4.0f);
        pathPaint.setColor(0xEE00D8FF);

        bushPaint.setStyle(Paint.Style.STROKE);
        bushPaint.setStrokeWidth(2.0f);
        bushPaint.setColor(0xBB80F0FF);
        bushFillPaint.setStyle(Paint.Style.FILL);
        bushFillPaint.setColor(0x2E00D8FF);

        wallPaint.setStyle(Paint.Style.STROKE);
        wallPaint.setStrokeWidth(1.8f);
        wallPaint.setColor(0xBBCE93D8);
        wallFillPaint.setStyle(Paint.Style.FILL);
        wallFillPaint.setColor(0x3E9C64FF);

        waterPaint.setStyle(Paint.Style.STROKE);
        waterPaint.setStrokeWidth(1.8f);
        waterPaint.setColor(0xBB80D8FF);
        waterFillPaint.setStyle(Paint.Style.FILL);
        waterFillPaint.setColor(0x3640C4FF);

        gasPaint.setStyle(Paint.Style.STROKE);
        gasPaint.setStrokeWidth(2.0f);
        gasPaint.setColor(0xCCE040FB);
        gasFillPaint.setStyle(Paint.Style.FILL);
        gasFillPaint.setColor(0x34E040FB);

        enemyPaint.setStyle(Paint.Style.STROKE);
        enemyPaint.setStrokeWidth(3.0f);
        enemyPaint.setColor(0xEEFF40B0); // B=176 -> never triggers crimson HP pixel scanner!

        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(2.6f);
        boxPaint.setColor(0xEEF3E5F5); // bright lavender-white (B=245 -> never triggers yellow self-HP!)

        labelBgPaint.setStyle(Paint.Style.FILL);
        labelBgPaint.setColor(0xBB0D0A1A);

        labelTextPaint.setColor(0xFFF5F5F5);
        labelTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
        labelTextPaint.setTextSize(19f);

        hudBgPaint.setStyle(Paint.Style.FILL);
        hudBgPaint.setColor(0xCC0D0A1C);

        hudBorderPaint.setStyle(Paint.Style.STROKE);
        hudBorderPaint.setStrokeWidth(1.6f);
        hudBorderPaint.setColor(0xAA7C4DFF);

        hudTitlePaint.setColor(0xFFFFD54F);
        hudTitlePaint.setTypeface(Typeface.DEFAULT_BOLD);
        hudTitlePaint.setTextSize(17f);

        hudLinePaint.setColor(0xFFE0F7FA);
        hudLinePaint.setTypeface(Typeface.MONOSPACE);
        hudLinePaint.setTextSize(15f);

        asciiTextPaint.setColor(0xDD80D8FF);
        asciiTextPaint.setTypeface(Typeface.MONOSPACE);
        asciiTextPaint.setTextSize(13.5f);
    }

    public void updateTelemetry(ShellyVision.Observation obs, ShellyBrain.Decision dec,
                                String pylaStatus, boolean botActive) {
        updateTelemetry(obs, dec, pylaStatus, botActive, 0, 0);
    }

    public void updateTelemetry(ShellyVision.Observation obs, ShellyBrain.Decision dec,
                                String pylaStatus, boolean botActive, int fullW, int fullH) {
        this.obs = obs;
        this.dec = dec;
        this.pylaStatus = pylaStatus != null ? pylaStatus : "";
        this.botActive = botActive;
        this.screenFullW = fullW;
        this.screenFullH = fullH;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth();
        int vh = getHeight();
        if (vw < 50 || vh < 50) return;

        // Align normalized MediaProjection coordinates pixel-for-pixel with physical screen (immune to camera notch shift!)
        getLocationOnScreen(winLoc);
        int w = (screenFullW > 100 && Math.abs(screenFullW - vw) < screenFullW / 2) ? screenFullW : vw;
        int h = (screenFullH > 100 && Math.abs(screenFullH - vh) < screenFullH / 2) ? screenFullH : vh;
        float offX = -winLoc[0];
        float offY = -winLoc[1];

        BotConfig cfg = BotConfig.get();
        ShellyVision.Observation o = this.obs;
        ShellyBrain.Decision d = this.dec;

        if (o == null || o.blindFallback) {
            drawWaitingBanner(canvas, vw, vh, cfg);
            return;
        }

        canvas.save();
        canvas.translate(offX, offY);

        boolean solidBotView = cfg.hideGameBotView;
        if (solidBotView) {
            // Completely hide Brawl Stars and render a crisp 2D top-down schematic of everything the bot perceives!
            canvas.drawRect(0f, 0f, w, h, botBgPaint);
        }

        float sx = o.selfX * w;
        float sy = o.selfY * h;

        // 1..4. Arena terrain, A* route, damage rings, and combat targets (only when actually in a live match!)
        int wallCells = 0;
        int bushCells = 0;
        int waterCells = 0;
        int gasCells = 0;
        if (o.inMatch) {
        if (o.scene != null && o.scene.calibrated) {
            float halfCellW = ((TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0) * w) / (TextMapEngine.GW * 2f) - 1.5f;
            float halfCellH = ((TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0) * h) / (TextMapEngine.GH * 2f) - 1.5f;
            if (solidBotView) {
                wallFillPaint.setColor(0xCC5E35B1);
                bushFillPaint.setColor(0xAA00897B);
                waterFillPaint.setColor(0xBB0277BD);
                gasFillPaint.setColor(0xBB8E24AA);
            } else {
                wallFillPaint.setColor(0x3E9C64FF);
                bushFillPaint.setColor(0x2E00D8FF);
                waterFillPaint.setColor(0x3640C4FF);
                gasFillPaint.setColor(0x34E040FB);
            }
            for (int gy = 0; gy < TextMapEngine.GH; gy++) {
                float cy = o.scene.cellCenterNy(gy) * h;
                int rowOff = gy * TextMapEngine.GW;
                for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                    char ch = o.scene.grid[rowOff + gx];
                    float cx = o.scene.cellCenterNx(gx) * w;
                    if (ch == '.' || ch == '@') {
                        if (solidBotView) {
                            canvas.drawRect(cx - halfCellW, cy - halfCellH, cx + halfCellW, cy + halfCellH, floorGridPaint);
                        }
                        continue;
                    }
                    // Skip drawing markers inside our own left telemetry box
                    if (cfg.radarHudNx0 >= 0f && cx >= cfg.radarHudNx0 * w && cx <= cfg.radarHudNx1 * w
                            && cy >= cfg.radarHudNy0 * h && cy <= cfg.radarHudNy1 * h) {
                        if (ch == '#') wallCells++;
                        else if (ch == '*') bushCells++;
                        else if (ch == '~') waterCells++;
                        else if (ch == 'X') gasCells++;
                        continue;
                    }
                    float x0 = cx - halfCellW;
                    float y0 = cy - halfCellH;
                    float x1 = cx + halfCellW;
                    float y1 = cy + halfCellH;
                    if (ch == '*') {
                        bushCells++;
                        canvas.drawRect(x0, y0, x1, y1, bushFillPaint);
                        canvas.drawRect(x0, y0, x1, y1, bushPaint);
                    } else if (ch == '~') {
                        waterCells++;
                        canvas.drawRect(x0, y0, x1, y1, waterFillPaint);
                        canvas.drawRect(x0, y0, x1, y1, waterPaint);
                    } else if (ch == 'X') {
                        gasCells++;
                        canvas.drawRect(x0, y0, x1, y1, gasFillPaint);
                        canvas.drawLine(x0, y0, x1, y1, gasPaint);
                        canvas.drawLine(x0, y1, x1, y0, gasPaint);
                    } else if (ch == '#') {
                        wallCells++;
                        canvas.drawRect(x0, y0, x1, y1, wallFillPaint);
                        canvas.drawRect(x0, y0, x1, y1, wallPaint);
                    }
                }
            }

            // 2. Live bold green A* route polyline + goal tag
            if (!cfg.dodgeTestMode && o.scene.lastPathLen > 0) {
                float px = sx;
                float py = sy;
                for (int i = 0; i < o.scene.lastPathLen; i++) {
                    int idx = o.scene.lastPath[i];
                    float nx = o.scene.cellCenterNx(idx % TextMapEngine.GW) * w;
                    float ny = o.scene.cellCenterNy(idx / TextMapEngine.GW) * h;
                    canvas.drawLine(px, py, nx, ny, pathPaint);
                    px = nx;
                    py = ny;
                }
                canvas.drawCircle(px, py, 10f, pathPaint);
                drawTag(canvas, "🏁 A* ЦІЛЬ", px - 36f, Math.max(34f, py - 16f), 0xFF80E5FF);
            }
        }

        // 3. Shelly damage rings: outer radar (30% tighter = 0.70x) & inner 45% MAX BURST (3400 / 6480!)
        float baseRx = ShellyVision.CONE_RADIUS_X * w;
        float baseRy = ShellyVision.CONE_RADIUS_Y * h;
        float rx = baseRx * ShellyBrain.OUTER_RADAR_RANGE;
        float ry = baseRy * ShellyBrain.OUTER_RADAR_RANGE;
        coneRect.set(sx - rx, sy - ry, sx + rx, sy + ry);
        canvas.drawOval(coneRect, outerConePaint);

        float krx = baseRx * ShellyBrain.KILL_ZONE_RANGE;
        float kry = baseRy * ShellyBrain.KILL_ZONE_RANGE;
        coneRect.set(sx - krx, sy - kry, sx + krx, sy + kry);
        canvas.drawOval(coneRect, killZonePaint);

        canvas.drawCircle(sx, sy, 22f, selfPaint);

        if (o.inPoisonGas) {
            drawTag(canvas, "☠ ТИ В ЯДІ!", sx - 52f, Math.max(36f, sy - 46f), 0xFFEA80FC);
        } else if (o.inBush) {
            drawTag(canvas, "🌿 В КУЩІ", sx - 44f, Math.max(36f, sy - 46f), 0xFF80F0FF);
        }

        // Joystick movement vector arrow
        if (d != null && d.active && Math.hypot(d.moveX, d.moveY) > 0.08f) {
            float ex = sx + d.moveX * 92f;
            float ey = sy + d.moveY * 92f;
            canvas.drawLine(sx, sy, ex, ey, selfPaint);
            canvas.drawCircle(ex, ey, 5f, selfPaint);
        }

        // 4. Draw ALL detected targets simultaneously (skip non-bullet targets in dodge test mode)
        if (!cfg.dodgeTestMode) {
        if (o.hasBush && !o.inBush) {
            float gx = o.bushX * w;
            float gy = o.bushY * h;
            canvas.drawCircle(gx, gy, 16f, bushPaint);
            canvas.drawLine(sx, sy, gx, gy, bushPaint);
            int bPct = Math.round(o.bushRange * 100f);
            drawTag(canvas, "🌿 КУЩ " + bPct + "%", gx - 48f, Math.max(34f, gy - 20f), 0xFF80F0FF);
        }

        if (o.hasPowerCube) {
            float cx = o.cubeX * w;
            float cy = o.cubeY * h;
            canvas.drawCircle(cx, cy, 15f, pathPaint);
            canvas.drawLine(sx, sy, cx, cy, pathPaint);
            int cpct = Math.round(o.cubeRange * 100f);
            drawTag(canvas, "🟢 КУБ " + cpct + "%", cx - 48f, Math.max(34f, cy - 20f), 0xFF80F0FF);
        }

        if (o.hasPowerBox) {
            float bx = o.boxX * w;
            float by = o.boxY * h;
            canvas.drawRect(bx - 16f, by - 16f, bx + 16f, by + 16f, boxPaint);
            canvas.drawLine(sx, sy, bx, by, boxPaint);
            int pct = Math.round(o.boxRange * 100f);
            boolean los = o.scene == null || o.scene.boxLos;
            drawTag(canvas, "📦 БАНКА " + pct + "%" + (los ? "" : " [СТІНА]"),
                    bx - 64f, Math.max(34f, by - 22f), 0xFFF3E5F5);
        }

        if (o.hasEnemy) {
            float ex = o.enemyX * w;
            float ey = o.enemyY * h;
            canvas.drawCircle(ex, ey, 22f, enemyPaint);
            boolean los = o.scene == null || o.scene.enemyLos;
            canvas.drawLine(sx, sy, ex, ey, los ? enemyPaint : wallPaint);
            int pct = Math.round(o.enemyRange * 100f);
            String dmgZone = o.enemyRange <= ShellyBrain.KILL_ZONE_RANGE ? "MAX 3400!"
                    : (o.enemyRange <= ShellyBrain.MID_DAMAGE_RANGE ? "2040" : "чіп 680");
            String losTag = los ? "✅" : "🧱СТІНА";
            drawTag(canvas, "🎯 ВОРОГ " + pct + "% (" + dmgZone + " " + losTag + ")",
                    ex - 95f, Math.max(34f, ey - 26f), 0xFFFF80D5);
        }
        } // end if (!cfg.dodgeTestMode)

        if (o.hasThreat) {
            float tx = o.threatX * w;
            float ty = o.threatY * h;
            canvas.drawCircle(tx, ty, 14f, gasPaint);
            drawTag(canvas, "⚡ КУЛЯ!", tx - 38f, Math.max(34f, ty - 18f), 0xFFEA80FC);
        }
        } // end if (o.inMatch)

        if (o.hasExitBtn) {
            drawTag(canvas, "🔘 ВИЙТИ", o.exitBtnX * w - 45f, o.exitBtnY * h - 18f, 0xFF80D8FF);
        } else if (o.hasLobbyPlayBtn) {
            drawTag(canvas, "🔘 ГРАТИ", o.playBtnX * w - 45f, o.playBtnY * h - 18f, 0xFFF3E5F5);
        }

        // 5. Top-center live ACTION banner + Detailed Ukrainian Telemetry Panel (top-left, exported to cfg.radarHudNx0..Ny1!)
        String bannerAction = (d != null && d.status != null) ? d.status : (o.inMatch ? "Аналіз" : "Поза боєм");
        String bannerMove = (d != null && Math.hypot(d.moveX, d.moveY) > 0.08f)
                ? arrowForVector(d.moveX, d.moveY) : "⏹";
        String bannerFire = (d != null)
                ? (d.fireSuper ? "💥УЛЬТА" : (d.tapHyper ? "🟣ГІПЕР" : (d.tapGadget ? "🟢ГАДЖЕТ"
                : (d.spamAttack ? "💥СПАМ" : (d.fireAttack ? "🔫АТАКА" : (d.tapPlayAgain ? "🔘UI" : "—"))))))
                : "—";
        drawTag(canvas, "⚡ " + bannerAction + " | " + bannerMove + " | " + bannerFire,
                w * 0.50f - 140f, Math.max(48f, h * 0.145f), 0xFFF3E5F5);

        drawTelemetryPanel(canvas, w, h, cfg, o, d, wallCells, bushCells, waterCells, gasCells);
        if (solidBotView) {
            drawTag(canvas, "🕶 ОЧИМА БОТА | 🟣 Стіна  💠 Кущ  🔵 Вода  🟪 Яд  🎯 Ворог  📦 Банка  🟢 Куб",
                    w * 0.50f - 310f, h - 18f, 0xFFCFD8DC);
        }
        canvas.restore();
    }

    private void drawWaitingBanner(Canvas canvas, int w, int h, BotConfig cfg) {
        float boxX = 14f;
        float boxY = h * 0.12f;
        float boxW = Math.min(w * 0.44f, 470f);
        float boxH = 68f;
        tmpRect.set(boxX, boxY, boxX + boxW, boxY + boxH);
        canvas.drawRoundRect(tmpRect, 10f, 10f, hudBgPaint);
        canvas.drawRoundRect(tmpRect, 10f, 10f, hudBorderPaint);
        canvas.drawText("👁 РАДАР ШЕЛЛІ | " + (pylaStatus.isEmpty() ? "Очікування кадру..." : pylaStatus),
                boxX + 10f, boxY + 24f, hudTitlePaint);
        canvas.drawText("Увімкни захоплення екрана в додатку, щоб бачити карту й кущі",
                boxX + 10f, boxY + 48f, hudLinePaint);
        exportHudBounds(cfg, boxX, boxY, boxX + boxW, boxY + boxH, w, h);
    }

    private void drawTelemetryPanel(Canvas canvas, int w, int h, BotConfig cfg,
                                    ShellyVision.Observation o, ShellyBrain.Decision d,
                                    int wallCells, int bushCells, int waterCells, int gasCells) {
        boolean showAscii = cfg.showAsciiMap && o.scene != null && o.scene.calibrated;
        String aiLine = o.pylaAiActive
                ? ("🧠 " + pylaStatus + " (" + o.pylaInferMs + "мс: e=" + o.pylaEntMs + " k=" + o.pylaElemMs + " t=" + o.pylaTileMs + ")")
                : ("🧠 ЗІР: Колірний A* (" + (pylaStatus.isEmpty() ? "fallback" : pylaStatus) + ")");

        String modeTag = botActive ? "▶ ГРАЄ" : "⏸ ОГЛЯД";
        String statusStr = (d != null && d.status != null) ? d.status : (o.inMatch ? "Аналіз" : "Поза боєм");
        String line2 = "🎮 " + modeTag + " [" + cfg.mode.name() + "] → " + statusStr;

        int hpPct = Math.round(o.selfHp * 100f);
        String line3 = "🧍 ТИ: ХП ~" + hpPct + "% | Патр:" + o.ammoCount + "/3"
                + " | Ульта:" + (o.superReady ? "✅" : "—")
                + " Гадж:" + (o.gadgetReady ? "✅" : "—")
                + " Гіп:" + (o.hyperReady ? "✅" : "—");

        String nearBushStr = o.inBush ? "0% (ТИ ВСЕРЕДИНІ!)"
                : (o.hasBush ? (Math.round(o.bushRange * 100f) + "%") : "немає");
        String line4 = "🌿 КУЩІ: В кущі:" + (o.inBush ? "ТАК ✅" : "НІ")
                + " | Тайлів(*):" + bushCells + " | Найбл:" + nearBushStr;

        String line5 = "🗺 КАРТА: Стіни(#):" + wallCells
                + " | Вода(~):" + waterCells
                + " | Яд(X):" + gasCells + (o.inPoisonGas ? " [У ЯДІ!]" : "");

        String enemyStr;
        if (o.hasEnemy) {
            boolean los = o.scene == null || o.scene.enemyLos;
            enemyStr = Math.round(o.enemyRange * 100f) + "% | Простріл: " + (los ? "ЧИСТО ✅" : "ЗА СТІНОЮ 🧱");
        } else {
            enemyStr = "немає в полі зору";
        }
        String line6 = "🎯 ВОРОГ: " + enemyStr;

        String boxStr;
        if (o.hasPowerBox) {
            boolean blos = o.scene == null || o.scene.boxLos;
            boxStr = Math.round(o.boxRange * 100f) + "% | Простріл: " + (blos ? "ЧИСТО ✅" : "ЗА СТІНОЮ 🧱");
        } else {
            boxStr = "немає поруч";
        }
        String cubeStr = o.hasPowerCube ? (" | 🟢 КУБ: " + Math.round(o.cubeRange * 100f) + "%") : "";
        String line7 = "📦 БАНКА: " + boxStr + cubeStr;

        int pathSteps = (o.scene != null) ? o.scene.lastPathLen : 0;
        String fireAct = "мовчить";
        if (d != null) {
            if (d.tapHyper) fireAct = "🟣 ГІПЕР";
            else if (d.tapGadget) fireAct = "🟢 ГАДЖЕТ";
            else if (d.fireSuper) fireAct = "💥 УЛЬТА 6480!";
            else if (d.spamAttack) fireAct = "💥 СПАМ БАНКИ!";
            else if (d.fireAttack) fireAct = (d.autoTapAim ? "🔫 АВТО-АТАКА" : "🔫 СВАЙП-АТАКА");
            else if (d.tapPlayAgain) fireAct = "🔘 ТАП КНОПКИ UI";
        }
        String moveAct = (d != null && Math.hypot(d.moveX, d.moveY) > 0.08f)
                ? String.format("(%.1f, %.1f)", d.moveX, d.moveY) : "стоїть";
        String line8 = "🧭 A*: " + (pathSteps > 0 ? (pathSteps + " кр.") : "прямо")
                + " | Рух:" + moveAct + " | Вогонь:" + fireAct;

        String[] lines = {line2, line3, line4, line5, line6, line7, line8};

        float boxX = 12f;
        float boxY = h * 0.115f;
        float lineH = 18.5f;
        float asciiLineH = 14.5f;
        float maxW = hudTitlePaint.measureText(aiLine);
        for (String s : lines) {
            float tw = hudLinePaint.measureText(s);
            if (tw > maxW) maxW = tw;
        }
        float boxW = Math.min(w * 0.50f, maxW + 20f);
        float boxH = 26f + lines.length * lineH + (showAscii ? (10f + TextMapEngine.GH * asciiLineH) : 6f);

        tmpRect.set(boxX, boxY, boxX + boxW, boxY + boxH);
        canvas.drawRoundRect(tmpRect, 10f, 10f, hudBgPaint);
        canvas.drawRoundRect(tmpRect, 10f, 10f, hudBorderPaint);

        // Export exact normalized panel bounds so ShellyVision masks this telemetry panel completely
        exportHudBounds(cfg, boxX, boxY, boxX + boxW, boxY + boxH, w, h);

        float ty = boxY + 20f;
        canvas.drawText(aiLine, boxX + 9f, ty, hudTitlePaint);
        for (String s : lines) {
            ty += lineH;
            canvas.drawText(s, boxX + 9f, ty, hudLinePaint);
        }

        if (showAscii) {
            ty += 6f;
            for (int gy = 0; gy < TextMapEngine.GH; gy++) {
                ty += asciiLineH;
                String row = new String(o.scene.grid, gy * TextMapEngine.GW, TextMapEngine.GW);
                canvas.drawText(row, boxX + 9f, ty, asciiTextPaint);
            }
        }
    }

    private static String arrowForVector(float dx, float dy) {
        double ang = Math.atan2(dy, dx);
        if (ang >= -0.39 && ang < 0.39) return "➡";
        if (ang >= 0.39 && ang < 1.18) return "↘";
        if (ang >= 1.18 && ang < 1.96) return "⬇";
        if (ang >= 1.96 && ang < 2.75) return "↙";
        if (ang >= -1.18 && ang < -0.39) return "↗";
        if (ang >= -1.96 && ang < -1.18) return "⬆";
        if (ang >= -2.75 && ang < -1.96) return "↖";
        return "⬅";
    }

    private void drawTag(Canvas canvas, String text, float x, float y, int color) {
        float tw = labelTextPaint.measureText(text);
        float bx = Math.max(6f, Math.min(getWidth() - tw - 14f, x));
        float by = Math.max(24f, Math.min(getHeight() - 10f, y));
        tmpRect.set(bx - 5f, by - 17f, bx + tw + 5f, by + 5f);
        canvas.drawRoundRect(tmpRect, 6f, 6f, labelBgPaint);
        labelTextPaint.setColor(color);
        canvas.drawText(text, bx, by, labelTextPaint);
    }

    private static void exportHudBounds(BotConfig cfg, float x0, float y0, float x1, float y1, int w, int h) {
        if (cfg == null || w <= 0 || h <= 0) return;
        cfg.radarHudNx0 = Math.max(0f, (x0 - 4f) / w);
        cfg.radarHudNy0 = Math.max(0f, (y0 - 4f) / h);
        cfg.radarHudNx1 = Math.min(1f, (x1 + 4f) / w);
        cfg.radarHudNy1 = Math.min(1f, (y1 + 4f) / h);
    }
}
