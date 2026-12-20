package com.bs.shellybot;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import javax.imageio.ImageIO;

public final class ShellySelfCheck {

    public static void main(String[] args) throws Exception {
        testSamsungAndPackageMatching();
        testGitHubUpdaterParser();
        testLobbyAndPlayAgain();
        testGadgetHyperchargeAndRange();
        testPointBlank3400And6480DamageCurve();
        testSpawnMapPushAndNoStall();
        testBulletDodgeAndCrocodileAmbush();
        testRealUploadedGameplayFrames();
        testRecordedShowdownVideoFrames();
        testSecondVideoAndAfkMode();
        testPointBlankRapidFireBoxSpamAndObstacleAvoidance();
        testMultiThemeBushAndInBushDetection();
        testTextMapAndAStar();
        testPylaOnnxNeuralEngineOnRealFrames();
        System.out.println("ALL SHELLY v6.7 STRICT-RADAR-FIRE-CAP + SELF-BAR-FIX SELF-CHECKS PASSED");
    }

    private static void testPointBlank3400And6480DamageCurve() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        cfg.mode = BotConfig.Mode.BALANCED;
        ShellyBrain brain = new ShellyBrain();

        // 1. Enemy at 0.68 mid-far range while Super is ready:
        // Shelly MUST NOT waste Super for ~1400 dmg at 0.68 — she must close in toward enemy (moveX > 0)!
        ShellyVision.Observation midSuper = new ShellyVision.Observation();
        midSuper.inMatch = true;
        midSuper.hasEnemy = true;
        midSuper.superReady = true;
        midSuper.ammoCount = 3;
        midSuper.enemyDx = 0.245f * 0.68f;
        midSuper.enemyDy = 0f;
        midSuper.enemyRange = 0.68f;

        ShellyBrain.Decision holdSuperDec = brain.decide(midSuper, cfg, 2.17f, 1000L);
        assertTrue(!holdSuperDec.fireSuper && holdSuperDec.moveX > 0.5f,
                "Shelly must NOT waste Super at 0.68 range; must rush inward for 6480 point-blank blast");

        // 2. Once Shelly reaches <=0.40 point-blank range -> SLAM 6480 Super + rapid 3400 Shotgun!
        ShellyVision.Observation meleeSuper = new ShellyVision.Observation();
        meleeSuper.inMatch = true;
        meleeSuper.hasEnemy = true;
        meleeSuper.superReady = true;
        meleeSuper.ammoCount = 3;
        meleeSuper.enemyDx = 0.245f * 0.35f;
        meleeSuper.enemyDy = 0f;
        meleeSuper.enemyRange = 0.35f;

        ShellyBrain.Decision slamSuper = brain.decide(meleeSuper, cfg, 2.17f, 1500L);
        assertTrue(slamSuper.fireSuper && slamSuper.autoTapAim,
                "Shelly at <=0.40 point-blank must slam instant auto-aim 6480 Super");

        meleeSuper.superReady = false;
        ShellyBrain.Decision rapid3400 = brain.decide(meleeSuper, cfg, 2.17f, 1800L);
        assertTrue(rapid3400.fireAttack && rapid3400.autoTapAim,
                "Shelly at <=0.40 point-blank must immediately chain 3400 shotgun burst after 260ms");

        // 3. Far range (0.88 -> 680 dmg) with only 2 shells left: MUST conserve ammo while closing in!
        ShellyBrain brain2 = new ShellyBrain();
        ShellyVision.Observation farTwoAmmo = new ShellyVision.Observation();
        farTwoAmmo.inMatch = true;
        farTwoAmmo.hasEnemy = true;
        farTwoAmmo.ammoCount = 2;
        farTwoAmmo.enemyDx = 0.245f * 0.66f;
        farTwoAmmo.enemyRange = 0.66f;
        // Consume 1 virtual shell first at 3/3 inside 0.70 outer radar
        farTwoAmmo.ammoCount = 3;
        ShellyBrain.Decision chipOnce = brain2.decide(farTwoAmmo, cfg, 2.17f, 2000L);
        assertTrue(chipOnce.fireAttack, "May chip 1 shell at full 3/3 ammo to build first Super");

        farTwoAmmo.ammoCount = 2;
        ShellyBrain.Decision saveTwo = brain2.decide(farTwoAmmo, cfg, 2.17f, 2600L);
        assertTrue(!saveTwo.fireAttack && saveTwo.moveX > 0.4f,
                "Must NOT dump 2nd/3rd shells for 680 dmg at 0.66 range; must save for 3400 point-blank!");
    }

    private static void testRealUploadedGameplayFrames() throws Exception {
        File dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/video_frames");
        File f1 = new File(dir, "f_01.jpg");
        File f8 = new File(dir, "f_08.jpg");
        File f11 = new File(dir, "f_11.jpg");
        if (!f1.exists() || !f8.exists() || !f11.exists()) {
            return;
        }

        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;

        // Test Frame f_01.jpg: Shelly at center, 3 full ammo, Yellow Super ready, Purple Hypercharge ready, enemies visible
        ShellyVision v1 = new ShellyVision();
        ShellyVision.Observation o1 = analyzeImageFile(v1, f1, cfg);
        assertTrue(Math.abs(o1.selfX - 0.50f) < 0.05f, "f_01: Shelly X must be tracked near center, got " + o1.selfX);
        assertTrue(o1.ammoCount >= 2, "f_01: Shelly orange ammo slots must be detected, got " + o1.ammoCount);
        assertTrue(o1.superReady, "f_01: Charged Yellow Super must be detected on real frame");
        assertTrue(o1.hyperReady, "f_01: Charged Purple Hypercharge must be detected on real frame");
        assertTrue(o1.hasEnemy, "f_01: Real enemy bots must be detected while ignoring pink walls");

        // Test Frame f_08.jpg: Super uncharged, Hypercharge still charged
        ShellyVision v8 = new ShellyVision();
        ShellyVision.Observation o8 = analyzeImageFile(v8, f8, cfg);
        assertTrue(!o8.superReady, "f_08: Uncharged dark Super button must NOT report superReady");
        assertTrue(o8.hyperReady, "f_08: Charged Purple Hypercharge must still report hyperReady");

        // Test Frame f_11.jpg: Shelly walked to left side next to Boss (camera clamped at map edge!)
        ShellyVision v11 = new ShellyVision();
        ShellyVision.Observation o11 = analyzeImageFile(v11, f11, cfg);
        assertTrue(o11.selfX < 0.36f, "f_11: Shelly shifted left near map border must be tracked (<0.36), got " + o11.selfX);
        assertTrue(o11.superReady && o11.hyperReady, "f_11: Both Super and Hypercharge ready next to Boss");
        assertTrue(o11.hasEnemy && o11.enemyRange < 0.70f, "f_11: Boss right next to Shelly must be in close cone range, got " + o11.enemyRange);

        ShellyBrain brain = new ShellyBrain();
        ShellyBrain.Decision d11 = brain.decide(o11, cfg, 1280f / 590f, 5000L);
        assertTrue(d11.tapHyper, "f_11: Pro Shelly must pop Hypercharge first before blasting Boss!");
        ShellyBrain.Decision d11Next = brain.decide(o11, cfg, 1280f / 590f, 5500L);
        assertTrue(d11Next.fireSuper, "f_11 next tick: Pro Shelly must chain Super right after Hypercharge!");
    }

    private static void testRecordedShowdownVideoFrames() throws Exception {
        File dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run_frames");
        File t01 = new File(dir, "t_001.jpg");
        File t05 = new File(dir, "t_005.jpg");
        File t36 = new File(dir, "t_036.jpg");
        File t48 = new File(dir, "t_048.jpg");
        File t52 = new File(dir, "t_052.jpg");
        File t53 = new File(dir, "t_053.jpg");
        if (!t01.exists() || !t05.exists() || !t36.exists() || !t48.exists() || !t52.exists() || !t53.exists()) {
            return;
        }

        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        cfg.mode = BotConfig.Mode.SURVIVAL;
        cfg.autoPlayAgain = true;

        // 1. t_001.jpg (3-2-1 intro screen): must NOT tap Exit!
        ShellyVision.Observation o01 = analyzeImageFile(new ShellyVision(), t01, cfg);
        assertTrue(!o01.hasExitBtn, "t_001: pre-match intro must NOT trigger Exit button");

        // 2. t_005.jpg (acid rivers + red STOP/REC pill + 8500 Power Cube crates):
        // Must lock onto Shelly (NOT bottom acid river!), detect ammo, ignore red pill & crates as enemies, farm crate!
        ShellyVision.Observation o05 = analyzeImageFile(new ShellyVision(), t05, cfg);
        assertTrue(o05.selfX >= 0.29f && o05.selfX <= 0.40f && o05.selfY >= 0.44f && o05.selfY <= 0.55f,
                "t_005: Shelly must be tracked at ~(0.34, 0.50), not acid river; got (" + o05.selfX + "," + o05.selfY + ")");
        assertTrue(o05.ammoCount >= 2, "t_005: Shelly ammo must be >=2, got " + o05.ammoCount);
        assertTrue(!o05.hasExitBtn && o05.hasCombatHud, "t_005: alive frame must have combat HUD and NOT trigger Exit");
        assertTrue(!o05.hasEnemy, "t_005: red STOP/REC overlay pill and wooden crates must NOT be enemies, got ("
                + o05.enemyX + "," + o05.enemyY + ")");
        assertTrue(o05.hasPowerBox, "t_005: nearby 8500 Power Cube crate must be detected as power box");

        ShellyBrain survBrain = new ShellyBrain();
        ShellyBrain.Decision d05 = survBrain.decide(o05, cfg, 1280f / 576f, 2000L);
        assertTrue(!d05.tapGadget, "t_005: must NOT waste Gadget on a wooden Power Cube crate");
        assertTrue(!"Тримаю дистанцію".equals(d05.status) && (d05.moveX > 0.10f || d05.moveY < 0.20f),
                "t_005: SURVIVAL must farm crate instead of kiting backward; status=" + d05.status
                        + " move=(" + d05.moveX + "," + d05.moveY + ")");

        // 3. t_036.jpg (yellow damaged 5034 HP bar + 7820 crate + left poison gas):
        ShellyVision.Observation o36 = analyzeImageFile(new ShellyVision(), t36, cfg);
        assertTrue(o36.selfX >= 0.29f && o36.selfX <= 0.39f && o36.selfY >= 0.45f && o36.selfY <= 0.55f,
                "t_036: damaged yellow HP Shelly must be tracked at ~(0.34, 0.50); got (" + o36.selfX + "," + o36.selfY + ")");
        assertTrue(o36.ammoCount >= 2, "t_036: Shelly ammo must be >=2, got " + o36.ammoCount);
        assertTrue(!o36.hasExitBtn, "t_036: alive damaged frame must NOT trigger Exit");
        assertTrue(o36.hazardPushX > 0.10f, "t_036: left poison gas must push RIGHT (hazardPushX>0.10), got " + o36.hazardPushX);

        // 4. t_048.jpg (Shelly inside left poison gas cloud): must detect gas and push RIGHT out of gas!
        ShellyVision.Observation o48 = analyzeImageFile(new ShellyVision(), t48, cfg);
        assertTrue(o48.inPoisonGas || o48.hazardPushX > 0.25f,
                "t_048: poison gas on Shelly must set inPoisonGas or strong hazardPushX>0.25; inGas="
                        + o48.inPoisonGas + " pushX=" + o48.hazardPushX);
        ShellyBrain.Decision d48 = new ShellyBrain().decide(o48, cfg, 1280f / 576f, 4000L);
        assertTrue(d48.moveX > 0.25f,
                "t_048: Shelly inside left poison gas must run RIGHT out of gas (moveX>0.25), got moveX="
                        + d48.moveX + " status=" + d48.status);

        // 5. t_052.jpg & t_053.jpg ("Поражение" death screen with custom gray-purple "Выйти" button):
        ShellyVision.Observation o52 = analyzeImageFile(new ShellyVision(), t52, cfg);
        assertTrue(!o52.hasCombatHud && o52.hasExitBtn,
                "t_052: Поражение death screen must have !hasCombatHud and hasExitBtn");
        assertTrue(o52.exitBtnX >= 0.48f && o52.exitBtnX <= 0.56f && o52.exitBtnY >= 0.89f && o52.exitBtnY <= 0.96f,
                "t_052: Exit button must be at bottom-center ~(0.52, 0.92), got (" + o52.exitBtnX + "," + o52.exitBtnY + ")");

        ShellyVision.Observation o53 = analyzeImageFile(new ShellyVision(), t53, cfg);
        assertTrue(!o53.hasCombatHud && o53.hasExitBtn,
                "t_053: Поражение screen must detect bottom-center Выйти button");
        BotConfig defCfg = new BotConfig();
        defCfg.botEnabled = true;
        ShellyBrain.Decision d53 = new ShellyBrain().decide(o53, defCfg, 1280f / 576f, 6000L);
        assertTrue(d53.tapPlayAgain && Math.abs(d53.playAgainX - 0.52f) < 0.05f,
                "t_053: default BotConfig (autoPlayAgain=true) must tap Выйти button at x~0.52");

        // 6. Point-blank Power Cube box spam when no enemy is inside 1.05 radar (even if distant enemy at 1.65 & 0 visible ammo):
        ShellyVision.Observation boxClose = new ShellyVision.Observation();
        boxClose.inMatch = true;
        boxClose.hasPowerBox = true;
        boxClose.boxDx = 0.05f;
        boxClose.boxDy = 0.04f;
        boxClose.boxRange = 0.25f;
        boxClose.hasEnemy = true;
        boxClose.enemyDx = 0.42f;
        boxClose.enemyDy = 0f;
        boxClose.enemyRange = 1.71f; // outside 1.05 radar!
        boxClose.ammoCount = 0; // reloading — must still spam tap!

        ShellyBrain spamBrain = new ShellyBrain();
        BotConfig spamCfg = new BotConfig();
        spamCfg.botEnabled = true;
        ShellyBrain.Decision sp1 = spamBrain.decide(boxClose, spamCfg, 2.22f, 1000L);
        ShellyBrain.Decision sp2 = spamBrain.decide(boxClose, spamCfg, 2.22f, 1140L);
        ShellyBrain.Decision sp3 = spamBrain.decide(boxClose, spamCfg, 2.22f, 1280L);
        assertTrue(sp1.spamAttack && sp1.fireAttack && sp2.spamAttack && sp3.spamAttack && sp1.moveX == 0f,
                "Point-blank box with clear radar must spam auto-tap Attack every tick without movement lock");
    }

    private static void testSecondVideoAndAfkMode() throws Exception {
        // 1. AFK mode unit checks: find bush -> sit still (ignore boxes & far enemies) -> escape poison gas -> defend if enemy close
        BotConfig afkCfg = new BotConfig();
        afkCfg.botEnabled = true;
        afkCfg.mode = BotConfig.Mode.AFK;
        ShellyBrain afkBrain = new ShellyBrain();

        ShellyVision.Observation seekBush = new ShellyVision.Observation();
        seekBush.inMatch = true;
        seekBush.hasBush = true;
        seekBush.bushDx = 0.14f;
        seekBush.bushDy = -0.10f;
        seekBush.hasPowerBox = true;
        seekBush.boxDx = -0.08f;
        seekBush.boxRange = 0.35f;
        ShellyBrain.Decision dSeek = afkBrain.decide(seekBush, afkCfg, 2.22f, 1000L);
        assertTrue(dSeek.moveX > 0.5f && !dSeek.fireAttack,
                "AFK mode must walk to bush and ignore Power Cube boxes; moveX=" + dSeek.moveX + " status=" + dSeek.status);

        ShellyVision.Observation inBushCalm = new ShellyVision.Observation();
        inBushCalm.inMatch = true;
        inBushCalm.inBush = true;
        inBushCalm.hasEnemy = true;
        inBushCalm.enemyDx = 0.22f;
        inBushCalm.enemyRange = 0.90f;
        ShellyBrain.Decision dSit = afkBrain.decide(inBushCalm, afkCfg, 2.22f, 2000L);
        assertTrue(dSit.moveX == 0f && dSit.moveY == 0f && !dSit.fireAttack,
                "AFK mode must stay completely still & silent in bush when enemy is far (0.90)");

        ShellyVision.Observation inBushGas = new ShellyVision.Observation();
        inBushGas.inMatch = true;
        inBushGas.inBush = true;
        inBushGas.inPoisonGas = true;
        inBushGas.hazardPushX = 1.2f;
        ShellyBrain.Decision dGas = afkBrain.decide(inBushGas, afkCfg, 2.22f, 3000L);
        assertTrue(dGas.moveX > 0.5f, "AFK mode must escape poison gas immediately!");

        ShellyVision.Observation inBushCloseEnemy = new ShellyVision.Observation();
        inBushCloseEnemy.inMatch = true;
        inBushCloseEnemy.inBush = true;
        inBushCloseEnemy.hasEnemy = true;
        inBushCloseEnemy.enemyDx = 0.08f;
        inBushCloseEnemy.enemyRange = 0.34f;
        inBushCloseEnemy.ammoCount = 3;
        ShellyBrain.Decision dFight = afkBrain.decide(inBushCloseEnemy, afkCfg, 2.22f, 4000L);
        assertTrue(dFight.fireAttack, "AFK mode must fight back when enemy walks point-blank into bush!");

        // 2. Real frames from second recorded video (shelly_bot_20261220_014914.mp4)
        File dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames");
        File f06 = new File(dir, "f_006.jpg");
        File f08 = new File(dir, "f_008.jpg");
        File f22 = new File(dir, "f_022.jpg");
        File f31 = new File(dir, "f_031.jpg");
        File f39 = new File(dir, "f_039.jpg");
        File f47 = new File(dir, "f_047.jpg");
        File f55 = new File(dir, "f_055.jpg");
        File f69 = new File(dir, "f_069.jpg");
        if (!f06.exists() || !f47.exists() || !f69.exists()) {
            return;
        }

        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;

        // f_006: adjacent 8500 crate MUST NOT be erased by self-exclusion, and red REC pill at y<0.09 MUST NOT be an enemy!
        ShellyVision.Observation o06 = analyzeImageFile(new ShellyVision(), f06, cfg);
        assertTrue(!o06.hasEnemy, "f_006: red REC pill at top must NOT be enemy, got (" + o06.enemyX + "," + o06.enemyY + ")");
        assertTrue(o06.hasPowerBox && o06.boxRange <= 0.45f,
                "f_006: point-blank 8500 box next to Shelly must be detected (range<=0.45), got hasBox="
                        + o06.hasPowerBox + " r=" + o06.boxRange);
        ShellyBrain.Decision d06 = new ShellyBrain().decide(o06, cfg, 1280f / 576f, 1000L);
        assertTrue(d06.spamAttack && d06.fireAttack, "f_006: Shelly next to 8500 box with clear radar must spam attack!");

        // f_008: Shelly's neon-green foot ring next to crate must NOT pull selfY down to 0.63!
        ShellyVision.Observation o08 = analyzeImageFile(new ShellyVision(), f08, cfg);
        assertTrue(o08.selfY <= 0.56f, "f_008: selfY must stay on Shelly (~0.49), not foot ring (0.63); got " + o08.selfY);

        // f_022: adjacent 1020 crate must be detected close (<=0.45)!
        ShellyVision.Observation o22 = analyzeImageFile(new ShellyVision(), f22, cfg);
        assertTrue(o22.hasPowerBox && o22.boxRange <= 0.45f,
                "f_022: point-blank 1020 box must be detected (range<=0.45), got r=" + o22.boxRange);

        // f_031: real enemy 3-й бот at (0.56, 0.26) detected cleanly
        ShellyVision.Observation o31 = analyzeImageFile(new ShellyVision(), f31, cfg);
        assertTrue(o31.hasEnemy && o31.enemyRange < 0.85f,
                "f_031: real enemy 3-й бот must be detected, got enemy=" + o31.hasEnemy + " r=" + o31.enemyRange);

        // f_039: Поражение immediately after death must detect bottom-center Выйти (not falsely report hasCombatHud!)
        ShellyVision.Observation o39 = analyzeImageFile(new ShellyVision(), f39, cfg);
        assertTrue(!o39.hasCombatHud && o39.hasExitBtn,
                "f_039: Поражение screen must immediately detect Выйти (!hasCombatHud && hasExitBtn); hud="
                        + o39.hasCombatHud + " exit=" + o39.hasExitBtn);

        // f_047 & f_055: Blue "Место: 9" screen with bottom-right blue "ВЫЙТИ" button MUST tap Exit!
        ShellyVision.Observation o47 = analyzeImageFile(new ShellyVision(), f47, cfg);
        assertTrue(o47.hasExitBtn && o47.exitBtnX > 0.78f && o47.exitBtnY > 0.84f,
                "f_047: Место:9 blue results screen must detect bottom-right ВЫЙТИ, got exit="
                        + o47.hasExitBtn + " (" + o47.exitBtnX + "," + o47.exitBtnY + ") hud=" + o47.hasCombatHud);

        ShellyVision.Observation o55 = analyzeImageFile(new ShellyVision(), f55, cfg);
        assertTrue(o55.hasExitBtn && o55.exitBtnX > 0.78f && o55.exitBtnY > 0.84f,
                "f_055: Место:9 screen must detect bottom-right blue ВЫЙТИ");

        // f_069: Lobby with big yellow "ИГРАТЬ" button must tap Play Again!
        ShellyVision.Observation o69 = analyzeImageFile(new ShellyVision(), f69, cfg);
        assertTrue(o69.hasLobbyPlayBtn && o69.playBtnX > 0.78f && o69.playBtnY > 0.82f,
                "f_069: Lobby yellow ИГРАТЬ button must be detected");

        // f_033: Must reject red damage popup "2440" below Shelly and target real enemy "3-й бот" above!
        File f33 = new File(dir, "f_033.jpg");
        if (f33.exists()) {
            ShellyVision.Observation o33 = analyzeImageFile(new ShellyVision(), f33, cfg);
            assertTrue(o33.selfY <= 0.54f, "f_033: selfY must lock onto damaged 4220 HP bar (~0.49), not foot ring; got " + o33.selfY);
            assertTrue(o33.hasEnemy && o33.enemyY < 0.36f,
                    "f_033: must ignore red 2440 damage text and detect real enemy 3-й бот above (enemyY<0.36); got en="
                            + o33.hasEnemy + " y=" + o33.enemyY);
        }
    }

    private static void testPointBlankRapidFireBoxSpamAndObstacleAvoidance() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        cfg.mode = BotConfig.Mode.BALANCED;

        // 1. Point-blank enemy: MUST fire rapidly every ~225ms even if ammoCount misreads 0!
        ShellyBrain pbBrain = new ShellyBrain();
        ShellyVision.Observation pb = new ShellyVision.Observation();
        pb.inMatch = true;
        pb.hasEnemy = true;
        pb.enemyDx = 0.245f * 0.34f;
        pb.enemyRange = 0.34f;
        pb.ammoCount = 0;
        for (int i = 0; i < 4; i++) {
            ShellyBrain.Decision d = pbBrain.decide(pb, cfg, 2.22f, 1000L + i * 225L);
            assertTrue(d.fireAttack && d.autoTapAim && d.closeCombatMove,
                    "Point-blank shot #" + (i + 1) + " must fire unconditionally with closeCombatMove");
        }

        // 2. Box spam persists through 1-frame white hit-flash AND ignores mild distant gas push!
        ShellyBrain boxBrain = new ShellyBrain();
        ShellyVision.Observation boxObs = new ShellyVision.Observation();
        boxObs.inMatch = true;
        boxObs.hasPowerBox = true;
        boxObs.boxDx = 0.08f;
        boxObs.boxRange = 0.42f;
        boxObs.hazardPushX = 0.28f; // mild distant gas
        ShellyBrain.Decision b1 = boxBrain.decide(boxObs, cfg, 2.22f, 2000L);
        assertTrue(b1.spamAttack && b1.fireAttack && b1.moveX == 0f,
                "Close box must spam stationary despite mild distant gas; moveX=" + b1.moveX);

        ShellyVision.Observation flashObs = new ShellyVision.Observation();
        flashObs.inMatch = true;
        flashObs.hasPowerBox = false; // 1-frame white hit-flash occluded crate!
        flashObs.hazardPushX = 0.28f;
        ShellyBrain.Decision b2 = boxBrain.decide(flashObs, cfg, 2.22f, 2210L);
        assertTrue(b2.spamAttack && b2.fireAttack && b2.moveX == 0f,
                "Box spam must persist through brief white hit-flash instead of walking away!");

        // 3. Water/acid obstacle ahead: must deflect tangentially along shoreline instead of pushing head-on!
        ShellyBrain waterBrain = new ShellyBrain();
        ShellyVision.Observation watObs = new ShellyVision.Observation();
        watObs.inMatch = true;
        watObs.hasEnemy = true;
        watObs.enemyDx = 0.245f * 0.85f;
        watObs.enemyDy = 0.02f;
        watObs.enemyRange = 0.85f;
        watObs.waterPushX = -0.85f; // water directly to the right between Shelly and enemy
        watObs.waterPushY = 0f;
        ShellyBrain.Decision dw = waterBrain.decide(watObs, cfg, 2.22f, 3000L);
        assertTrue(Math.abs(dw.moveY) > 0.55f,
                "Must slide tangentially around water bank (|moveY|>0.55), got (" + dw.moveX + "," + dw.moveY + ")");

        // 4. Camera-scroll wall stuck detector triggers EVEN with enemy behind a wall!
        ShellyBrain wallBrain = new ShellyBrain();
        ShellyVision.Observation wallObs = new ShellyVision.Observation();
        wallObs.inMatch = true;
        wallObs.hasEnemy = true;
        wallObs.enemyDx = 0.245f * 0.85f;
        wallObs.enemyDy = 0f;
        wallObs.enemyRange = 0.85f;
        wallObs.cameraMoved = false;
        wallObs.arenaMotion = 5.5f; // noisy animation above old 2.5f threshold!
        ShellyBrain.Decision du = null;
        for (int i = 0; i < 7; i++) {
            du = wallBrain.decide(wallObs, cfg, 2.22f, 4000L + i * 100L);
        }
        assertTrue("Обхід стіни".equals(du.status) && Math.abs(du.moveY) > 0.65f,
                "Must detect wall stuck via cameraMoved=false even when enemy is behind wall! status="
                        + du.status + " move=(" + du.moveX + "," + du.moveY + ")");
    }

    private static void testMultiThemeBushAndInBushDetection() throws Exception {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        int w = 320, h = 144;

        // 1. Desert Showdown map: sandy floor (0xFFE4C696) + wooden crate (0xFFD98738) + golden-yellow bush (0xFFD8BE26)
        int[] desert = new int[w * h];
        Arrays.fill(desert, 0xFFE4C696);
        fillRect(desert, w, h, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39); // Shelly HP bar
        fillRect(desert, w, h, 0.25f, 0.35f, 0.33f, 0.48f, 0xFFD98738); // wooden crate (must NOT be bush)
        fillRect(desert, w, h, 0.60f, 0.30f, 0.72f, 0.46f, 0xFFD8BE26); // desert golden-yellow bush!
        ShellyVision.Observation oDes = new ShellyVision().analyze(desert, w, h, cfg);
        assertTrue(oDes.hasBush && oDes.bushX > 0.58f && oDes.bushX < 0.74f && !oDes.inBush,
                "Desert golden-yellow bush must be detected at x~0.66 without confusing sand/crate; hasBush="
                        + oDes.hasBush + " bx=" + oDes.bushX + " inBush=" + oDes.inBush);

        // 2. Shelly standing INSIDE a 50% semi-transparent faded teal bush (0xFF2F697D blended over dark floor)
        int[] faded = new int[w * h];
        Arrays.fill(faded, 0xFF422C4E);
        fillRect(faded, w, h, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39); // Shelly HP bar -> self=(0.50, 0.49)
        fillRect(faded, w, h, 0.41f, 0.42f, 0.59f, 0.58f, 0xFF2F697D); // 50% semi-transparent teal bush around feet
        ShellyVision.Observation oIn = new ShellyVision().analyze(faded, w, h, cfg);
        assertTrue(oIn.inBush, "Shelly standing inside 50% faded teal bush must report inBush=true!");

        // 3. Real frames: f_01 (classic green bush) & f_006 (teal bush) must detect hasBush=true!
        File f01 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/video_frames/f_01.jpg");
        File f06 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames/f_006.jpg");
        if (f01.exists()) {
            ShellyVision.Observation o01 = analyzeImageFile(new ShellyVision(), f01, cfg);
            assertTrue(o01.hasBush, "f_01: classic green bush must be detected!");
        }
        if (f06.exists()) {
            ShellyVision.Observation o06 = analyzeImageFile(new ShellyVision(), f06, cfg);
            assertTrue(o06.hasBush && !o06.inBush, "f_006: teal Showdown bush must be detected (not inBush yet)!");
        }

        // 4. Out-of-bounds decorative green trees beyond left map fence (when Shelly near left edge selfX=0.34) MUST BE IGNORED!
        int[] edgeTrees = new int[w * h];
        Arrays.fill(edgeTrees, 0xFF422C4E);
        fillRect(edgeTrees, w, h, 0.32f, 0.40f, 0.36f, 0.42f, 0xFF59FF39); // Shelly near left map border -> selfX~0.34
        fillRect(edgeTrees, w, h, 0.04f, 0.16f, 0.18f, 0.42f, 0xFF33BD32); // decorative green trees outside fence!
        ShellyVision.Observation oEdge = new ShellyVision().analyze(edgeTrees, w, h, cfg);
        assertTrue(!oEdge.hasBush, "Out-of-bounds green trees past left fence must NOT be targeted as bush; got bx=" + oEdge.bushX);

        // 5. AFK mode: near edge with no bush -> walks inward toward center; once in bush -> ignores water, mild gas, & distant threats!
        BotConfig afkCfg = new BotConfig();
        afkCfg.botEnabled = true;
        afkCfg.mode = BotConfig.Mode.AFK;
        ShellyBrain afk = new ShellyBrain();
        ShellyVision.Observation edgeNoBush = new ShellyVision.Observation();
        edgeNoBush.inMatch = true;
        edgeNoBush.selfX = 0.34f;
        edgeNoBush.selfY = 0.50f;
        ShellyBrain.Decision dInward = afk.decide(edgeNoBush, afkCfg, 2.22f, 1000L);
        assertTrue(dInward.moveX > 0.7f, "AFK near left border without bush must walk INWARD to center, got moveX=" + dInward.moveX);

        ShellyVision.Observation inBushNoisy = new ShellyVision.Observation();
        inBushNoisy.inMatch = true;
        inBushNoisy.inBush = true;
        inBushNoisy.waterPushX = 0.65f; // water pond right next to bush
        inBushNoisy.hazardPushX = 0.32f; // distant gas on far edge
        inBushNoisy.hasThreat = true;
        inBushNoisy.threatDx = 0.15f;
        ShellyBrain.Decision dStay = afk.decide(inBushNoisy, afkCfg, 2.22f, 2000L);
        assertTrue(dStay.moveX == 0f && dStay.moveY == 0f,
                "AFK inside bush must NOT be dragged out by nearby water, mild distant gas, or stray threat; move=("
                        + dStay.moveX + "," + dStay.moveY + ") st=" + dStay.status);
    }

    private static void testTextMapAndAStar() throws Exception {
        // 1. Real frame f_016 (wall directly below Shelly, open corridor upward, bush inside arena):
        //    TextMap must calibrate dark purple floor, mark bottom wall as '#', and A* for AFK must route UP (dirY < 0), NOT into wall!
        File f16 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames/f_016.jpg");
        if (f16.exists()) {
            BotConfig afkCfg = new BotConfig();
            afkCfg.botEnabled = true;
            afkCfg.mode = BotConfig.Mode.AFK;
            ShellyVision.Observation o16 = analyzeImageFile(new ShellyVision(), f16, afkCfg);
            assertTrue(o16.scene != null && o16.scene.calibrated, "f_016: TextMap must auto-calibrate floor around feet");
            // Directly below Shelly in f_016 is a solid purple wall '#'
            assertTrue(o16.scene.at(o16.scene.selfGx, Math.min(TextMapEngine.GH - 1, o16.scene.selfGy + 2)) == '#',
                    "f_016: solid wall directly below Shelly must be '#' on ASCII text map");
            ShellyBrain.Decision d16 = new ShellyBrain().decide(o16, afkCfg, 1280f / 576f, 1000L);
            assertTrue(d16.moveY < 0.1f,
                    "f_016 AFK A* must route UP out of wall pocket, not down into wall; move=(" + d16.moveX + "," + d16.moveY + ") st=" + d16.status);
        }

        // 2. Synthetic ASCII map A* around a solid '#' wall + LOS check ('#' blocks shot, '~' water does NOT!)
        TextMapEngine eng = new TextMapEngine();
        TextMapEngine.SceneText st = new TextMapEngine.SceneText();
        Arrays.fill(st.grid, '.');
        st.calibrated = true;
        st.selfGx = 6;
        st.selfGy = 7;
        st.grid[7 * TextMapEngine.GW + 6] = '@';
        // Vertical wall at gx=10 from gy=4..13 (leaving gap ONLY at gy=0..3 above!)
        for (int gy = 4; gy < TextMapEngine.GH; gy++) {
            st.grid[gy * TextMapEngine.GW + 10] = '#';
            st.grid[gy * TextMapEngine.GW + 11] = '#';
        }
        // Bush cluster on the other side of the wall at gx=14..15, gy=7..8
        st.grid[7 * TextMapEngine.GW + 14] = '*';
        st.grid[7 * TextMapEngine.GW + 15] = '*';
        st.grid[8 * TextMapEngine.GW + 14] = '*';

        assertTrue(!TextMapEngine.hasLineOfSight(st, 6, 7, 14, 7),
                "Solid '#' wall between (6,7) and (14,7) must block line-of-sight!");
        TextMapEngine.PathStep ps = eng.findPath(st, 1, 0, 0, 2.22f);
        assertTrue(ps.found && ps.dirY < -0.25f,
                "A* must route UP around '#' wall gap to reach bush '*' behind wall; found=" + ps.found + " dir=(" + ps.dirX + "," + ps.dirY + ")");

        // Replace wall with water '~' -> shots MUST pass over water (LOS=true), while A* still routes around water!
        for (int gy = 4; gy < TextMapEngine.GH; gy++) {
            st.grid[gy * TextMapEngine.GW + 10] = '~';
            st.grid[gy * TextMapEngine.GW + 11] = '~';
        }
        assertTrue(TextMapEngine.hasLineOfSight(st, 6, 7, 14, 7),
                "Water '~' must NOT block Shelly's shotgun line-of-sight!");
        TextMapEngine.PathStep psW = eng.findPath(st, 1, 0, 0, 2.22f);
        assertTrue(psW.found && psW.dirY < -0.25f,
                "A* must route around '~' water to reach bush!");

        // SURVIVAL / AMBUSH seeking a bush behind a '#' wall MUST route via A* AROUND the wall, not straight through!
        BotConfig survBushCfg = new BotConfig();
        survBushCfg.botEnabled = true;
        survBushCfg.mode = BotConfig.Mode.SURVIVAL;
        ShellyVision.Observation behindWallBush = new ShellyVision.Observation();
        behindWallBush.inMatch = true;
        behindWallBush.hasBush = true;
        behindWallBush.bushDx = 0.22f;
        behindWallBush.bushDy = 0f;
        behindWallBush.bushRange = 0.90f;
        behindWallBush.scene = st; // wall at gx=10..11 gy=4..13, gap above at gy=0..3, bush at gx=14..15 gy=7
        // Restore solid '#' wall (after water test above)
        for (int gy = 4; gy < TextMapEngine.GH; gy++) {
            st.grid[gy * TextMapEngine.GW + 10] = '#';
            st.grid[gy * TextMapEngine.GW + 11] = '#';
        }
        ShellyBrain.Decision dSurvBush = new ShellyBrain().decide(behindWallBush, survBushCfg, 2.22f, 2000L);
        assertTrue(dSurvBush.moveY < -0.25f,
                "SURVIVAL bush seek must route UP around '#' wall via A*, not walk into wall! move=("
                        + dSurvBush.moveX + "," + dSurvBush.moveY + ") st=" + dSurvBush.status);

        // Radar overlay colors (high-B violet/cyan/magenta/lavender) MUST NEVER hijack selfX/selfY or fake enemy/box/bush!
        int[] radarColors = new int[320 * 144];
        Arrays.fill(radarColors, 0xFF422C4E);
        fillRect(radarColors, 320, 144, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39); // Shelly at center
        fillRect(radarColors, 320, 144, 0.14f, 0.25f, 0.24f, 0.35f, 0xFF00D8FF); // cyan A* path/bush color
        fillRect(radarColors, 320, 144, 0.72f, 0.25f, 0.82f, 0.35f, 0xFFE040FB); // magenta gas color
        fillRect(radarColors, 320, 144, 0.72f, 0.42f, 0.82f, 0.50f, 0xFFF3E5F5); // lavender box color
        fillRect(radarColors, 320, 144, 0.14f, 0.42f, 0.24f, 0.50f, 0xFFFF40B0); // pink enemy circle color
        ShellyVision.Observation rcObs = new ShellyVision().analyze(radarColors, 320, 144, new BotConfig());
        assertTrue(Math.abs(rcObs.selfX - 0.50f) < 0.05f && !rcObs.hasEnemy && !rcObs.hasPowerBox && !rcObs.hasBush,
                "Safe radar colors (B>=170) must NEVER hijack selfX or trigger false enemy/box/bush! selfX=" + rcObs.selfX);

        // Verify radar telemetry HUD box mask prevents any false crimson enemy/bush inside the telemetry panel!
        BotConfig hudCfg = new BotConfig();
        hudCfg.showRadar = true;
        hudCfg.radarHudNx0 = 0.01f;
        hudCfg.radarHudNy0 = 0.11f;
        hudCfg.radarHudNx1 = 0.46f;
        hudCfg.radarHudNy1 = 0.62f;
        int[] hudFrame = new int[320 * 144];
        Arrays.fill(hudFrame, 0xFF422C4E);
        fillRect(hudFrame, 320, 144, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39);
        // Bright crimson & green pixels inside radar telemetry box MUST be ignored!
        fillRect(hudFrame, 320, 144, 0.08f, 0.22f, 0.16f, 0.235f, 0xFFE51025);
        fillRect(hudFrame, 320, 144, 0.08f, 0.30f, 0.20f, 0.42f, 0xFF33BD32);
        ShellyVision.Observation hudObs = new ShellyVision().analyze(hudFrame, 320, 144, hudCfg);
        assertTrue(!hudObs.hasEnemy && !hudObs.hasBush,
                "Radar telemetry panel bounds must be completely masked out from enemy & bush scans!");

        // Plain wooden map wall crate (reddish rim + tan wood + bright snow/floor highlight above, NO black HP bar outline)
        // MUST NOT be detected as Power Cube box!
        int[] wallCrate = new int[320 * 144];
        Arrays.fill(wallCrate, 0xFF422C4E);
        fillRect(wallCrate, 320, 144, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39);
        fillRect(wallCrate, 320, 144, 0.59f, 0.39f, 0.65f, 0.41f, 0xFFE8E8E8); // bright white snow/highlight above crate, NO black HP outline!
        fillRect(wallCrate, 320, 144, 0.60f, 0.41f, 0.635f, 0.422f, 0xFFD02030); // reddish top trim
        fillRect(wallCrate, 320, 144, 0.59f, 0.43f, 0.65f, 0.53f, 0xFFD98738); // plain tan wooden wall box
        ShellyVision.Observation wcObs = new ShellyVision().analyze(wallCrate, 320, 144, new BotConfig());
        assertTrue(!wcObs.hasPowerBox && !wcObs.hasEnemy,
                "Plain wooden wall crate with bright snow above (no black HP border) must NOT be detected as Power Cube box or enemy!");

        // Bright neon/metallic green industrial pipe MUST NOT be detected as a bush!
        int[] pipeFrame = new int[320 * 144];
        Arrays.fill(pipeFrame, 0xFF422C4E);
        fillRect(pipeFrame, 320, 144, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39);
        fillRect(pipeFrame, 320, 144, 0.62f, 0.30f, 0.72f, 0.45f, 0xFF28DE38); // bright green sewer pipe
        ShellyVision.Observation pipeObs = new ShellyVision().analyze(pipeFrame, 320, 144, new BotConfig());
        assertTrue(!pipeObs.hasBush, "Bright neon green industrial pipe must NOT be detected as bush!");

        // Strict 1-tile wall LOS: even at point-blank (r=0.25) across a 1-tile wall, Shelly MUST NOT shoot normal attack!
        TextMapEngine.SceneText thinWall = new TextMapEngine.SceneText();
        Arrays.fill(thinWall.grid, '.');
        thinWall.calibrated = true;
        thinWall.selfGx = 10;
        thinWall.selfGy = 7;
        thinWall.grid[7 * TextMapEngine.GW + 10] = '@';
        thinWall.grid[7 * TextMapEngine.GW + 11] = '#'; // single 1-tile wall right between Shelly and enemy!
        thinWall.grid[7 * TextMapEngine.GW + 12] = 'E';
        thinWall.enemyLos = TextMapEngine.hasLineOfSight(thinWall, 10, 7, 12, 7);
        assertTrue(!thinWall.enemyLos, "Single 1-tile '#' wall right between player and enemy MUST block LOS!");

        ShellyVision.Observation behindWall = new ShellyVision.Observation();
        behindWall.inMatch = true;
        behindWall.hasEnemy = true;
        behindWall.enemyDx = 0.06f;
        behindWall.enemyRange = 0.25f;
        behindWall.ammoCount = 3;
        behindWall.scene = thinWall;
        BotConfig wallCfg = new BotConfig();
        wallCfg.botEnabled = true;
        ShellyBrain.Decision dWall = new ShellyBrain().decide(behindWall, wallCfg, 2.22f, 1000L);
        assertTrue(!dWall.fireAttack && !dWall.tapGadget,
                "Shelly MUST NOT waste normal attack or gadget shooting into a 1-tile wall at point-blank!");
    }

    private static void testPylaOnnxNeuralEngineOnRealFrames() throws Exception {
        File entModel = new File("app/vendor/models/mainInGameModel.onnx");
        File tileModel = new File("app/vendor/models/tileDetector.onnx");
        File f16 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames/f_016.jpg");
        File f33 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames/f_033.jpg");
        File t05 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run_frames/t_005.jpg");
        if (!entModel.exists() || !tileModel.exists() || !f16.exists() || !f33.exists() || !t05.exists()) {
            return;
        }

        PylaOnnxDetector pyla = new PylaOnnxDetector();
        try {
            pyla.initFromFiles(entModel, tileModel);
            assertTrue(pyla.isReady(), "PylaOnnxDetector must initialize both ONNX sessions cleanly");

            BotConfig cfg = new BotConfig();
            cfg.botEnabled = true;

            // 1. f_033.jpg: Neural model must find player ~(0.50,0.52) and real enemy ~(0.57,0.24) with ZERO 2440 noise!
            int[] px33 = loadScaledArgb(f33, 320, 144);
            ShellyVision vis = new ShellyVision();
            ShellyVision.Observation o33 = vis.analyze(px33, 320, 144, cfg);
            PylaOnnxDetector.PylaResult r33 = pyla.inferSync(px33, 320, 144, 1000L);
            vis.applyPylaResult(o33, r33);
            assertTrue(o33.pylaAiActive && r33.hasPlayer && r33.hasEnemy,
                    "PylaAI ONNX must detect both player & real enemy on f_033");
            assertTrue(o33.enemyY < 0.34f && Math.abs(o33.selfX - 0.50f) < 0.06f,
                    "PylaAI f_033 enemy foot must be on 3-й бот (y<0.34), got (" + o33.enemyX + "," + o33.enemyY + ")");

            // 2. f_016.jpg: Neural terrain + A* in AFK mode must route UP out of corridor toward bush '*' (ignoring bottom wall '#')!
            int[] px16 = loadScaledArgb(f16, 320, 144);
            ShellyVision vis16 = new ShellyVision();
            ShellyVision.Observation o16 = vis16.analyze(px16, 320, 144, cfg);
            vis16.applyPylaResult(o16, pyla.inferSync(px16, 320, 144, 2000L));
            assertTrue(o16.pylaAiActive && !o16.hasEnemy && o16.hasBush,
                    "PylaAI f_016 must find neural bushes & zero false enemies");
            cfg.mode = BotConfig.Mode.AFK;
            ShellyBrain.Decision d16 = new ShellyBrain().decide(o16, cfg, 1280f / 576f, 2000L);
            assertTrue(d16.moveY < 0.1f,
                    "PylaAI f_016 AFK A* must route UP out of wall pocket toward bush; move=(" + d16.moveX + "," + d16.moveY + ")");

            // 3. t_005.jpg at native 640x288: acid rivers (~), bushes (*), Power Cube box + clear boxLos!
            int[] px05 = loadScaledArgb(t05, 640, 288);
            PylaOnnxDetector.PylaResult r05 = pyla.inferSync(px05, 640, 288, 3000L);
            int waterCells = 0, bushCells = 0;
            for (char c : r05.grid) {
                if (c == '~') waterCells++;
                else if (c == '*') bushCells++;
            }
            assertTrue(r05.hasPlayer && !r05.hasEnemy && waterCells >= 25 && bushCells >= 10,
                    "PylaAI t_005 must detect acid rivers (~) and bushes (*); water=" + waterCells + " bush=" + bushCells);
            assertTrue(r05.hasElementsModel && r05.hasPowerBox,
                    "PylaGamemodeElementsDetectorV1 must detect real 8500 Power Cube box on t_005! hasElem="
                            + r05.hasElementsModel + " hasBox=" + r05.hasPowerBox);

            // 3b. f_027.jpg at native 640x288: dropped green Power Cube MUST be detected!
            File f27 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run2_frames/f_027.jpg");
            if (f27.exists()) {
                int[] px27 = loadScaledArgb(f27, 640, 288);
                PylaOnnxDetector.PylaResult r27 = pyla.inferSync(px27, 640, 288, 3500L);
                assertTrue(r27.hasPowerCube, "f_027 at 640x288 must detect dropped green power_cube! conf=" + r27.cubeConf);
            }

            // 3c. bot_run3 v_085.jpg: dropped green cube INSIDE poison gas ('X') MUST be rejected so bot never suicides into gas!
            File v85 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run3_frames/v_085.jpg");
            if (v85.exists()) {
                int[] px85 = loadScaledArgb(v85, 640, 288);
                int[] px85Small = loadScaledArgb(v85, 320, 144);
                ShellyVision vis85 = new ShellyVision();
                ShellyVision.Observation o85 = vis85.analyze(px85Small, 320, 144, cfg);
                PylaOnnxDetector.PylaResult r85 = pyla.inferSync(px85, 640, 288, 3600L);
                vis85.applyPylaResult(o85, r85);
                assertTrue(!o85.hasPowerCube, "v_085: power_cube sitting inside poison gas ('X') must be rejected!");
            }

            // 3d. bot_run3 v_106.jpg: player standing on open purple floor with green foot-ring MUST NOT report inBush=true!
            File v106 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run3_frames/v_106.jpg");
            if (v106.exists()) {
                int[] px106Small = loadScaledArgb(v106, 320, 144);
                ShellyVision.Observation o106 = new ShellyVision().analyze(px106Small, 320, 144, cfg);
                assertTrue(!o106.inBush, "v_106: green player foot ring on open floor must NOT report inBush=true!");
                assertTrue(!ShellyVision.isBotVisionOverlayBlindingCapture(px106Small, 320, 144),
                        "v_106: real dark-purple Brawl Stars arena must NOT trigger Bot-Vision self-blindness guard!");
            }
            int[] opaqueBg = new int[320 * 144];
            Arrays.fill(opaqueBg, 0xFF0B0A14);
            assertTrue(ShellyVision.isBotVisionOverlayBlindingCapture(opaqueBg, 320, 144),
                    "Solid Bot-Vision background (0xFF0B0A14) MUST trigger self-blindness guard!");

            // 3e. Real bot_run4 v_041.jpg ("Место: 5" with yellow ИГРАТЬ СНОВА + blue ВЫЙТИ): MUST click ИГРАТЬ СНОВА!
            File v41 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_041.jpg");
            if (v41.exists()) {
                ShellyVision.Observation o41 = analyzeImageFile(new ShellyVision(), v41, cfg);
                assertTrue(o41.hasLobbyPlayBtn && !o41.hasExitBtn && o41.playBtnX >= 0.64f && o41.playBtnX <= 0.81f,
                        "v_041 Место:5 must click yellow ИГРАТЬ СНОВА (0.64..0.81), not blue ВЫЙТИ! play="
                                + o41.hasLobbyPlayBtn + " x=" + o41.playBtnX + " exit=" + o41.hasExitBtn);
            }

            // 3f. Real bot_run4 v_044.jpg ("Найдено игроков: 2 из 10"): MUST detect matchmaking and NEVER tap Exit!
            File v44 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_044.jpg");
            if (v44.exists()) {
                ShellyVision.Observation o44 = analyzeImageFile(new ShellyVision(), v44, cfg);
                assertTrue(o44.inMatchmaking && !o44.hasExitBtn && !o44.hasLobbyPlayBtn,
                        "v_044 Matchmaking screen must set inMatchmaking and NEVER press Exit! mm="
                                + o44.inMatchmaking + " exit=" + o44.hasExitBtn);
            }

            // 3g. Real bot_run4 v_074.jpg: point-blank enemy 5900 right next to player MUST stay locked (<0.45) even with stale PylaAI!
            File v74 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_074.jpg");
            if (v74.exists()) {
                ShellyVision vis74 = new ShellyVision();
                ShellyVision.Observation o74 = analyzeImageFile(vis74, v74, cfg);
                PylaOnnxDetector.PylaResult stalePyla = new PylaOnnxDetector.PylaResult();
                stalePyla.hasPlayer = true; stalePyla.playerX = 0.50f; stalePyla.playerY = 0.50f;
                stalePyla.hasEnemy = true; stalePyla.enemyX = 0.68f; stalePyla.enemyY = 0.74f; // 1.5s stale ghost!
                stalePyla.lastInferMs = 900;
                vis74.applyPylaResult(o74, stalePyla);
                assertTrue(o74.hasEnemy && o74.enemyRange < 0.45f,
                        "v_074: live <1ms point-blank enemy 5900 must beat 900ms stale PylaAI ghost! r=" + o74.enemyRange);

                // When PylaAI sees ZERO enemies, a color-heuristic red wall/crate MUST NEVER create a fake enemy!
                ShellyVision.Observation oFake = new ShellyVision.Observation();
                oFake.inMatch = true;
                oFake.hasEnemy = true;
                oFake.enemyX = 0.62f;
                oFake.enemyY = 0.48f;
                PylaOnnxDetector.PylaResult noEnemyPyla = new PylaOnnxDetector.PylaResult();
                noEnemyPyla.hasPlayer = true; noEnemyPyla.playerX = 0.50f; noEnemyPyla.playerY = 0.50f;
                noEnemyPyla.hasEnemy = false;
                vis74.applyPylaResult(oFake, noEnemyPyla);
                assertTrue(!oFake.hasEnemy,
                        "When PylaAI sees ZERO enemies, color-heuristic red wall/crate must NEVER become a fake enemy!");
            }

            // 3h. Real bot_run4 v_101 (80% green HP), v_086 (71% green HP), & v_116 (22% red low HP) via live PylaAI fusion!
            File v101 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_101.jpg");
            File v086 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_086.jpg");
            File v116 = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run4_frames/v_116.jpg");
            if (v101.exists() && v086.exists() && v116.exists()) {
                ShellyVision v101Vis = new ShellyVision();
                ShellyVision.Observation o101 = v101Vis.analyze(loadScaledArgb(v101, 320, 144), 320, 144, cfg);
                v101Vis.applyPylaResult(o101, pyla.inferSync(loadScaledArgb(v101, 640, 288), 640, 288, 4000L));

                ShellyVision v086Vis = new ShellyVision();
                ShellyVision.Observation o086 = v086Vis.analyze(loadScaledArgb(v086, 320, 144), 320, 144, cfg);
                v086Vis.applyPylaResult(o086, pyla.inferSync(loadScaledArgb(v086, 640, 288), 640, 288, 4100L));

                ShellyVision v116Vis = new ShellyVision();
                ShellyVision.Observation o116 = v116Vis.analyze(loadScaledArgb(v116, 320, 144), 320, 144, cfg);
                v116Vis.applyPylaResult(o116, pyla.inferSync(loadScaledArgb(v116, 640, 288), 640, 288, 4200L));

                assertTrue(o101.selfHp >= 0.65f, "v_101 (3140 green HP) must read >=65% HP, got " + o101.selfHp);
                assertTrue(o086.selfHp >= 0.60f, "v_086 (2782 green HP) must read >=60% HP, got " + o086.selfHp);
                assertTrue(o116.selfHp < 0.45f, "v_116 (844 low red HP) must read <45% HP, got " + o116.selfHp);
            }

            BotConfig healCfg = new BotConfig();
            healCfg.botEnabled = true;
            healCfg.mode = BotConfig.Mode.PYLA_AI;
            ShellyBrain healBrain = new ShellyBrain();
            ShellyVision.Observation lowHpOuter = new ShellyVision.Observation();
            lowHpOuter.inMatch = true;
            lowHpOuter.hasEnemy = true;
            lowHpOuter.ammoCount = 3;
            lowHpOuter.selfHp = 0.42f; // <50% HP!
            lowHpOuter.enemyDx = 0.245f * 0.65f;
            lowHpOuter.enemyRange = 0.65f; // 2nd ring (outside 0.45 smallest ring)
            ShellyBrain.Decision dh1 = healBrain.decide(lowHpOuter, healCfg, 2.22f, 1000L);
            assertTrue(!dh1.fireAttack && !dh1.fireSuper && !dh1.tapGadget,
                    "Below 50% HP must NOT shoot enemies in 2nd ring (>0.45) so passive healing triggers!");

            // Inside 1st smallest ring (<=0.45): MUST still shoot for point-blank self-defense!
            lowHpOuter.enemyDx = 0.245f * 0.35f;
            lowHpOuter.enemyRange = 0.35f;
            ShellyBrain.Decision dhClose = healBrain.decide(lowHpOuter, healCfg, 2.22f, 1300L);
            assertTrue(dhClose.fireAttack, "Below 50% HP must still shoot point-blank enemy inside smallest ring (<=0.45)!");

            // Once HP recovers (>=75%), MUST resume shooting enemies in the 2nd ring!
            lowHpOuter.selfHp = 0.80f;
            lowHpOuter.enemyDx = 0.245f * 0.65f;
            lowHpOuter.enemyRange = 0.65f;
            ShellyBrain.Decision dhHealed = healBrain.decide(lowHpOuter, healCfg, 2.22f, 1700L);
            assertTrue(dhHealed.fireAttack, "After HP recovers (>=75%), must resume shooting in 2nd ring!");

            // Critical low HP (<30%): NEVER shoot (even point-blank with Super/Hyper/Gadget ready) and retreat AWAY from enemy!
            for (BotConfig.Mode critMode : new BotConfig.Mode[]{BotConfig.Mode.PYLA_AI, BotConfig.Mode.RUSH, BotConfig.Mode.BALANCED}) {
                BotConfig critCfg = new BotConfig();
                critCfg.botEnabled = true;
                critCfg.mode = critMode;
                ShellyVision.Observation critObs = new ShellyVision.Observation();
                critObs.inMatch = true;
                critObs.hasEnemy = true;
                critObs.ammoCount = 3;
                critObs.superReady = true;
                critObs.hyperReady = true;
                critObs.gadgetReady = true;
                critObs.selfHp = 0.25f; // <30% HP!
                critObs.enemyDx = 0.245f * 0.30f; // enemy to the RIGHT, point-blank
                critObs.enemyDy = 0f;
                critObs.enemyRange = 0.30f;
                ShellyBrain.Decision dCrit = new ShellyBrain().decide(critObs, critCfg, 2.22f, 2000L);
                assertTrue(!dCrit.fireAttack && !dCrit.fireSuper && !dCrit.tapHyper && !dCrit.tapGadget,
                        "Below 30% HP in " + critMode + " must NOT fire attack/super/hyper/gadget at all!");
                assertTrue(dCrit.moveX < -0.50f,
                        "Below 30% HP in " + critMode + " must retreat AWAY from enemy on right! moveX=" + dCrit.moveX);
            }

            // 4. Dropped green Power Cube pickup: Shelly walks straight to cube without wasting ammo!
            ShellyVision.Observation cubeObs = new ShellyVision.Observation();
            cubeObs.inMatch = true;
            cubeObs.hasPowerCube = true;
            cubeObs.cubeX = 0.68f;
            cubeObs.cubeY = 0.50f;
            cubeObs.cubeDx = 0.18f;
            cubeObs.cubeDy = 0f;
            cubeObs.cubeRange = 0.73f;
            BotConfig pickCfg = new BotConfig();
            pickCfg.botEnabled = true;
            ShellyBrain.Decision dCube = new ShellyBrain().decide(cubeObs, pickCfg, 2.22f, 4000L);
            assertTrue(dCube.moveX > 0.75f && !dCube.fireAttack,
                    "Shelly must walk directly to pick up dropped green Power Cube without shooting it! moveX="
                            + dCube.moveX + " fire=" + dCube.fireAttack);
            // 5. PYLA_AI mode: avoids poison gas, approaches enemy >0.42 & fires in range, blocks shot through wall!
            BotConfig pylaCfg = new BotConfig();
            pylaCfg.botEnabled = true;
            pylaCfg.mode = BotConfig.Mode.PYLA_AI;
            ShellyBrain pylaBrain = new ShellyBrain();

            ShellyVision.Observation pylaFight = new ShellyVision.Observation();
            pylaFight.inMatch = true;
            pylaFight.hasEnemy = true;
            pylaFight.enemyDx = 0.245f * 0.65f;
            pylaFight.enemyDy = 0f;
            pylaFight.enemyRange = 0.65f;
            pylaFight.superReady = true;
            pylaFight.hyperReady = true;
            ShellyBrain.Decision dpOuter = pylaBrain.decide(pylaFight, pylaCfg, 2.22f, 4800L);
            assertTrue(dpOuter.moveX > 0.5f && !dpOuter.tapHyper && !dpOuter.fireSuper,
                    "Outside small radius (0.65 > 0.45) with Hyper+Super ready: hold BOTH until small radius so Super never fires before Hyper!");

            pylaFight.enemyDx = 0.245f * 0.40f;
            pylaFight.enemyRange = 0.40f; // inside small radius (<=0.45) WITH Super ready -> pop Hypercharge first!
            ShellyBrain.Decision dp1 = pylaBrain.decide(pylaFight, pylaCfg, 2.22f, 5000L);
            assertTrue(dp1.tapHyper && !dp1.fireSuper,
                    "PYLA_AI mode must pop Hypercharge FIRST inside small radius (<=0.45) when Super is also ready!");

            ShellyBrain.Decision dpWait = pylaBrain.decide(pylaFight, pylaCfg, 2.22f, 5080L);
            assertTrue(!dpWait.fireSuper, "Must wait >=220ms after Hypercharge tap before firing Super so Hyper activates first!");

            pylaFight.hyperReady = false;
            ShellyBrain.Decision dp2 = pylaBrain.decide(pylaFight, pylaCfg, 2.22f, 5300L);
            assertTrue(dp2.fireSuper, "PYLA_AI mode must fire Super right after Hypercharge activation delay!");

            pylaFight.superReady = false;
            pylaFight.enemyRange = 0.30f; // inside safe_range (0.42) -> must step back while attacking!
            pylaFight.enemyDx = 0.245f * 0.30f;
            ShellyBrain.Decision dp3 = pylaBrain.decide(pylaFight, pylaCfg, 2.22f, 5600L);
            assertTrue(dp3.moveX < -0.5f && dp3.fireAttack,
                    "PYLA_AI mode inside safe_range (0.30<=0.42) must step back while firing! moveX=" + dp3.moveX);

            // 6. Real bot_run5 (Ash Showdown) regressions:
            //    a) Self-confusion fix (v_217, v_218, v_219): Ash's red HP/rage bar must NOT override real enemy with r<0.15!
            //    b) Ready Hypercharge (v_224) & Super (v_222) vs partial rings (v_152, v_155, v_217, v_219, v_220, v_223)
            //    c) Loading / Matchmaking 10/10 / Battle Card screens (v_002..v_117) must stay !inMatch && !hasExitBtn && !hasLobbyPlayBtn!
            //    d) Fused live+neural poison gas (v_152, v_153, v_222 flash, v_223) vs 0 false gas on v_021, v_055, v_093!
            File run5Dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run5_frames");
            if (new File(run5Dir, "v_224.jpg").exists()) {
                BotConfig r5Cfg = new BotConfig();
                r5Cfg.botEnabled = true;
                r5Cfg.showRadar = true;
                r5Cfg.overlayNx0 = 0.30f; r5Cfg.overlayNx1 = 0.70f; r5Cfg.overlayNy0 = 0.0f; r5Cfg.overlayNy1 = 0.11f;
                r5Cfg.radarHudNx0 = 0.01f; r5Cfg.radarHudNx1 = 0.25f; r5Cfg.radarHudNy0 = 0.11f; r5Cfg.radarHudNy1 = 0.27f;

                String[] nonMatchFrames = {"v_002.jpg", "v_007.jpg", "v_008.jpg", "v_109.jpg", "v_111.jpg", "v_113.jpg", "v_115.jpg", "v_116.jpg", "v_117.jpg"};
                for (String nm : nonMatchFrames) {
                    ShellyVision.Observation onm = new ShellyVision().analyze(loadScaledArgb(new File(run5Dir, nm), 320, 144), 320, 144, r5Cfg);
                    assertTrue(!onm.inMatch && !onm.hasExitBtn && !onm.hasLobbyPlayBtn,
                            "run5 " + nm + " non-match screen must stay idle (!inMatch && !exit && !play); inM="
                                    + onm.inMatch + " exit=" + onm.hasExitBtn + " play=" + onm.hasLobbyPlayBtn);
                }

                // v_217 & v_219: Ash red HP/rage bar must NOT cause self-enemy r<0.45, and partial Hyper/Super must be FALSE!
                for (String sf : new String[]{"v_217.jpg", "v_219.jpg"}) {
                    File f = new File(run5Dir, sf);
                    ShellyVision vSelf = new ShellyVision();
                    ShellyVision.Observation os = vSelf.analyze(loadScaledArgb(f, 320, 144), 320, 144, r5Cfg);
                    vSelf.applyPylaResult(os, pyla.inferSync(loadScaledArgb(f, 640, 288), 640, 288, 6000L));
                    assertTrue(os.inMatch && !os.hyperReady && !os.superReady,
                            "run5 " + sf + " must be inMatch with partial hyper/super=false; hyp=" + os.hyperReady + " sup=" + os.superReady);
                    assertTrue(!os.hasEnemy || os.enemyRange > 0.45f,
                            "run5 " + sf + " must NOT confuse Ash's own red HP/rage bar as close enemy! r=" + os.enemyRange);
                }

                // v_155 (40% Hyper) must be false; v_224 (100% glowing lavender Hyper) must be TRUE; v_222 (100% Super + gas flash) must detect BOTH!
                ShellyVision.Observation o155 = new ShellyVision().analyze(loadScaledArgb(new File(run5Dir, "v_155.jpg"), 320, 144), 320, 144, r5Cfg);
                assertTrue(!o155.hyperReady, "run5 v_155 (40% Hypercharge) must NOT report hyperReady=true!");

                ShellyVision.Observation o224 = new ShellyVision().analyze(loadScaledArgb(new File(run5Dir, "v_224.jpg"), 320, 144), 320, 144, r5Cfg);
                assertTrue(o224.inMatch && o224.hyperReady, "run5 v_224 (100% glowing Hypercharge) MUST report hyperReady=true & inMatch=true!");

                ShellyVision v222 = new ShellyVision();
                ShellyVision.Observation o222 = v222.analyze(loadScaledArgb(new File(run5Dir, "v_222.jpg"), 320, 144), 320, 144, r5Cfg);
                v222.applyPylaResult(o222, pyla.inferSync(loadScaledArgb(new File(run5Dir, "v_222.jpg"), 640, 288), 640, 288, 6100L));
                int gas222 = 0;
                for (char c : o222.scene.grid) if (c == 'X') gas222++;
                assertTrue(o222.superReady && !o222.hyperReady && gas222 >= 12,
                        "run5 v_222 must detect ready Super & >=12 fused poison gas cells even during Frank flash! sup="
                                + o222.superReady + " hyp=" + o222.hyperReady + " gas=" + gas222);

                ShellyVision v055 = new ShellyVision();
                ShellyVision.Observation o055 = v055.analyze(loadScaledArgb(new File(run5Dir, "v_055.jpg"), 320, 144), 320, 144, r5Cfg);
                v055.applyPylaResult(o055, pyla.inferSync(loadScaledArgb(new File(run5Dir, "v_055.jpg"), 640, 288), 640, 288, 6200L));
                int gas055 = 0;
                for (char c : o055.scene.grid) if (c == 'X') gas055++;
                assertTrue(gas055 == 0, "run5 v_055 (acid canals, zero poison gas) must have 0 gas 'X' cells, got " + gas055);
            }

            // 7. Hypercharge requires BOTH Super ready AND enemy inside small radius (<=0.45) in all modes!
            ShellyBrain hypBrain = new ShellyBrain();
            ShellyVision.Observation hypNoSup = new ShellyVision.Observation();
            hypNoSup.inMatch = true;
            hypNoSup.hasEnemy = true;
            hypNoSup.superReady = false;
            hypNoSup.hyperReady = true;
            hypNoSup.enemyDx = 0.245f * 0.40f;
            hypNoSup.enemyRange = 0.40f;
            ShellyBrain.Decision dHypOnly = hypBrain.decide(hypNoSup, pylaCfg, 2.22f, 8000L);
            assertTrue(!dHypOnly.tapHyper, "Hypercharge must NOT activate when Super is NOT ready!");

            hypNoSup.superReady = true;
            ShellyBrain.Decision dHypWithSup = hypBrain.decide(hypNoSup, pylaCfg, 2.22f, 8300L);
            assertTrue(dHypWithSup.tapHyper, "Hypercharge MUST activate when Super is ready AND enemy is in small radius (<=0.45)!");

            // Low-HP (<50%) in PYLA_AI must back off from enemy at 0.65 instead of rushing into melee!
            ShellyBrain lowMoveBrain = new ShellyBrain();
            ShellyVision.Observation lowPyla = new ShellyVision.Observation();
            lowPyla.inMatch = true;
            lowPyla.hasEnemy = true;
            lowPyla.selfHp = 0.35f;
            lowPyla.enemyDx = 0.245f * 0.65f;
            lowPyla.enemyRange = 0.65f;
            ShellyBrain.Decision dLowBack = lowMoveBrain.decide(lowPyla, pylaCfg, 2.22f, 9000L);
            assertTrue(dLowBack.moveX < -0.5f && !dLowBack.fireAttack,
                    "PYLA_AI below 50% HP must back off and hold fire at 0.65 range instead of walking into Frank! moveX=" + dLowBack.moveX);

            // Distant cube (1.50) behind closer enemy (1.05) must NOT hijack movement toward cube!
            ShellyVision.Observation riskyCube = new ShellyVision.Observation();
            riskyCube.inMatch = true;
            riskyCube.hasEnemy = true;
            riskyCube.enemyDx = 0.245f * 1.05f;
            riskyCube.enemyRange = 1.05f;
            riskyCube.hasPowerCube = true;
            riskyCube.cubeDx = -0.245f * 1.50f;
            riskyCube.cubeRange = 1.50f;
            ShellyBrain.Decision dNoDive = new ShellyBrain().decide(riskyCube, pylaCfg, 2.22f, 9500L);
            assertTrue(!"A* збір куба 🟢".equals(dNoDive.status) && !"Збираю куб 🟢".equals(dNoDive.status),
                    "Must NOT dive past closer enemy (1.05) for distant cube (1.50); status=" + dNoDive.status);

            // PYLA_AI with enemy behind U-shaped wall must route via A* through open south gap (moveY > 0.25), not oscillate left/up!
            TextMapEngine.SceneText uWall = new TextMapEngine.SceneText();
            Arrays.fill(uWall.grid, '.');
            uWall.calibrated = true;
            uWall.selfGx = 14; uWall.selfGy = 7;
            uWall.grid[7 * TextMapEngine.GW + 14] = '@';
            for (int gx = 12; gx <= 16; gx++) uWall.grid[5 * TextMapEngine.GW + gx] = '#'; // top wall
            for (int gy = 5; gy <= 8; gy++) {
                uWall.grid[gy * TextMapEngine.GW + 12] = '#'; // left wall
                uWall.grid[gy * TextMapEngine.GW + 16] = '#'; // right wall
            }
            uWall.grid[3 * TextMapEngine.GW + 14] = 'E'; // enemy directly above U-wall
            uWall.enemyLos = TextMapEngine.hasLineOfSight(uWall, 14, 7, 14, 3);
            ShellyVision.Observation uObs = new ShellyVision.Observation();
            uObs.inMatch = true;
            uObs.hasEnemy = true;
            uObs.enemyX = uWall.cellCenterNx(14);
            uObs.enemyY = uWall.cellCenterNy(3);
            uObs.enemyDx = 0f;
            uObs.enemyDy = uObs.enemyY - 0.50f;
            uObs.enemyRange = 0.75f;
            uObs.scene = uWall;
            ShellyBrain.Decision dU = new ShellyBrain().decide(uObs, pylaCfg, 2.22f, 9800L);
            assertTrue(dU.moveY > 0.25f,
                    "PYLA_AI inside U-shaped wall pocket with enemy above must route SOUTH out of pocket via A*! move=("
                            + dU.moveX + "," + dU.moveY + ") st=" + dU.status);

            // 8. bot_run6 regressions:
            //    a) L-shaped wall/acid-canal directly above & right while poison gas pushes UP-RIGHT:
            //       A* gas escape MUST route around the barrier (moveY > 0.1f / moveX > 0.2f), NOT ram UP into wall!
            TextMapEngine.SceneText gasPocket = new TextMapEngine.SceneText();
            Arrays.fill(gasPocket.grid, '.');
            gasPocket.calibrated = true;
            gasPocket.selfGx = 14; gasPocket.selfGy = 7;
            gasPocket.grid[7 * TextMapEngine.GW + 14] = '@';
            // Gas on left (gx<=11) and bottom (gy>=11)
            for (int gy = 0; gy < TextMapEngine.GH; gy++) {
                for (int gx = 0; gx <= 11; gx++) gasPocket.grid[gy * TextMapEngine.GW + gx] = 'X';
            }
            for (int gy = 11; gy < TextMapEngine.GH; gy++) {
                for (int gx = 0; gx < TextMapEngine.GW; gx++) gasPocket.grid[gy * TextMapEngine.GW + gx] = 'X';
            }
            // Horizontal acid canal & pipe wall directly above/right of player (gy=5..6, gx=13..20), open gap below at gy=8..10!
            for (int gx = 13; gx <= 20; gx++) {
                gasPocket.grid[5 * TextMapEngine.GW + gx] = '~';
                gasPocket.grid[6 * TextMapEngine.GW + gx] = '#';
            }
            ShellyVision.Observation gasTrapObs = new ShellyVision.Observation();
            gasTrapObs.inMatch = true;
            gasTrapObs.inPoisonGas = true;
            gasTrapObs.hazardPushX = 0.85f;
            gasTrapObs.hazardPushY = -0.55f; // raw vector points UP-RIGHT directly into '#' wall!
            gasTrapObs.scene = gasPocket;
            ShellyBrain.Decision dGasEsc = new ShellyBrain().decide(gasTrapObs, pylaCfg, 2.22f, 10200L);
            assertTrue(dGasEsc.moveX > 0.20f && dGasEsc.moveY >= -0.05f,
                    "A* gas escape must route AROUND overhead '#' wall instead of ramming UP into it! move=("
                            + dGasEsc.moveX + "," + dGasEsc.moveY + ") st=" + dGasEsc.status);

            //    b) Real bot_run6 frames: v_074 pulsing Super MUST be true; v_092 & v_135 Hypercharge true + partial Super false!
            File run6Dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run6_frames");
            if (new File(run6Dir, "v_074.jpg").exists()) {
                BotConfig r6Cfg = new BotConfig();
                r6Cfg.botEnabled = true;
                ShellyVision.Observation r6_74 = new ShellyVision().analyze(loadScaledArgb(new File(run6Dir, "v_074.jpg"), 320, 144), 320, 144, r6Cfg);
                assertTrue(r6_74.superReady && !r6_74.hyperReady,
                        "run6 v_074 pulsing golden Super must be superReady=true! sup=" + r6_74.superReady);
                ShellyVision.Observation r6_135 = new ShellyVision().analyze(loadScaledArgb(new File(run6Dir, "v_135.jpg"), 320, 144), 320, 144, r6Cfg);
                assertTrue(!r6_135.superReady && r6_135.hyperReady,
                        "run6 v_135 must detect ready Hypercharge & partial Super=false! sup=" + r6_135.superReady + " hyp=" + r6_135.hyperReady);
            }
            //    c) Real bot_run7 frames: ready Super over teal bush (v_034, v_036) MUST be superReady=true; partial v_025 MUST be false!
            File run7Dir = new File("C:/Users/1/.gemini/antigravity/brain/86e20320-4a82-449a-b64f-7df0f001fe55/scratch/bot_run7_frames");
            if (new File(run7Dir, "v_034.jpg").exists()) {
                BotConfig r7Cfg = new BotConfig();
                r7Cfg.botEnabled = true;
                ShellyVision.Observation r7_34 = new ShellyVision().analyze(loadScaledArgb(new File(run7Dir, "v_034.jpg"), 320, 144), 320, 144, r7Cfg);
                ShellyVision.Observation r7_36 = new ShellyVision().analyze(loadScaledArgb(new File(run7Dir, "v_036.jpg"), 320, 144), 320, 144, r7Cfg);
                ShellyVision.Observation r7_25 = new ShellyVision().analyze(loadScaledArgb(new File(run7Dir, "v_025.jpg"), 320, 144), 320, 144, r7Cfg);
                assertTrue(r7_34.superReady && r7_36.superReady && !r7_25.superReady,
                        "run7 ready Super over teal bush (v_034, v_036) must be true & partial v_025 false! 34="
                                + r7_34.superReady + " 36=" + r7_36.superReady + " 25=" + r7_25.superReady);
            }

            //    d) 30fps camera-scroll compensation for stale tileDetector wall grid:
            //       Simulate camera scrolling RIGHT (unique arena landmarks shift LEFT by 13px = 2 grid cells) ->
            //       a wall '#' recorded at gx=18 in tileTimestampMs=1000 MUST shift left to gx<=17 on obs.scene.grid!
            ShellyVision scrollVis = new ShellyVision();
            int sw = 320, sh = 144;
            int[] fA = new int[sw * sh];
            int[] fB = new int[sw * sh];
            Arrays.fill(fA, 0xFF3A2848);
            Arrays.fill(fB, 0xFF3A2848);
            // Non-periodic landmarks at distinct X/Y positions, shifted LEFT by 13px in fB (player walked right!)
            int[][] rects = {{72, 34, 96, 70}, {118, 66, 134, 108}, {198, 42, 232, 82}, {244, 58, 258, 96}};
            for (int[] rc : rects) {
                for (int y = rc[1]; y <= rc[3]; y++) {
                    for (int x = rc[0]; x <= rc[2]; x++) {
                        fA[y * sw + x] = 0xFF9078A8;
                        if (x - 13 >= 0) fB[y * sw + (x - 13)] = 0xFF9078A8;
                    }
                }
            }
            // Add bright yellow ready Super button so inMatch=true on both synthetic frames
            fillRect(fA, sw, sh, 0.67f, 0.68f, 0.74f, 0.80f, 0xFFFFD600);
            fillRect(fB, sw, sh, 0.67f, 0.68f, 0.74f, 0.80f, 0xFFFFD600);
            scrollVis.recordFrameClock(1000L);
            scrollVis.analyze(fA, sw, sh, new BotConfig());
            scrollVis.recordFrameClock(1100L);
            ShellyVision.Observation oScroll = scrollVis.analyze(fB, sw, sh, new BotConfig());
            PylaOnnxDetector.PylaResult staleTile = new PylaOnnxDetector.PylaResult();
            staleTile.hasTileMap = true;
            staleTile.tileTimestampMs = 1000L; // captured on fA BEFORE camera scrolled!
            Arrays.fill(staleTile.grid, '.');
            staleTile.grid[7 * TextMapEngine.GW + 22] = '#';
            scrollVis.applyPylaResult(oScroll, staleTile);
            assertTrue(oScroll.scene.at(22, 7) != '#' && (oScroll.scene.at(20, 7) == '#' || oScroll.scene.at(21, 7) == '#'),
                    "Camera-scroll compensation must shift stale tileDetector '#' wall LEFT when player walks right!");
        } finally {
            pyla.close();
        }
    }

    private static int[] loadScaledArgb(File file, int targetW, int targetH) throws Exception {
        BufferedImage src = ImageIO.read(file);
        BufferedImage scaled = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = scaled.createGraphics();
        g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(src, 0, 0, targetW, targetH, null);
        g2.dispose();
        return scaled.getRGB(0, 0, targetW, targetH, null, 0, targetW);
    }

    private static ShellyVision.Observation analyzeImageFile(ShellyVision vision, File file, BotConfig cfg) throws Exception {
        BufferedImage src = ImageIO.read(file);
        int targetW = 320;
        int targetH = (int) Math.round(320.0 * src.getHeight() / src.getWidth()) & ~1;
        BufferedImage scaled = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = scaled.createGraphics();
        g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(src, 0, 0, targetW, targetH, null);
        g2.dispose();
        int[] argb = scaled.getRGB(0, 0, targetW, targetH, null, 0, targetW);
        return vision.analyze(argb, targetW, targetH, cfg);
    }

    private static void testGadgetHyperchargeAndRange() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        ShellyBrain brain = new ShellyBrain();

        // Enemy outside 100% radar (1.15x): MUST NOT fire or pop Gadget!
        ShellyVision.Observation obsOut = new ShellyVision.Observation();
        obsOut.inMatch = true;
        obsOut.hasEnemy = true;
        obsOut.gadgetReady = true;
        obsOut.ammoCount = 3;
        obsOut.enemyDx = 0.245f * 0.80f;
        obsOut.enemyRange = 0.80f;
        ShellyBrain.Decision dOut = brain.decide(obsOut, cfg, 2.17f, 9000L);
        assertTrue(!dOut.tapGadget && !dOut.fireAttack && !dOut.fireSuper,
                "Bot must NEVER shoot or pop Gadget at enemy outside 0.70 outer radar (0.80)!");

        // Enemy inside outer radar ring (0.66x): Gadget (Clay Pigeons) is ready!
        ShellyVision.Observation obs = new ShellyVision.Observation();
        obs.inMatch = true;
        obs.hasEnemy = true;
        obs.gadgetReady = true;
        obs.liveGadgetX = 0.82f;
        obs.liveGadgetY = 0.88f;
        obs.enemyDx = 0.245f * 0.66f;
        obs.enemyDy = 0f;
        obs.enemyRange = 0.66f;

        ShellyBrain.Decision d1 = brain.decide(obs, cfg, 2.17f, 10000L);
        assertTrue(d1.tapGadget, "Shelly must activate Green Gadget when enemy is at 0.66x inside 0.70 outer radar");

        // Next tick (within 5s Clay Pigeons window): Shelly must fire inside 0.70 outer radar!
        obs.gadgetReady = false;
        ShellyBrain.Decision d2 = brain.decide(obs, cfg, 2.17f, 10500L);
        assertTrue(d2.fireAttack && !d2.autoTapAim,
                "While Clay Pigeons Gadget is active, Shelly must directional-snipe inside 0.70x outer radar");
    }

    private static void testSpawnMapPushAndNoStall() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        ShellyBrain brain = new ShellyBrain();

        // Shelly at bottom spawn (camera clamped -> selfY = 0.68): must push UP (moveY < -0.4) with longHoldMove!
        ShellyVision.Observation spawnObs = new ShellyVision.Observation();
        spawnObs.inMatch = true;
        spawnObs.selfX = 0.50f;
        spawnObs.selfY = 0.68f;

        ShellyBrain.Decision d = brain.decide(spawnObs, cfg, 2.17f, 1000L);
        assertTrue(d.active && d.longHoldMove && d.moveY < -0.4f,
                "Shelly at bottom spawn must hold long movement pushing UP toward mid-map");
    }

    private static void testLobbyAndPlayAgain() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        cfg.autoPlayAgain = true;
        ShellyVision vision = new ShellyVision();
        ShellyBrain brain = new ShellyBrain();

        int w = 320, h = 148;
        int[] frame = new int[w * h];
        Arrays.fill(frame, 0xFF1E3A6E);
        fillRect(frame, w, h, 0.78f, 0.82f, 0.96f, 0.96f, 0xFFFFC107);

        ShellyVision.Observation lobby = vision.analyze(frame, w, h, cfg);
        assertTrue(lobby.hasLobbyPlayBtn && !lobby.inMatch, "Yellow PLAY rectangle must be detected");

        ShellyBrain.Decision d = brain.decide(lobby, cfg, 2.17f, 3000L);
        assertTrue(d.tapPlayAgain && d.playAgainX > 0.78f && d.playAgainY > 0.80f,
                "autoPlayAgain must tap exact centroid of yellow PLAY/PLAY AGAIN button");

        // Showdown death screen: NO green self HP bar + blue bottom "Вийти" (Exit) button -> must tap Exit first!
        int[] sdDead = new int[w * h];
        Arrays.fill(sdDead, 0xFF232536);
        fillRect(sdDead, w, h, 0.77f, 0.84f, 0.94f, 0.95f, 0xFF1E9BF0);
        ShellyVision.Observation deadObs = vision.analyze(sdDead, w, h, cfg);
        assertTrue(deadObs.hasExitBtn && !deadObs.hasLobbyPlayBtn && !deadObs.inMatch,
                "Showdown death screen blue bottom Exit button must be detected when dead");

        ShellyBrain.Decision exitDec = brain.decide(deadObs, cfg, 2.17f, 5000L);
        assertTrue(exitDec.tapPlayAgain && exitDec.playAgainX > 0.76f && exitDec.playAgainY > 0.82f,
                "autoPlayAgain must tap Showdown Exit button first");

        // Post-match blue results screen with bottom-center yellow "Грати знову" AND bottom-right blue "Вийти":
        // MUST prioritize yellow "Грати знову" instead of spamming "Вийти"!
        int[] playAgainCenter = new int[w * h];
        Arrays.fill(playAgainCenter, 0xFF1E4CA8);
        fillRect(playAgainCenter, w, h, 0.40f, 0.83f, 0.60f, 0.95f, 0xFFFFC107); // yellow Play Again at bottom-center
        fillRect(playAgainCenter, w, h, 0.78f, 0.84f, 0.95f, 0.95f, 0xFF1E9BF0); // blue Exit at bottom-right
        ShellyVision.Observation paObs = vision.analyze(playAgainCenter, w, h, cfg);
        assertTrue(paObs.hasLobbyPlayBtn && !paObs.hasExitBtn && paObs.playBtnX > 0.42f && paObs.playBtnX < 0.58f,
                "Bottom-center yellow Play Again must beat blue Exit button! play=" + paObs.hasLobbyPlayBtn + " exit=" + paObs.hasExitBtn);

        // Small letterboxed results-screen yellow "Грати знову" with white text inside + 10% black pillarbox bars + blue Exit:
        int[] letterboxPlay = new int[w * h];
        Arrays.fill(letterboxPlay, 0xFF1E4CA8);
        fillRect(letterboxPlay, w, h, 0.00f, 0.00f, 0.10f, 1.00f, 0xFF000000); // left 10% black bar
        fillRect(letterboxPlay, w, h, 0.90f, 0.00f, 1.00f, 1.00f, 0xFF000000); // right 10% black bar
        fillRect(letterboxPlay, w, h, 0.56f, 0.85f, 0.70f, 0.95f, 0xFF1E9BF0); // blue Exit button
        fillRect(letterboxPlay, w, h, 0.73f, 0.85f, 0.87f, 0.94f, 0xFFFFC107); // smaller yellow Play Again
        fillRect(letterboxPlay, w, h, 0.75f, 0.88f, 0.85f, 0.91f, 0xFFFFFFFF); // white text inside button
        ShellyVision.Observation lbObs = vision.analyze(letterboxPlay, w, h, cfg);
        assertTrue(lbObs.hasLobbyPlayBtn && !lbObs.hasExitBtn && lbObs.playBtnX > 0.73f && lbObs.playBtnX < 0.88f,
                "Small letterboxed yellow Play Again with white text must be detected over blue Exit! play="
                        + lbObs.hasLobbyPlayBtn + " x=" + lbObs.playBtnX + " exit=" + lbObs.hasExitBtn);

        // Alive in match with blue water at bottom-right (self HP bar IS visible) -> must NOT falsely press Exit!
        fillRect(sdDead, w, h, 0.48f, 0.40f, 0.52f, 0.42f, 0xFF59FF39);
        ShellyVision.Observation aliveObs = vision.analyze(sdDead, w, h, cfg);
        assertTrue(!aliveObs.hasExitBtn, "Must NOT detect Exit button while Shelly is alive with green HP bar");
    }

    private static void testBulletDodgeAndCrocodileAmbush() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        ShellyVision vision = new ShellyVision();
        ShellyBrain brain = new ShellyBrain();
        int w = 320, h = 148;
        int[] frame = new int[w * h];

        // 1. Panning over a static red map decoration with NO enemy on screen MUST NOT trigger fake "Ухиляння!"
        Arrays.fill(frame, 0xFF8A4F6A);
        fillRect(frame, w, h, 0.48f, 0.40f, 0.52f, 0.415f, 0xFF59FF39);
        fillRect(frame, w, h, 0.30f, 0.30f, 0.33f, 0.33f, 0xFFFF1028);
        vision.analyze(frame, w, h, cfg);
        Arrays.fill(frame, 0xFF8A4F6A);
        fillRect(frame, w, h, 0.48f, 0.40f, 0.52f, 0.415f, 0xFF59FF39);
        fillRect(frame, w, h, 0.32f, 0.30f, 0.35f, 0.33f, 0xFFFF1028); // shifted red prop, zero enemy
        ShellyVision.Observation noEnemyPan = vision.analyze(frame, w, h, cfg);
        assertTrue(!noEnemyPan.hasThreat, "Red map prop scrolling with NO enemy must NOT trigger fake dodge!");

        // 2. Real incoming bullet cluster flying from visible enemy above toward Shelly MUST trigger dodge!
        ShellyVision vision2 = new ShellyVision();
        Arrays.fill(frame, 0xFF8A4F6A);
        fillRect(frame, w, h, 0.48f, 0.40f, 0.52f, 0.415f, 0xFF59FF39); // Shelly
        fillRect(frame, w, h, 0.47f, 0.14f, 0.53f, 0.155f, 0xFFE81428); // Enemy crimson HP bar directly above
        vision2.analyze(frame, w, h, cfg);

        fillRect(frame, w, h, 0.475f, 0.28f, 0.525f, 0.34f, 0xFFFF1028); // Incoming 2+ cell red projectile between enemy & Shelly
        ShellyVision.Observation obs2 = vision2.analyze(frame, w, h, cfg);
        assertTrue(obs2.hasThreat, "Incoming red bullet cluster from visible enemy must trigger threat");
        obs2.inMatch = true; // synthetic frame has no HUD buttons drawn

        ShellyBrain.Decision dodge = brain.decide(obs2, cfg, 2.17f, 1000L);
        assertTrue(dodge.active && Math.abs(dodge.moveX) > 0.65f, "Must juke horizontally against vertical bullet");

        // Crocodile bush ambush: hold fire while enemy is at 0.95 cone range, strike when <= 0.65!
        cfg.mode = BotConfig.Mode.AMBUSH;
        ShellyVision.Observation bushWait = new ShellyVision.Observation();
        bushWait.inMatch = true;
        bushWait.inBush = true;
        bushWait.hasEnemy = true;
        bushWait.enemyDx = 0.23f;
        bushWait.enemyRange = 0.95f;
        ShellyBrain.Decision waitDec = brain.decide(bushWait, cfg, 2.17f, 5000L);
        assertTrue(waitDec.moveX == 0f && !waitDec.fireAttack, "Crocodile ambush must hold stealth at 0.95 range");
    }

    private static void testGitHubUpdaterParser() {
        assertTrue("volod/shelly-bot".equals(GitHubUpdater.parseRepoSlug("https://github.com/volod/shelly-bot/releases")), "URL slug");
        assertTrue(GitHubUpdater.isNewerVersion("v1.4", "1.3"), "v1.4 > 1.3");
        assertTrue(!GitHubUpdater.isNewerVersion("v1.3", "1.3"), "v1.3 == 1.3");
        String relJson = "{\"tag_name\":\"v6.8\",\"body\":\"ok\",\"assets\":["
                + "{\"browser_download_url\":\"https://github.com/u/r/releases/download/v6.8/ShellyBot.apk\"},"
                + "{\"browser_download_url\":\"https://github.com/u/r/releases/download/v6.8/ShellyBot-x86_64.apk\"}]}";
        GitHubUpdater.ReleaseInfo armRel = GitHubUpdater.parseLatestReleaseJson(relJson, new String[]{"arm64-v8a", "armeabi-v7a"});
        GitHubUpdater.ReleaseInfo x86Rel = GitHubUpdater.parseLatestReleaseJson(relJson, new String[]{"x86_64", "x86"});
        assertTrue(armRel != null && armRel.apkUrl.endsWith("/ShellyBot.apk"), "arm64 must pick ShellyBot.apk");
        assertTrue(x86Rel != null && x86Rel.apkUrl.endsWith("/ShellyBot-x86_64.apk"), "x86_64 must pick ShellyBot-x86_64.apk");
    }

    private static void testSamsungAndPackageMatching() {
        BotConfig cfg = new BotConfig();
        assertTrue(cfg.matchesTargetGame("com.supercell.brawlstars"), "must match standard BS");
        assertTrue(cfg.isTransientSystemPackage("com.samsung.android.game.gametools", "FloatingView"), "Game Booster transient");
    }

    private static void fillRect(int[] buf, int w, int h, float x0, float y0, float x1, float y1, int color) {
        int px0 = Math.max(0, (int) (x0 * w));
        int px1 = Math.min(w - 1, (int) (x1 * w));
        int py0 = Math.max(0, (int) (y0 * h));
        int py1 = Math.min(h - 1, (int) (y1 * h));
        for (int y = py0; y <= py1; y++) {
            for (int x = px0; x <= px1; x++) {
                buf[y * w + x] = color;
            }
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Self-check failed: " + msg);
        }
    }
}
