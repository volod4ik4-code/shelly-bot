package com.bs.shellybot;

/**
 * Trained on exact measured Shelly damage falloff from 1280x590 gameplay video:
 * - Far tip (0.72..0.99 cone): ~680-720 dmg (1 pellet) -> chip ONLY with 3rd shell to charge Super, never dump magazine!
 * - Mid range (0.43..0.72 cone): ~2040 dmg (3 pellets) -> close gap diagonally into point-blank while saving burst shells.
 * - Point-blank kill zone (<=0.42 cone): 3400 dmg Attack (5 pellets) & 6480 dmg Super (9 pellets + instant Super chain)!
 */
public final class ShellyBrain {

    public static final float KILL_ZONE_RANGE = 0.45f;
    public static final float MID_DAMAGE_RANGE = 0.62f;
    public static final float OUTER_RADAR_RANGE = 0.70f; // 30% smaller outer radar ring

    public static final class Decision {
        public boolean active;
        public boolean longHoldMove;
        public boolean closeCombatMove;
        public boolean afkMicroNudge;
        public float moveX;
        public float moveY;

        public boolean tapHyper;
        public float hyperX;
        public float hyperY;

        public boolean tapGadget;
        public float gadgetX;
        public float gadgetY;

        public boolean fireSuper;
        public float superX;
        public float superY;

        public boolean fireAttack;
        public boolean spamAttack;
        public boolean autoTapAim;
        public float aimDx;
        public float aimDy;

        public boolean tapPlayAgain;
        public float playAgainX;
        public float playAgainY;

        public String status;

        public static Decision idle(String status) {
            Decision d = new Decision();
            d.active = false;
            d.status = status;
            return d;
        }
    }

    private final TextMapEngine pathfinder = new TextMapEngine();

    private float virtualAmmo = 3.0f;
    private long lastTickMs = 0L;
    private long lastFireMs = 0L;
    private long lastFarPokeMs = 0L;
    private long lastGadgetMs = 0L;
    private long gadgetActiveUntilMs = 0L;
    private long lastHyperMs = 0L;
    private long hyperActiveUntilMs = 0L;
    private long lastPlayAgainTapMs = 0L;
    private long lastBlindSuperMs = 0L;

    private int strafeSign = 1;
    private long nextStrafeFlipMs = 0L;

    private int dodgeSign = 1;
    private long dodgeLockUntilMs = 0L;

    private float roamAngle = -1.25f;
    private long nextRoamChangeMs = 0L;

    private int stuckTicks = 0;
    private int consecutiveStucks = 0;
    private long lastStuckMs = 0L;
    private long unstuckUntilMs = 0L;
    private int unstuckSign = 1;
    private float unstuckHeadingX = 0f;
    private float unstuckHeadingY = 0f;
    private float lastMoveX = 0f;
    private float lastMoveY = 0f;
    private boolean commandedMoveLastTick = false;
    private float prevSelfX = 0.50f;
    private float prevSelfY = 0.50f;
    private long boxStickUntilMs = 0L;
    private long bushHoldUntilMs = 0L;
    private long lastAfkNudgeMs = 0L;
    private int afkNudgeSign = 1;
    private boolean lowHpHealHold = false;

    public Decision decide(ShellyVision.Observation obs, BotConfig cfg, float screenAspect, long nowMs) {
        if (!cfg.botEnabled) {
            commandedMoveLastTick = false;
            return Decision.idle("Пауза");
        }

        float aspect = (screenAspect > 1.1f && screenAspect < 3.0f) ? screenAspect : 2.17f;

        if (!obs.blindFallback && obs.inMatchmaking) {
            commandedMoveLastTick = false;
            return Decision.idle("Пошук гравців...");
        }

        if (!obs.blindFallback && obs.hasLobbyPlayBtn) {
            commandedMoveLastTick = false;
            if (cfg.autoPlayAgain && (nowMs - lastPlayAgainTapMs) > 1800L) {
                lastPlayAgainTapMs = nowMs;
                Decision pd = new Decision();
                pd.active = true;
                pd.tapPlayAgain = true;
                pd.playAgainX = obs.playBtnX;
                pd.playAgainY = obs.playBtnY;
                pd.status = "Грати знову...";
                return pd;
            }
            if (cfg.autoDetectMatch || cfg.autoPlayAgain) {
                return Decision.idle("Очікування матчу");
            }
        }

        // Dead in Showdown: tap bottom "Вийти"/"Выйти" button every 950ms until lobby/yellow Play Again appears
        if (!obs.blindFallback && obs.hasExitBtn) {
            commandedMoveLastTick = false;
            if (cfg.autoPlayAgain && (nowMs - lastPlayAgainTapMs) > 950L) {
                lastPlayAgainTapMs = nowMs;
                Decision ed = new Decision();
                ed.active = true;
                ed.tapPlayAgain = true;
                ed.playAgainX = obs.exitBtnX;
                ed.playAgainY = obs.exitBtnY;
                ed.status = "Вихід із ШД...";
                return ed;
            }
            return Decision.idle("Вихід із ШД...");
        }

        if (cfg.autoDetectMatch && !obs.blindFallback && !obs.inMatch) {
            commandedMoveLastTick = false;
            return Decision.idle("Завантаження...");
        }

        float dtSec = lastTickMs == 0L ? 0.14f : Math.min(0.6f, Math.max(0.03f, (nowMs - lastTickMs) / 1000f));
        lastTickMs = nowMs;
        virtualAmmo = Math.min(3.0f, virtualAmmo + dtSec / 1.5f);

        if (nowMs >= nextStrafeFlipMs) {
            strafeSign = -strafeSign;
            nextStrafeFlipMs = nowMs + (cfg.highDodge ? 1150L : 1550L);
        }

        if (obs.blindFallback) {
            return decideBlindFallback(cfg, nowMs);
        }

        float selfShift = (float) Math.hypot(obs.selfX - prevSelfX, obs.selfY - prevSelfY);
        prevSelfX = obs.selfX;
        prevSelfY = obs.selfY;

        // Low-HP passive healing discipline (<50% HP -> hold fire in outer 2nd ring >45% until HP recovers to >=75%!)
        // Critical low-HP (<30% HP): complete ceasefire + retreat away from all enemies so passive regen kicks in!
        boolean criticalLowHp = obs.selfHp < 0.30f;
        if (obs.selfHp < 0.50f) {
            lowHpHealHold = true;
        } else if (obs.selfHp >= 0.75f) {
            lowHpHealHold = false;
        }

        boolean enemyInRadar = obs.hasEnemy && obs.enemyRange <= OUTER_RADAR_RANGE + 0.05f;
        boolean allowBoxFarm = cfg.mode != BotConfig.Mode.AFK;
        // Never dive past closer enemies or at low HP under fire to grab a distant Power Cube!
        boolean safeForCube = !obs.hasEnemy
                || (obs.enemyRange > 0.95f && obs.cubeRange < obs.enemyRange - 0.15f)
                || (obs.cubeRange <= 0.45f && obs.enemyRange > 0.65f && obs.selfHp >= 0.55f);
        boolean pickupCubeNow = allowBoxFarm && obs.hasPowerCube && !obs.inPoisonGas
                && obs.cubeRange <= 2.50f && safeForCube;
        if (pickupCubeNow) {
            boxStickUntilMs = 0L; // crate broke and dropped a green cube -> grab it immediately!
        }
        boolean boxClearLos = obs.scene == null || !obs.scene.calibrated || obs.scene.boxLos;
        boolean boxVisibleClose = allowBoxFarm && !pickupCubeNow && !enemyInRadar && obs.hasPowerBox
                && !obs.inPoisonGas && obs.boxRange <= 0.56f && boxClearLos;
        if (boxVisibleClose) {
            boxStickUntilMs = nowMs + 650L;
        }
        boolean boxStickySpam = allowBoxFarm && !pickupCubeNow && !enemyInRadar && !obs.inPoisonGas && nowMs < boxStickUntilMs;
        boolean spammingCloseBox = boxVisibleClose || boxStickySpam;

        if (obs.inBush && (cfg.mode == BotConfig.Mode.AFK || cfg.mode == BotConfig.Mode.AMBUSH)) {
            bushHoldUntilMs = nowMs + 1400L;
            unstuckUntilMs = 0L;
        }
        boolean sittingInBush = (cfg.mode == BotConfig.Mode.AFK || cfg.mode == BotConfig.Mode.AMBUSH)
                && (obs.inBush || nowMs < bushHoldUntilMs)
                && !obs.inPoisonGas
                && (!obs.hasEnemy || obs.enemyRange > 0.62f);

        if (commandedMoveLastTick && !spammingCloseBox && !sittingInBush) {
            boolean actuallyMoved = obs.cameraMoved || selfShift >= 0.014f || obs.arenaMotion >= 9.0f;
            if (!actuallyMoved) {
                stuckTicks++;
            } else {
                stuckTicks = 0;
            }
            // Wait ~6 continuous ticks (~550-650ms) before triggering unstuck so short 85ms steps never false-trigger!
            if (stuckTicks >= 6 && nowMs > unstuckUntilMs) {
                if ((nowMs - lastStuckMs) < 4200L) {
                    consecutiveStucks++;
                } else {
                    consecutiveStucks = 0;
                }
                lastStuckMs = nowMs;
                float bx = Math.hypot(lastMoveX, lastMoveY) > 0.1f ? lastMoveX : (float) Math.cos(roamAngle);
                float by = Math.hypot(lastMoveX, lastMoveY) > 0.1f ? lastMoveY : (float) Math.sin(roamAngle);
                float baseAng = (float) Math.atan2(by, bx);
                int step = consecutiveStucks % 3;
                float deltaAng = (step == 0) ? (1.66f * unstuckSign)
                        : (step == 1 ? (-1.66f * unstuckSign) : (2.70f * unstuckSign));
                if (step == 2) {
                    unstuckSign = -unstuckSign;
                }
                float escAng = baseAng + deltaAng;
                unstuckHeadingX = (float) Math.cos(escAng);
                unstuckHeadingY = (float) Math.sin(escAng);
                roamAngle = escAng;
                unstuckUntilMs = nowMs + 650L;
                stuckTicks = 0;
            }
        } else {
            stuckTicks = 0;
        }

        Decision d = new Decision();
        d.active = true;
        d.superX = obs.liveSuperX;
        d.superY = obs.liveSuperY;
        d.hyperX = obs.liveHyperX;
        d.hyperY = obs.liveHyperY;
        d.gadgetX = obs.liveGadgetX;
        d.gadgetY = obs.liveGadgetY;

        boolean hyperActive = nowMs < hyperActiveUntilMs;
        boolean gadgetActive = nowMs < gadgetActiveUntilMs;

        float mx;
        float my;
        String stateLabel;

        if (criticalLowHp && obs.hasEnemy) {
            float rx = -obs.enemyDx * aspect;
            float ry = -obs.enemyDy;
            if (obs.scene != null && obs.scene.calibrated && pickFirstUnblockedPylaMove(obs.scene, rx, ry, d)) {
                mx = d.moveX;
                my = d.moveY;
            } else {
                setRetreatVector(obs, aspect, d);
                mx = d.moveX;
                my = d.moveY;
            }
            d.longHoldMove = true;
            stateLabel = "🏃 Відхід (<30% ХП, не стріляю)";
        } else if (obs.hasThreat && !spammingCloseBox && !sittingInBush) {
            float tpx = obs.threatDx * aspect;
            float tpy = obs.threatDy;
            if (nowMs > dodgeLockUntilMs) {
                float perpX = -tpy;
                float perpY = tpx;
                float scorePlus = perpX * obs.hazardPushX + perpY * obs.hazardPushY
                        + perpX * (0.50f - obs.selfX) + perpY * (0.50f - obs.selfY);
                dodgeSign = scorePlus >= 0f ? 1 : -1;
                dodgeLockUntilMs = nowMs + 480L;
            }
            // If healthy and close to enemy, dodge diagonally TOWARD point-blank 3400-dmg zone instead of away!
            float radialBias = (obs.hasEnemy && obs.selfHp > 0.45f && obs.enemyRange < 0.85f) ? 0.25f : -0.28f;
            mx = -tpy * dodgeSign + tpx * radialBias;
            my = tpx * dodgeSign + tpy * radialBias;
            d.longHoldMove = false;
            stateLabel = "Ухиляння!";
        } else if (pickupCubeNow) {
            stateLabel = applyPowerCubePickupMove(obs, aspect, d);
            mx = d.moveX;
            my = d.moveY;
        } else if (spammingCloseBox && (!obs.hasPowerBox || obs.boxRange <= 0.44f)) {
            mx = 0f;
            my = 0f;
            d.longHoldMove = false;
            stateLabel = "💥 СПАМ БАНКИ!";
        } else if (allowBoxFarm && !enemyInRadar && obs.hasPowerBox && !obs.inPoisonGas
                && (obs.boxRange <= 1.45f || (boxClearLos && obs.boxRange <= 2.20f))) {
            stateLabel = applyPowerBoxFarmMove(obs, aspect, d);
            mx = d.moveX;
            my = d.moveY;
        } else {
            switch (cfg.mode) {
                case RUSH:
                    stateLabel = computeRushMove(obs, cfg, aspect, hyperActive, nowMs, d);
                    break;
                case AMBUSH:
                    stateLabel = computeAmbushMove(obs, cfg, aspect, hyperActive, nowMs, d);
                    break;
                case SURVIVAL:
                    stateLabel = computeSurvivalMove(obs, cfg, aspect, nowMs, d);
                    break;
                case AFK:
                    stateLabel = computeAfkBushMove(obs, cfg, aspect, hyperActive, nowMs, d);
                    break;
                case PYLA_AI:
                    stateLabel = computePylaAiMove(obs, aspect, nowMs, d);
                    break;
                case BALANCED:
                default:
                    stateLabel = computeBalancedMove(obs, cfg, aspect, hyperActive, gadgetActive, nowMs, d);
                    break;
            }
            mx = d.moveX;
            my = d.moveY;
        }

        // 1. Impassable blue water & green acid river shoreline sliding (skip when A* already routed around '~' on the text map!)
        boolean aStarGuided = obs.scene != null && obs.scene.calibrated && obs.scene.lastPathLen > 0;
        double watMag = Math.hypot(obs.waterPushX, obs.waterPushY);
        if (!spammingCloseBox && !sittingInBush && !aStarGuided && !obs.inPoisonGas && watMag > 0.06f) {
            float wx = obs.waterPushX * aspect;
            float wy = obs.waterPushY;
            float wLen = Math.max(0.001f, (float) Math.hypot(wx, wy));
            float wnx = wx / wLen;
            float wny = wy / wLen;
            float mLen = (float) Math.hypot(mx, my);
            if (mLen > 0.08f) {
                float mnx = mx / mLen;
                float mny = my / mLen;
                float dotInto = mnx * wnx + mny * wny;
                if (dotInto < 0.20f) {
                    float tx = -wny;
                    float ty = wnx;
                    float dotT = mnx * tx + mny * ty;
                    float slideSign = Math.abs(dotT) >= 0.15f ? (dotT >= 0f ? 1f : -1f) : (float) unstuckSign;
                    mx = tx * slideSign * 0.85f + wnx * 0.45f;
                    my = ty * slideSign * 0.85f + wny * 0.45f;
                    d.longHoldMove = false;
                    if (!obs.hasEnemy && !obs.hasPowerBox) stateLabel = "Обхід води";
                }
            } else if (watMag > 0.35f) {
                mx = wnx;
                my = wny;
                d.longHoldMove = false;
            }
        }

        // 2. Poison gas escape: route via A* around walls/acid-canals to the safest open cell instead of ramming into a wall!
        double hazMag = Math.hypot(obs.hazardPushX, obs.hazardPushY);
        if (obs.inPoisonGas || hazMag > (sittingInBush ? 0.58f : 0.45f)) {
            boolean routedGas = false;
            if (obs.scene != null && obs.scene.calibrated) {
                TextMapEngine.PathStep gasPs = findGasEscapePath(obs, aspect);
                if (gasPs != null && gasPs.found) {
                    mx = gasPs.dirX;
                    my = gasPs.dirY;
                    d.longHoldMove = false;
                    routedGas = true;
                }
            }
            if (!routedGas) {
                mx = (obs.hazardPushX * aspect) * 1.65f + mx * 0.20f;
                my = obs.hazardPushY * 1.65f + my * 0.20f;
                d.longHoldMove = true;
            }
            d.afkMicroNudge = false;
            stateLabel = routedGas ? "A* вихід із газу!" : "Вихід із газу!";
        } else if (!spammingCloseBox && !sittingInBush && !aStarGuided && hazMag > 0.08f) {
            mx = mx * 0.65f + (obs.hazardPushX * aspect) * 0.95f;
            my = my * 0.65f + obs.hazardPushY * 0.95f;
            if (!obs.hasEnemy && !obs.hasPowerBox) stateLabel = "Обхід газу";
        }

        // 3. Locked wall/water unstuck heading (breaks out of corners & walls even during gas escape; never drags AFK/Ambush out of a bush!)
        if (nowMs < unstuckUntilMs && !spammingCloseBox && !sittingInBush) {
            mx = unstuckHeadingX;
            my = unstuckHeadingY;
            d.longHoldMove = false;
            stateLabel = "Обхід стіни";
        }

        float moveMag = (float) Math.hypot(mx, my);
        if (moveMag > 0.08f) {
            d.moveX = mx / moveMag;
            d.moveY = my / moveMag;
            lastMoveX = d.moveX;
            lastMoveY = d.moveY;
            commandedMoveLastTick = true;
        } else {
            d.moveX = 0f;
            d.moveY = 0f;
            commandedMoveLastTick = false;
        }

        d.closeCombatMove = d.closeCombatMove || (!criticalLowHp && obs.hasEnemy && obs.enemyRange <= 0.55f);
        if (!criticalLowHp) {
            if (cfg.mode == BotConfig.Mode.PYLA_AI) {
                evaluatePylaAiFire(obs, cfg, aspect, spammingCloseBox, nowMs, d);
            } else {
                evaluateShellyDamageCurveFire(obs, cfg, aspect, hyperActive, gadgetActive, spammingCloseBox, nowMs, d);
            }
        }

        if (d.tapHyper) {
            stateLabel = "🟣 ГІПЕРЗАРЯД!";
        } else if (d.tapGadget) {
            stateLabel = "🟢 ГАДЖЕТ!";
        } else if (d.fireSuper) {
            stateLabel = "💥 УЛЬТА ВПРИТУЛ (6480)!";
        } else if (d.fireAttack && !obs.hasThreat) {
            if (d.spamAttack) {
                stateLabel = "💥 СПАМ БАНКИ!";
            } else if (!enemyInRadar && obs.hasPowerBox) {
                stateLabel = "Ламаю банку (3400)!";
            } else {
                stateLabel = obs.enemyRange <= KILL_ZONE_RANGE ? "💥 ВПРИТУЛ (3400)!" :
                        (gadgetActive ? "Снайп-гаджет" : "Чіп на Ульту");
            }
        } else if (lowHpHealHold && obs.hasEnemy && obs.enemyRange > KILL_ZONE_RANGE && obs.enemyRange <= 1.35f) {
            stateLabel = "💚 Хіл (<50% ХП, не стріляю)";
        }
        d.status = stateLabel;
        return d;
    }

    private String computeRushMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                   boolean hyperActive, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            if (obs.selfHp < 0.20f && !obs.superReady && !hyperActive && obs.ammoCount == 0) {
                setRetreatVector(obs, aspect, out);
                out.longHoldMove = true;
                return "Відступ (0 патр.)";
            }
            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;

            // Drive all the way into <=0.28 point-blank ring; route via A* around walls/water when >0.36 or blocked!
            if (obs.enemyRange > 0.28f) {
                if (obs.scene != null && obs.scene.calibrated && (!obs.scene.enemyLos || obs.enemyRange > 0.42f)) {
                    TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 2,
                            obs.scene.nxToGx(obs.enemyX), obs.scene.nyToGy(obs.enemyY), aspect);
                    if (ps.found) {
                        out.moveX = ps.dirX;
                        out.moveY = ps.dirY;
                        out.longHoldMove = false;
                        return obs.superReady ? "A* врив під Ульту!" : "A* обхід до цілі";
                    }
                }
                float weave = (cfg.highDodge && !hyperActive && obs.enemyRange > 0.45f ? 0.34f : 0.16f) * strafeSign;
                out.moveX = ex - ey * weave;
                out.moveY = ey + ex * weave;
                out.longHoldMove = obs.enemyRange > 0.60f;
                return obs.superReady ? "Врив під Ульту!" : "Зближення під 3400!";
            } else {
                // Tight point-blank orbit hugging enemy hitbox
                out.moveX = ex * 0.30f - ey * strafeSign;
                out.moveY = ey * 0.30f + ex * strafeSign;
                out.longHoldMove = false;
                return "Упритул (Макс. урон)!";
            }
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Пуш по карті";
    }

    private String computeBalancedMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                       boolean hyperActive, boolean gadgetActive, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            int liveAmmo = Math.max(obs.ammoCount, (int) Math.floor(virtualAmmo));
            boolean lowHp = obs.selfHp < 0.34f && !obs.superReady;
            boolean emptyMag = liveAmmo == 0 && !obs.superReady;

            if (lowHp || emptyMag) {
                setRetreatVector(obs, aspect, out);
                out.longHoldMove = true;
                return lowHp ? "Відхід на хіл" : "Перезарядка";
            }

            // Shelly deals 5x more damage close up (3400 vs 680) and 6480 with Super!
            // Never back away when armed — weave INWARD into the <=0.34 kill-zone (unless Clay Pigeons sniper active at >0.85)
            if (hyperActive || obs.superReady || obs.enemyRange <= 0.88f || (!gadgetActive && liveAmmo >= 2)) {
                return computeRushMove(obs, cfg, aspect, hyperActive, nowMs, out);
            }

            // Far distance (>0.88): diagonal approach to dodge sniper shots while closing gap
            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;
            float px = -ey * strafeSign;
            float py = ex * strafeSign;

            out.moveX = ex * 0.80f + px * 0.60f;
            out.moveY = ey * 0.80f + py * 0.60f;
            out.longHoldMove = true;
            return "Зближення зигзагом";
        }
        if (obs.selfHp < 0.65f && obs.hasBush && !obs.inBush) {
            return applyBushSeekMove(obs, aspect, out, "У кущі на хіл");
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Контроль карти";
    }

    private String computeAmbushMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                     boolean hyperActive, long nowMs, Decision out) {
        // Wait in bush until enemy steps close enough (<=0.50) to close into 3400/6480 kill-zone immediately!
        float ambushTrigger = (obs.superReady || hyperActive) ? 0.55f : 0.48f;
        if (obs.hasEnemy && obs.enemyRange <= ambushTrigger && (obs.selfHp > 0.25f || obs.superReady)) {
            return computeRushMove(obs, cfg, aspect, hyperActive, nowMs, out);
        }
        if (obs.hasEnemy && obs.selfHp < 0.36f && !obs.inBush) {
            setRetreatVector(obs, aspect, out);
            out.longHoldMove = true;
            return "Відхід у кущі";
        }
        if (obs.inBush) {
            bushHoldUntilMs = nowMs + 1200L;
        }
        if (obs.inBush || nowMs < bushHoldUntilMs) {
            out.moveX = 0f;
            out.moveY = 0f;
            out.longHoldMove = false;
            return "Засідка (чекаю впритул)";
        }
        if (obs.hasBush) {
            return applyBushSeekMove(obs, aspect, out, "Перехід у кущі");
        }
        return computeBalancedMove(obs, cfg, aspect, hyperActive, false, nowMs, out);
    }

    private String computeAfkBushMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                      boolean hyperActive, long nowMs, Decision out) {
        // Exception 1: Enemy approaches close!
        if (obs.hasEnemy) {
            if (obs.enemyRange <= 0.45f || (obs.superReady && obs.enemyRange <= 0.56f)) {
                return computeRushMove(obs, cfg, aspect, hyperActive, nowMs, out);
            }
            if (obs.enemyRange <= 0.78f) {
                // Enemy walking toward our bush or spotted nearby: slip away toward safer cover/center
                if (!obs.inBush || obs.enemyRange <= 0.62f) {
                    setRetreatVector(obs, aspect, out);
                    out.longHoldMove = true;
                    return "АФК: ворог поруч!";
                }
            }
        }
        // Main AFK rule: sit quietly inside bush (with 1400ms hold hysteresis + tiny 75ms anti-AFK-kick micro-nudge)
        if (obs.inBush || nowMs < bushHoldUntilMs) {
            if (lastAfkNudgeMs == 0L) {
                lastAfkNudgeMs = nowMs;
            }
            if ((nowMs - lastAfkNudgeMs) >= 11000L) {
                lastAfkNudgeMs = nowMs;
                afkNudgeSign = -afkNudgeSign;
                out.moveX = (float) afkNudgeSign;
                out.moveY = 0f;
                out.longHoldMove = false;
                out.afkMicroNudge = true;
                return "😴 АФК (анти-кік)";
            }
            out.moveX = 0f;
            out.moveY = 0f;
            out.longHoldMove = false;
            return "😴 АФК у кущах";
        }
        lastAfkNudgeMs = nowMs;
        // Prefer A* pathfinding on the ASCII text map to reach an actually reachable '*' bush around walls/water!
        if (obs.scene != null && obs.scene.calibrated) {
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 1, 0, 0, aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                out.closeCombatMove = ps.steps <= 4;
                return "A* у кущ (АФК)";
            }
        }
        if (obs.hasBush) {
            out.moveX = obs.bushDx * aspect;
            out.moveY = obs.bushDy;
            // Short controlled steps into bush so Shelly never overshoots out the far side!
            out.longHoldMove = false;
            out.closeCombatMove = obs.bushRange < 0.50f;
            return "Шукаю кущі (АФК)";
        }
        // If no bush visible, route via A* through open corridors toward map center (never hug border walls!)
        if (obs.scene != null && obs.scene.calibrated) {
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 3, TextMapEngine.GW / 2, TextMapEngine.GH / 2, aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                return "A* до центру (АФК)";
            }
        }
        float offX = 0.50f - obs.selfX;
        float offY = 0.50f - obs.selfY;
        if (Math.abs(offX) > 0.045f || Math.abs(offY) > 0.045f) {
            out.moveX = offX * aspect;
            out.moveY = offY;
            out.longHoldMove = false;
            return "До центру (АФК)";
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        out.longHoldMove = false;
        return "Пошук кущів (АФК)";
    }

    private String applyBushSeekMove(ShellyVision.Observation obs, float aspect, Decision out, String fallbackLabel) {
        if (obs.scene != null && obs.scene.calibrated) {
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 1, 0, 0, aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                out.closeCombatMove = ps.steps <= 4;
                return "A* у кущі (" + ps.steps + ")";
            }
        }
        out.moveX = obs.bushDx * aspect;
        out.moveY = obs.bushDy;
        out.longHoldMove = false;
        out.closeCombatMove = obs.bushRange < 0.50f;
        return fallbackLabel;
    }

    private String applyPowerCubePickupMove(ShellyVision.Observation obs, float aspect, Decision out) {
        if (obs.scene != null && obs.scene.calibrated && obs.cubeRange > 0.35f) {
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 2,
                    obs.scene.nxToGx(obs.cubeX), obs.scene.nyToGy(obs.cubeY), aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                out.closeCombatMove = obs.cubeRange < 0.55f;
                return "A* збір куба 🟢";
            }
        }
        float cx = obs.cubeDx * aspect;
        float cy = obs.cubeDy;
        float len = Math.max(0.001f, (float) Math.hypot(cx, cy));
        out.moveX = cx / len;
        out.moveY = cy / len;
        out.longHoldMove = obs.cubeRange > 0.65f;
        out.closeCombatMove = obs.cubeRange < 0.48f;
        return "Збираю куб 🟢";
    }

    private String applyPowerBoxFarmMove(ShellyVision.Observation obs, float aspect, Decision out) {
        float bx = obs.boxDx * aspect;
        float by = obs.boxDy;
        float len = Math.max(0.001f, (float) Math.hypot(bx, by));
        bx /= len;
        by /= len;
        // Stop holding movement once comfortably point-blank (<=0.44) so rapid attack-spam fires unblocked!
        if (obs.boxRange > 0.44f) {
            if (obs.scene != null && obs.scene.calibrated) {
                TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 2,
                        obs.scene.nxToGx(obs.boxX), obs.scene.nyToGy(obs.boxY), aspect);
                if (ps.found) {
                    out.moveX = ps.dirX;
                    out.moveY = ps.dirY;
                    out.longHoldMove = false;
                    return "A* до банки 🟩";
                }
            }
            out.moveX = bx;
            out.moveY = by;
            out.longHoldMove = obs.boxRange > 0.62f;
        } else {
            out.moveX = 0f;
            out.moveY = 0f;
            out.longHoldMove = false;
        }
        return "Фарм банки 🟩";
    }

    /**
     * Faithful Java port of PylaAI's official showdown_survivor.pyla playstyle:
     * 1. avoid_poison_gas() in 3-tile radius around player
     * 2. If enemy visible: move toward if > safe_range (0.42), kite away if <= safe_range,
     *    trying (dx,dy) -> (dx,0) -> (0,dy) skipping wall-blocked directions (+ A* fallback)
     * 3. If no enemy: patrol toward map center (0.50, 0.50) avoiding blocked walls
     */
    private String computePylaAiMove(ShellyVision.Observation obs, float aspect, long nowMs, Decision out) {
        final float PYLA_SAFE_RANGE = 0.42f;

        // 1. avoid_poison_gas (3-tile check on neural/text grid)
        if (obs.scene != null && obs.scene.calibrated) {
            int gx = obs.scene.selfGx;
            int gy = obs.scene.selfGy;
            int up = 0, down = 0, left = 0, right = 0;
            for (int dy = -3; dy <= 3; dy++) {
                for (int dx = -3; dx <= 3; dx++) {
                    if (obs.scene.at(gx + dx, gy + dy) == 'X') {
                        if (dy < 0) up++; else if (dy > 0) down++;
                        if (dx < 0) left++; else if (dx > 0) right++;
                    }
                }
            }
            if (up + down + left + right > 0) {
                float px = (left > right) ? 1f : (right > left ? -1f : 0f);
                float py = (up > down) ? 1f : (down > up ? -1f : 0f);
                if (px != 0f || py != 0f) {
                    out.moveX = px;
                    out.moveY = py;
                    out.longHoldMove = true;
                    return "PylaAI: від газу!";
                }
            }
        }

        // 2. Enemy engagement: approach if > safe_range, step back if <= safe_range;
        //    When healing (<50% HP until >=75%), keep wide safe distance (0.88) instead of walking into melee brawlers!
        //    When a wall blocks LOS to the target, route cleanly around it via A* instead of bouncing in a wall pocket!
        if (obs.hasEnemy) {
            float effectiveSafeRange = lowHpHealHold ? 0.88f : PYLA_SAFE_RANGE;
            float dirX = obs.enemyDx * aspect;
            float dirY = obs.enemyDy;
            boolean approach = obs.enemyRange > effectiveSafeRange;
            float tx = approach ? dirX : -dirX;
            float ty = approach ? dirY : -dirY;

            if (approach && obs.scene != null && obs.scene.calibrated && !obs.scene.enemyLos) {
                TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 2,
                        obs.scene.nxToGx(obs.enemyX), obs.scene.nyToGy(obs.enemyY), aspect);
                if (ps.found) {
                    out.moveX = ps.dirX;
                    out.moveY = ps.dirY;
                    out.longHoldMove = false;
                    return "PylaAI: A* обхід";
                }
            }
            if (pickFirstUnblockedPylaMove(obs.scene, tx, ty, out)) {
                out.longHoldMove = approach && obs.enemyRange > 0.65f;
                return approach ? "PylaAI: зближення" : (lowHpHealHold ? "PylaAI: відхід (хіл)" : "PylaAI: тримаю дист.");
            }
            if (obs.scene != null && obs.scene.calibrated && approach) {
                TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 2,
                        obs.scene.nxToGx(obs.enemyX), obs.scene.nyToGy(obs.enemyY), aspect);
                if (ps.found) {
                    out.moveX = ps.dirX;
                    out.moveY = ps.dirY;
                    out.longHoldMove = false;
                    return "PylaAI: обхід стіни";
                }
            }
            out.moveX = tx;
            out.moveY = ty;
            out.longHoldMove = false;
            return approach ? "PylaAI: атака" : "PylaAI: відхід";
        }

        // 3. no_enemy_movement(): head to map center (0.50, 0.50) via A* around walls, or committed open-corridor patrol
        float dx = (0.50f - obs.selfX) * aspect;
        float dy = 0.50f - obs.selfY;
        if (Math.hypot(dx, dy) < 0.14f) {
            if (nowMs >= nextRoamChangeMs) {
                roamAngle += 1.35f;
                nextRoamChangeMs = nowMs + 2600L;
            }
            dx = (float) Math.cos(roamAngle);
            dy = (float) Math.sin(roamAngle);
        }
        if (pickFirstUnblockedPylaMove(obs.scene, dx, dy, out)) {
            out.longHoldMove = false;
            return "PylaAI: до центру";
        }
        if (obs.scene != null && obs.scene.calibrated) {
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 3,
                    TextMapEngine.GW / 2, TextMapEngine.GH / 2, aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                return "PylaAI: A* центр";
            }
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "PylaAI: пошук";
    }

    private static boolean pickFirstUnblockedPylaMove(TextMapEngine.SceneText st, float tx, float ty, Decision out) {
        // Only try goal-aligned directions so blocked pockets fall cleanly through to A* instead of bouncing in corners!
        float[][] opts = {
                {tx, ty},
                {tx, 0f},
                {0f, ty}
        };
        for (int i = 0; i < opts.length; i++) {
            float vx = opts[i][0];
            float vy = opts[i][1];
            float mag = (float) Math.hypot(vx, vy);
            if (mag < 0.05f) continue;
            float nx = vx / mag;
            float ny = vy / mag;
            if (!isPylaPathBlocked(st, nx, ny)) {
                out.moveX = nx;
                out.moveY = ny;
                return true;
            }
        }
        return false;
    }

    private static boolean isPylaPathBlocked(TextMapEngine.SceneText st, float dirX, float dirY) {
        if (st == null || !st.calibrated) return false;
        int sx = st.selfGx;
        int sy = st.selfGy;
        int stepX = dirX > 0.35f ? 1 : (dirX < -0.35f ? -1 : 0);
        int stepY = dirY > 0.35f ? 1 : (dirY < -0.35f ? -1 : 0);
        if (stepX == 0 && stepY == 0) return false;
        char c1 = st.at(sx + stepX, sy + stepY);
        if (c1 == '#' || c1 == '~' || c1 == 'X') return true;
        char c2 = st.at(sx + stepX * 2, sy + stepY * 2);
        return c2 == '#' || c2 == '~';
    }

    private void evaluatePylaAiFire(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                    boolean spammingCloseBox, long nowMs, Decision d) {
        final float PYLA_ATTACK_RANGE = OUTER_RADAR_RANGE;
        final float PYLA_SUPER_RANGE = OUTER_RADAR_RANGE;

        if (spammingCloseBox) {
            d.autoTapAim = true;
            d.fireAttack = true;
            d.spamAttack = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
            return;
        }
        if (!obs.hasEnemy) {
            return;
        }
        // Below 50% HP (until recovered to >=75%): NEVER shoot enemies in the 2nd outer ring (>45% KILL_ZONE_RANGE)
        // so Brawl Stars passive HP regen activates! Point-blank (<=45%) self-defense still fires normally.
        if (lowHpHealHold && obs.enemyRange > KILL_ZONE_RANGE) {
            return;
        }
        boolean enemyHittable = obs.scene == null || !obs.scene.calibrated || obs.scene.enemyLos;
        if (!enemyHittable) {
            return;
        }

        float adx = obs.enemyDx * aspect;
        float ady = obs.enemyDy;
        float mag = (float) Math.hypot(adx, ady);
        d.aimDx = mag > 0.001f ? (adx / mag) : 1f;
        d.aimDy = mag > 0.001f ? (ady / mag) : 0f;
        d.autoTapAim = true;

        // Hypercharge rule: press FIRST, ONLY when Super is also ready AND enemy is inside small radius (<=45% KILL_ZONE_RANGE)!
        if (cfg.autoHyper && obs.hyperReady && obs.superReady
                && obs.enemyRange <= KILL_ZONE_RANGE && (nowMs - lastHyperMs) > 4500L) {
            d.tapHyper = true;
            lastHyperMs = nowMs;
            lastFireMs = nowMs;
            hyperActiveUntilMs = nowMs + 5000L;
            return;
        }

        // PylaAI Super rule: never dump normal Super before ready Hypercharge activates!
        boolean holdSuperForHyper = cfg.autoHyper && obs.hyperReady && (nowMs - lastHyperMs) > 4500L;
        if (cfg.autoSuper && obs.superReady && !holdSuperForHyper && obs.enemyRange <= PYLA_SUPER_RANGE) {
            if ((nowMs - lastFireMs) >= 220L) {
                d.fireSuper = true;
                lastFireMs = nowMs;
                return;
            }
        }

        // PylaAI Attack + Gadget rule inside attack_range when enemy_hittable
        if (obs.enemyRange <= PYLA_ATTACK_RANGE) {
            if (cfg.autoGadget && obs.gadgetReady && (nowMs - lastGadgetMs) > 6500L
                    && (obs.enemyRange >= 0.52f || obs.selfHp < 0.55f)) {
                d.tapGadget = true;
                lastGadgetMs = nowMs;
                gadgetActiveUntilMs = nowMs + 5000L;
                return;
            }
            long pylaFireCd = obs.enemyRange <= 0.52f ? 160L : 240L;
            if ((nowMs - lastFireMs) >= pylaFireCd) {
                d.fireAttack = true;
                virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
                lastFireMs = nowMs;
            }
        }
    }

    private String computeSurvivalMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                       long nowMs, Decision out) {
        if (obs.hasEnemy) {
            // If an enemy is close (<=0.58) and Shelly is ready, stand & burst instead of backing into a wall/gas!
            if (obs.enemyRange <= 0.58f && (obs.superReady || (obs.selfHp > 0.55f && obs.ammoCount >= 2))) {
                return computeRushMove(obs, cfg, aspect, false, nowMs, out);
            }
            if (obs.enemyRange <= KILL_ZONE_RANGE && (obs.superReady || obs.selfHp > 0.50f)) {
                return computeRushMove(obs, cfg, aspect, false, nowMs, out);
            }
            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;
            if (obs.selfHp < 0.55f || obs.enemyRange < 0.92f) {
                float weave = (cfg.highDodge ? 0.55f : 0.35f) * strafeSign;
                out.moveX = -ex - ey * weave;
                out.moveY = -ey + ex * weave;
                out.longHoldMove = true;
                return "Тримаю дистанцію";
            }
            out.moveX = -ey * strafeSign;
            out.moveY = ex * strafeSign;
            out.longHoldMove = true;
            return "Обхід ворога";
        }
        if (obs.hasBush && !obs.inBush) {
            return applyBushSeekMove(obs, aspect, out, "Схованка в кущі");
        }
        if (obs.inBush) {
            out.moveX = 0f;
            out.moveY = 0f;
            return "Кущі (Шоудаун)";
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Виживання";
    }

    private void evaluateShellyDamageCurveFire(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                               boolean hyperActive, boolean gadgetActive,
                                               boolean spammingCloseBox, long nowMs, Decision d) {
        // Low-HP passive healing discipline (<50% HP -> hold fire in outer 2nd ring >45% until HP recovers to >=75%!)
        // Critical low-HP (<30% HP): complete ceasefire + retreat away from all enemies so passive regen kicks in!
        boolean criticalLowHp = obs.selfHp < 0.30f;
        if (obs.selfHp < 0.50f) {
            lowHpHealHold = true;
        } else if (obs.selfHp >= 0.75f) {
            lowHpHealHold = false;
        }

        boolean enemyInRadar = obs.hasEnemy && obs.enemyRange <= OUTER_RADAR_RANGE + 0.05f;
        if (spammingCloseBox) {
            // Almost point-blank to Power Cube box with ZERO enemies in radar -> NONSTOP ATTACK SPAM!
            d.autoTapAim = true;
            d.fireAttack = true;
            d.spamAttack = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
            return;
        }
        if (cfg.mode != BotConfig.Mode.AFK && !enemyInRadar && obs.hasPowerBox && !obs.inPoisonGas) {
            // Approaching box (0.56..0.72) with 2+ shells and clear LOS -> start firing while closing in
            boolean boxClearLos = obs.scene == null || !obs.scene.calibrated || obs.scene.boxLos;
            int liveAmmo = Math.max(obs.ammoCount, (int) Math.floor(virtualAmmo));
            if (boxClearLos && obs.boxRange <= 0.72f && liveAmmo >= 2 && (nowMs - lastFireMs) >= 300L) {
                float bdx = obs.boxDx * aspect;
                float bdy = obs.boxDy;
                float mag = (float) Math.hypot(bdx, bdy);
                d.aimDx = mag > 0.001f ? (bdx / mag) : 1f;
                d.aimDy = mag > 0.001f ? (bdy / mag) : 0f;
                d.autoTapAim = true;
                d.fireAttack = true;
                virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
                lastFireMs = nowMs;
                return;
            }
            if (!obs.hasEnemy) {
                return;
            }
        }
        if (!obs.hasEnemy) {
            return;
        }
        // Never shoot, super, hyper, or gadget at enemies outside the outer radar ring (<=0.70)!
        if (obs.enemyRange > OUTER_RADAR_RANGE) {
            return;
        }
        // so passive HP regeneration kicks in! Still defend point-blank inside the smallest ring (<=45%).
        if (lowHpHealHold && obs.enemyRange > KILL_ZONE_RANGE) {
            return;
        }
        // In AMBUSH or AFK mode, never blow cover by firing at distant enemies!
        if (cfg.mode == BotConfig.Mode.AFK && obs.enemyRange > 0.48f) {
            return;
        }
        if (cfg.mode == BotConfig.Mode.AMBUSH && obs.inBush && obs.enemyRange > 0.52f) {
            return;
        }

        float leadDx = (obs.enemyDx + obs.enemyVelX * 1.5f) * aspect;
        float leadDy = (obs.enemyDy + obs.enemyVelY * 1.5f);
        float aimMag = (float) Math.hypot(leadDx, leadDy);
        if (aimMag > 0.001f) {
            d.aimDx = leadDx / aimMag;
            d.aimDy = leadDy / aimMag;
        } else {
            d.aimDx = 1f;
            d.aimDy = 0f;
        }
        d.autoTapAim = !cfg.aimSwipe || obs.enemyRange <= 0.52f;

        boolean wallBlockingShot = obs.scene != null && obs.scene.calibrated && !obs.scene.enemyLos;

        // 1. Purple Hypercharge: press FIRST, ONLY when Super is also ready AND enemy is inside small radius (<=45% KILL_ZONE_RANGE)!
        if (cfg.autoHyper && obs.hyperReady && obs.superReady
                && obs.enemyRange <= KILL_ZONE_RANGE && (nowMs - lastHyperMs) > 4500L) {
            d.tapHyper = true;
            lastHyperMs = nowMs;
            lastFireMs = nowMs;
            hyperActiveUntilMs = nowMs + 5000L;
            return;
        }

        // 2. Green Gadget: only pop inside outer radar (<=0.70) when line-of-sight is NOT blocked by a wall!
        if (cfg.autoGadget && !wallBlockingShot && obs.gadgetReady && (nowMs - lastGadgetMs) > 6500L
                && obs.enemyRange >= 0.55f && obs.enemyRange <= OUTER_RADAR_RANGE) {
            d.tapGadget = true;
            lastGadgetMs = nowMs;
            gadgetActiveUntilMs = nowMs + 5000L;
            return;
        }

        // Rapid-fire (190ms) inside point-blank 3400/6480 kill-zone; agile pace (320ms) outside
        long minFireCd = obs.enemyRange <= KILL_ZONE_RANGE ? 190L : 320L;
        if ((nowMs - lastFireMs) < minFireCd) {
            return;
        }

        // 3. SUPER SHELL (6480 dmg at point-blank + breaks walls): never dump normal Super before ready Hypercharge activates!
        boolean holdSuperForHyper = cfg.autoHyper && obs.hyperReady && (nowMs - lastHyperMs) > 4500L;
        float superMaxRange = hyperActive ? 0.56f : (obs.selfHp < 0.28f ? 0.65f : KILL_ZONE_RANGE);
        if (cfg.autoSuper && obs.superReady && !holdSuperForHyper && obs.enemyRange <= superMaxRange
                && (!wallBlockingShot || obs.enemyRange <= KILL_ZONE_RANGE)) {
            d.fireSuper = true;
            lastFireMs = nowMs;
            return;
        }

        // 4. BUCKSHOT DAMAGE-FALLOFF DISCIPLINE:
        // Never waste normal shells shooting into a '#' wall at ANY distance (even point-blank across a 1-tile wall!)
        if (wallBlockingShot) {
            return;
        }

        // Case A: Point-blank kill zone (<=0.45 -> 3400 dmg per shot!): ALWAYS UNLOAD UNCONDITIONALLY (never block on ammo misread!)
        if (obs.enemyRange <= KILL_ZONE_RANGE) {
            d.fireAttack = true;
            d.autoTapAim = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
            return;
        }

        int liveAmmo = Math.max(obs.ammoCount, (int) Math.floor(virtualAmmo));
        if (liveAmmo <= 0) {
            return;
        }

        // Case B: Clay Pigeons Gadget active -> narrow beam inside radar (<=1.00)!
        if (gadgetActive && obs.enemyRange <= 1.00f) {
            d.fireAttack = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
            return;
        }

        // If Super is charged and enemy is still >0.55 away, hold shells briefly while closing into 6480 range
        if (cfg.autoSuper && obs.superReady && obs.enemyRange > 0.55f && cfg.mode != BotConfig.Mode.SURVIVAL) {
            return;
        }

        // Case C: Mid range (0.45..0.72 -> ~2040 dmg): fire whenever we have 2+ shells
        if (obs.enemyRange <= MID_DAMAGE_RANGE) {
            if (liveAmmo >= 2) {
                d.fireAttack = true;
                virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
                lastFireMs = nowMs;
            }
            return;
        }

        // Case D: Far range (0.70..0.98 -> only 680-720 tickle dmg!):
        // RUSH never wastes ammo at 680 dmg. Other modes chip ONLY 1 shell when magazine is full (3/3) & Super not ready!
        if (obs.enemyRange <= 0.98f && cfg.mode != BotConfig.Mode.RUSH && !obs.superReady) {
            if (liveAmmo >= 3 && (nowMs - lastFarPokeMs) > 1450L) {
                d.fireAttack = true;
                virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
                lastFireMs = nowMs;
                lastFarPokeMs = nowMs;
            }
        }
    }

    private void setRetreatVector(ShellyVision.Observation obs, float aspect, Decision out) {
        float ex = obs.enemyDx * aspect;
        float ey = obs.enemyDy;
        float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
        ex /= len;
        ey /= len;

        float rx = -ex - ey * (0.38f * strafeSign);
        float ry = -ey + ex * (0.38f * strafeSign);

        if (obs.hasBush) {
            float bx = obs.bushDx * aspect;
            float by = obs.bushDy;
            if (bx * ex + by * ey < 0.1f) {
                rx = rx * 0.5f + bx * 1.4f;
                ry = ry * 0.5f + by * 1.4f;
            }
        }
        rx += (0.50f - obs.selfX) * 1.4f;
        ry += (0.50f - obs.selfY) * 1.4f;
        out.moveX = rx;
        out.moveY = ry;
    }

    private void setCommittedMapRoam(ShellyVision.Observation obs, float aspect, long nowMs, Decision out) {
        float offX = 0.50f - obs.selfX;
        float offY = 0.50f - obs.selfY;
        boolean nearMapBorder = Math.abs(offX) > 0.065f || Math.abs(offY) > 0.065f;

        if (nowMs >= nextRoamChangeMs) {
            if (nearMapBorder) {
                roamAngle = (float) Math.atan2(offY, offX * aspect) + (0.42f * strafeSign);
            } else {
                roamAngle += 1.15f + (((nowMs >> 5) & 3) * 0.35f);
            }
            nextRoamChangeMs = nowMs + 3200L + ((nowMs * 29L) & 1023L);
        }

        float vx = (float) Math.cos(roamAngle);
        float vy = (float) Math.sin(roamAngle);
        if (nearMapBorder) {
            vx += offX * aspect * 2.2f;
            vy += offY * 2.2f;
        }
        // Route exploration through open corridors on the ASCII text map instead of ramming walls/water!
        if (obs.scene != null && obs.scene.calibrated) {
            float vLen = Math.max(0.001f, (float) Math.hypot(vx, vy));
            int tx = Math.max(2, Math.min(TextMapEngine.GW - 3,
                    obs.scene.selfGx + Math.round((vx / vLen) * 9f)));
            int ty = Math.max(1, Math.min(TextMapEngine.GH - 2,
                    obs.scene.selfGy + Math.round((vy / vLen) * 5f)));
            TextMapEngine.PathStep ps = pathfinder.findPath(obs.scene, 3, tx, ty, aspect);
            if (ps.found) {
                out.moveX = ps.dirX;
                out.moveY = ps.dirY;
                out.longHoldMove = false;
                return;
            }
        }
        out.moveX = vx;
        out.moveY = vy;
        out.longHoldMove = true;
    }

    /**
     * Picks the safest walkable non-gas cell aligned with the gas-escape direction and routes around '#' walls / '~' rivers via A*.
     */
    private TextMapEngine.PathStep findGasEscapePath(ShellyVision.Observation obs, float aspect) {
        TextMapEngine.SceneText st = obs.scene;
        if (st == null || !st.calibrated) return null;
        float gxDir = obs.hazardPushX * aspect;
        float gyDir = obs.hazardPushY;
        float gLen = (float) Math.hypot(gxDir, gyDir);
        if (gLen > 0.001f) {
            gxDir /= gLen;
            gyDir /= gLen;
        }
        int bestGx = -1;
        int bestGy = -1;
        float bestScore = -9999f;
        for (int gy = 1; gy < TextMapEngine.GH - 1; gy++) {
            for (int gx = 1; gx < TextMapEngine.GW - 1; gx++) {
                char c = st.at(gx, gy);
                if (c == '#' || c == '~' || c == 'X') continue;
                int distFromSelf = Math.abs(gx - st.selfGx) + Math.abs(gy - st.selfGy);
                if (distFromSelf < 2) continue;
                // Count nearby 'X' gas cells within 2-tile radius (prefer wide open gas-free pockets)
                int adjGas = 0;
                for (int oy = -2; oy <= 2; oy++) {
                    for (int ox = -2; ox <= 2; ox++) {
                        if (st.at(gx + ox, gy + oy) == 'X') adjGas++;
                    }
                }
                float dx = (gx - st.selfGx);
                float dy = (gy - st.selfGy);
                float align = (dx * gxDir + dy * gyDir);
                float centerBonus = -0.35f * (float) Math.hypot(gx - TextMapEngine.GW * 0.5f, gy - TextMapEngine.GH * 0.5f);
                float score = align * 1.4f - adjGas * 5.0f + centerBonus - distFromSelf * 0.15f;
                if (score > bestScore) {
                    bestScore = score;
                    bestGx = gx;
                    bestGy = gy;
                }
            }
        }
        if (bestGx < 0) return null;
        TextMapEngine.PathStep ps = pathfinder.findPath(st, 3, bestGx, bestGy, aspect);
        return ps.found ? ps : null;
    }

    private Decision decideBlindFallback(BotConfig cfg, long nowMs) {
        Decision d = new Decision();
        d.active = true;
        d.longHoldMove = true;
        if (nowMs >= nextRoamChangeMs) {
            roamAngle += 1.25f;
            nextRoamChangeMs = nowMs + 3400L;
        }
        float vx = (float) Math.cos(roamAngle);
        float vy = (float) Math.sin(roamAngle);
        float weave = 0.25f * strafeSign;
        d.moveX = vx - vy * weave;
        d.moveY = vy + vx * weave;
        d.autoTapAim = true;
        d.superX = cfg.superX;
        d.superY = cfg.superY;

        if (cfg.autoSuper && (nowMs - lastBlindSuperMs) > 5200L && cfg.mode != BotConfig.Mode.SURVIVAL) {
            d.fireSuper = true;
            lastBlindSuperMs = nowMs;
            lastFireMs = nowMs;
        } else if ((nowMs - lastFireMs) > 1800L) {
            d.fireAttack = true;
            lastFireMs = nowMs;
        }
        d.status = "Авто-пуш (без екрана)";
        return d;
    }
}
