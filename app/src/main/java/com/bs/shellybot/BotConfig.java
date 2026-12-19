package com.bs.shellybot;

import android.content.Context;
import android.content.SharedPreferences;

public final class BotConfig {
    private static final String PREFS = "shelly_bot_prefs_v2";
    private static final BotConfig INSTANCE = new BotConfig();

    public enum Mode {
        RUSH("⚡ Агресор (Впритул)", "Зигзаг на зближення, дробовик + Ульта впритул"),
        BALANCED("⚖ Баланс (Кайт + Ухил)", "Середня дистанція Шеллі, стрейф і відхід на КД"),
        AMBUSH("🌿 Кущовик (Засідка)", "Пошук кущів, хіл та вихід впритул із дробовиком"),
        SURVIVAL("🛡 Виживання (Макс. ухил)", "Пріоритет ухиляння від куль і газу, бій для захисту");

        public final String title;
        public final String hint;

        Mode(String title, String hint) {
            this.title = title;
            this.hint = hint;
        }
    }

    public volatile Mode mode = Mode.BALANCED;
    public volatile boolean botEnabled = false;
    public volatile boolean autoDetectMatch = false;
    public volatile boolean autoSuper = true;
    public volatile boolean highDodge = true;
    public volatile boolean aimSwipe = true;
    public volatile boolean onlyShowInGame = false;
    public volatile boolean autoPhoneLayout = true;
    public volatile String targetPackageFilter = "brawl,bs,nulls,rebirth,retro,magic,classic";
    public volatile String githubRepo = "";
    public volatile String lastExternalPackage = "";
    public volatile String liveStatus = "Готова";

    public volatile float moveX = 0.14f;
    public volatile float moveY = 0.75f;
    public volatile float moveRadiusH = 0.155f;

    public volatile float attackX = 0.875f;
    public volatile float attackY = 0.73f;
    public volatile float attackRadiusH = 0.135f;

    public volatile float superX = 0.775f;
    public volatile float superY = 0.77f;
    public volatile float superRadiusH = 0.125f;

    public static BotConfig get() {
        return INSTANCE;
    }

    public float effectiveMoveX(int w, int h) {
        return (autoPhoneLayout && w > h * 1.92f) ? 0.155f : moveX;
    }

    public float effectiveAttackX(int w, int h) {
        return (autoPhoneLayout && w > h * 1.92f) ? 0.852f : attackX;
    }

    public float effectiveSuperX(int w, int h) {
        return (autoPhoneLayout && w > h * 1.92f) ? 0.752f : superX;
    }

    public boolean isTransientSystemPackage(String pkg, String className) {
        if (pkg == null || pkg.isEmpty()) return true;
        if ("com.bs.shellybot".equals(pkg)) {
            return className == null || !className.contains("MainActivity");
        }
        String lower = pkg.toLowerCase();
        return "android".equals(lower)
                || lower.contains("systemui")
                || lower.contains("inputmethod")
                || lower.contains("keyboard")
                || lower.contains("honeyboard")
                || lower.contains("volume")
                || lower.contains("permissioncontroller")
                || lower.contains("gametools")
                || lower.contains("gamehome")
                || lower.contains("gamelauncher")
                || lower.contains("game.gos")
                || lower.contains("cocktailbar")
                || lower.contains("smartcapture")
                || lower.contains("floating")
                || lower.contains("bixby");
    }

    public boolean isLauncherOrHomePackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase();
        return lower.contains("launcher")
                || lower.contains("trebuchet")
                || lower.contains("miui.home")
                || lower.contains("oppo.launcher")
                || lower.equals("com.android.settings");
    }

    public boolean matchesTargetGame(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if ("com.bs.shellybot".equals(pkg) || isLauncherOrHomePackage(pkg)) return false;
        String lowerPkg = pkg.toLowerCase();
        String filter = targetPackageFilter == null ? "" : targetPackageFilter.trim().toLowerCase();
        if (filter.isEmpty() || "*".equals(filter)) return true;
        String[] tokens = filter.split("[,;\\s]+");
        for (String token : tokens) {
            if (!token.isEmpty() && lowerPkg.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public void load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            mode = Mode.valueOf(sp.getString("mode", Mode.BALANCED.name()));
        } catch (IllegalArgumentException ignored) {
            mode = Mode.BALANCED;
        }
        autoDetectMatch = sp.getBoolean("autoDetectMatch", false);
        autoSuper = sp.getBoolean("autoSuper", true);
        highDodge = sp.getBoolean("highDodge", true);
        aimSwipe = sp.getBoolean("aimSwipe", true);
        onlyShowInGame = sp.getBoolean("onlyShowInGame", false);
        autoPhoneLayout = sp.getBoolean("autoPhoneLayout", true);
        targetPackageFilter = sp.getString("targetPackageFilter", "brawl,bs,nulls,rebirth,retro,magic,classic");

        String builtInRepo = "";
        try {
            builtInRepo = ctx.getString(R.string.default_github_repo).trim();
        } catch (Throwable ignored) {
        }
        String savedRepo = sp.getString("githubRepo", "").trim();
        githubRepo = !savedRepo.isEmpty() ? savedRepo : builtInRepo;
    }

    public void save(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("mode", mode.name())
                .putBoolean("autoDetectMatch", autoDetectMatch)
                .putBoolean("autoSuper", autoSuper)
                .putBoolean("highDodge", highDodge)
                .putBoolean("aimSwipe", aimSwipe)
                .putBoolean("onlyShowInGame", onlyShowInGame)
                .putBoolean("autoPhoneLayout", autoPhoneLayout)
                .putString("targetPackageFilter", targetPackageFilter)
                .putString("githubRepo", githubRepo == null ? "" : githubRepo.trim())
                .apply();
    }
}
