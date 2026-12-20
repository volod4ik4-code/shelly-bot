package com.bs.shellybot;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 501;

    private TextView overlayStatusTv;
    private TextView accessStatusTv;
    private TextView projStatusTv;
    private TextView installPermTv;
    private TextView lastPkgTv;
    private EditText pkgFilterEt;
    private EditText githubRepoEt;
    private CheckBox onlyInGameCb;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BotConfig cfg = BotConfig.get();
        cfg.load(this);

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 502);
            }
        }

        if (getIntent() != null && getIntent().getBooleanExtra("just_updated", false)) {
            Toast.makeText(this, "✅ Shelly Bot успішно оновлено!", Toast.LENGTH_LONG).show();
            getIntent().removeExtra("just_updated");
        }

        String verName = "1.2";
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi.versionName != null) verName = pi.versionName;
        } catch (Throwable ignored) {
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF120F1D);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(24));

        TextView title = new TextView(this);
        title.setText("🟣 Shelly Bot v" + verName);
        title.setTextColor(0xFFFFD54F);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Фоновий бот для Brawl Stars (Телефон + LDPlayer).\nБоєць: ШЕЛЛІ (4 режими гри, ухиляння, кайт, кущі, авто-Ульта).");
        sub.setTextColor(0xFFCFD8DC);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setPadding(0, dp(6), 0, dp(14));
        root.addView(sub);

        // --- Step 1: Overlay Permission ---
        LinearLayout card1 = makeCard();
        overlayStatusTv = makeCardTitle(card1, "1. Кнопка поверх гри (Overlay)");
        card1.addView(makeButton("Дозволити показ поверх вікон", 0xFF5E35B1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySettings();
            }
        }));
        root.addView(card1);

        // --- Step 2: Accessibility Service ---
        LinearLayout card2 = makeCard();
        accessStatusTv = makeCardTitle(card2, "2. Спецможливості (Керування джойстиком)");
        TextView hint2 = new TextView(this);
        hint2.setText("Увімкни «Shelly Bot (Джойстик BS)». Без цього пункту Android не дозволяє програмі рухати джойстик.");
        hint2.setTextColor(0xFFB0BEC5);
        hint2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint2.setPadding(0, 0, 0, dp(6));
        card2.addView(hint2);
        card2.addView(makeButton("Відкрити Спецможливості", 0xFF5E35B1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "Відкрий Налаштування -> Спецможливості", Toast.LENGTH_LONG).show();
                }
            }
        }));
        root.addView(card2);

        // --- Step 3: Screen Capture + Background Start ---
        LinearLayout card3 = makeCard();
        projStatusTv = makeCardTitle(card3, "3. Запуск фонового меню бота");
        TextView hint3 = new TextView(this);
        hint3.setText("На Android 14 у вікні запису обов'язково обери «Увесь екран» (а не одну програму). Потім у матчі натисни ▶ СТАРТ на кнопці зверху.");
        hint3.setTextColor(0xFFFFE082);
        hint3.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint3.setPadding(0, 0, 0, dp(8));
        card3.addView(hint3);

        card3.addView(makeButton("🚀 Запустити з розумним зором екрана", 0xFF2E7D32, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startBackgroundBot(true);
            }
        }));

        TextView quickBtn = makeButton("⚡ Запустити меню без запису екрана", 0xFF1565C0, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startBackgroundBot(false);
            }
        });
        ((LinearLayout.LayoutParams) quickBtn.getLayoutParams()).topMargin = dp(8);
        card3.addView(quickBtn);

        TextView stopBtn = makeButton("⏹ Повністю вимкнути бота", 0xFF455A64, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BotConfig.get().botEnabled = false;
                Intent stop = new Intent(MainActivity.this, OverlayBotService.class);
                stop.setAction(OverlayBotService.ACTION_STOP_SERVICE);
                startService(stop);
                mainRefreshDelayed();
            }
        });
        ((LinearLayout.LayoutParams) stopBtn.getLayoutParams()).topMargin = dp(8);
        card3.addView(stopBtn);
        root.addView(card3);

        // --- GitHub Auto-Update Card ---
        LinearLayout cardUpd = makeCard();
        installPermTv = makeCardTitle(cardUpd, "🔄 Авто-оновлення з GitHub");

        TextView updHint = new TextView(this);
        updHint.setText("При відкритті додатку автоматично завантажує та оновлює APK з GitHub Releases без кнопки підтвердження.");
        updHint.setTextColor(0xFFB0BEC5);
        updHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        updHint.setPadding(0, 0, 0, dp(6));
        cardUpd.addView(updHint);

        githubRepoEt = new EditText(this);
        githubRepoEt.setText(cfg.githubRepo);
        githubRepoEt.setTextColor(Color.WHITE);
        githubRepoEt.setHintTextColor(0xFF78909C);
        githubRepoEt.setHint("username/shelly-bot");
        githubRepoEt.setSingleLine(true);
        githubRepoEt.setBackground(roundRect(0xFF26203B, 0xFF7E57C2, dp(1), dp(8)));
        githubRepoEt.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams repoLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        repoLp.bottomMargin = dp(8);
        githubRepoEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                BotConfig c = BotConfig.get();
                c.githubRepo = s.toString().trim();
                c.save(MainActivity.this);
            }
        });
        cardUpd.addView(githubRepoEt, repoLp);

        cardUpd.addView(makeButton("Дозволити авто-встановлення оновлень", 0xFF6A1B9A, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (GitHubUpdater.canInstallPackages(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "✅ Дозвіл авто-встановлення вже активний!", Toast.LENGTH_SHORT).show();
                    } else {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }));

        TextView checkNowBtn = makeButton("Перевірити оновлення на GitHub зараз", 0xFF00838F, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                GitHubUpdater.checkOnStartup(MainActivity.this, true);
            }
        });
        ((LinearLayout.LayoutParams) checkNowBtn.getLayoutParams()).topMargin = dp(8);
        cardUpd.addView(checkNowBtn);
        root.addView(cardUpd);

        // --- Text Script Editor Card (ASCII TextMap + A* Rules) ---
        LinearLayout cardScript = makeCard();
        makeCardTitle(cardScript, "📜 Текстовий скрипт бота (ASCII-карта + A*)");

        TextView scriptHint = new TextView(this);
        scriptHint.setText("Правила: IF <умова> [AND <умова>] -> <дія>. Умови: gas_near, in_bush, has_bush, has_enemy, no_enemy_near, has_box, los, super_ready, enemy_dist <= 45, box_dist <= 56, ammo >= 2, hp < 35. Дії: flee_gas, super, attack, spam_box, path_bush, path_box, path_enemy, path_center, wait_bush.");
        scriptHint.setTextColor(0xFFB0BEC5);
        scriptHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        scriptHint.setPadding(0, 0, 0, dp(6));
        cardScript.addView(scriptHint);

        CheckBox useScriptCb = new CheckBox(this);
        useScriptCb.setText("Увімкнути свій текстовий скрипт замість вбудованого");
        useScriptCb.setTextColor(0xFFEDE7F6);
        useScriptCb.setChecked(cfg.useCustomScript);
        useScriptCb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                BotConfig c = BotConfig.get();
                c.useCustomScript = isChecked;
                if (isChecked && (c.customScriptText == null || c.customScriptText.trim().isEmpty())) {
                    c.customScriptText = BotScriptEngine.getDefaultScript(c.mode);
                }
                c.save(MainActivity.this);
            }
        });
        cardScript.addView(useScriptCb);

        final EditText scriptEt = new EditText(this);
        scriptEt.setText((cfg.customScriptText == null || cfg.customScriptText.trim().isEmpty())
                ? BotScriptEngine.getDefaultScript(cfg.mode)
                : cfg.customScriptText);
        scriptEt.setTextColor(0xFF80D8FF);
        scriptEt.setTypeface(Typeface.MONOSPACE);
        scriptEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        scriptEt.setMinLines(6);
        scriptEt.setMaxLines(12);
        scriptEt.setGravity(Gravity.TOP | Gravity.START);
        scriptEt.setBackground(roundRect(0xFF141024, 0xFF5E35B1, dp(1), dp(8)));
        scriptEt.setPadding(dp(8), dp(8), dp(8), dp(8));
        scriptEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                BotConfig c = BotConfig.get();
                c.customScriptText = s.toString();
                c.save(MainActivity.this);
            }
        });
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(4);
        scLp.bottomMargin = dp(6);
        cardScript.addView(scriptEt, scLp);

        cardScript.addView(makeButton("Завантажити шаблон для поточного режиму", 0xFF3949AB, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BotConfig c = BotConfig.get();
                String def = BotScriptEngine.getDefaultScript(c.mode);
                scriptEt.setText(def);
                c.customScriptText = def;
                c.save(MainActivity.this);
                Toast.makeText(MainActivity.this, "Шаблон для " + c.mode.name() + " завантажено", Toast.LENGTH_SHORT).show();
            }
        }));
        root.addView(cardScript);

        // --- Optional Game Package Filter Card ---
        LinearLayout card4 = makeCard();
        makeCardTitle(card4, "Видимість верхньої кнопки");

        onlyInGameCb = new CheckBox(this);
        onlyInGameCb.setText("Ховати кнопку поза грою (авто-пошук пакету BS)");
        onlyInGameCb.setTextColor(0xFFEDE7F6);
        onlyInGameCb.setChecked(cfg.onlyShowInGame);
        onlyInGameCb.setPadding(dp(4), dp(4), dp(4), dp(6));
        onlyInGameCb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                BotConfig c = BotConfig.get();
                c.onlyShowInGame = isChecked;
                c.save(MainActivity.this);
                OverlayBotService.notifyGameForegroundChanged(BotAccessibilityService.isGameInForeground());
            }
        });
        card4.addView(onlyInGameCb);

        pkgFilterEt = new EditText(this);
        pkgFilterEt.setText(cfg.targetPackageFilter);
        pkgFilterEt.setTextColor(Color.WHITE);
        pkgFilterEt.setHintTextColor(0xFF78909C);
        pkgFilterEt.setHint("brawl,bs,nulls");
        pkgFilterEt.setSingleLine(true);
        pkgFilterEt.setBackground(roundRect(0xFF26203B, 0xFF7E57C2, dp(1), dp(8)));
        pkgFilterEt.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = dp(4);
        etLp.bottomMargin = dp(6);
        pkgFilterEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                BotConfig c = BotConfig.get();
                c.targetPackageFilter = s.toString().trim();
                c.save(MainActivity.this);
            }
        });
        card4.addView(pkgFilterEt, etLp);

        lastPkgTv = new TextView(this);
        lastPkgTv.setTextColor(0xFFFFD54F);
        lastPkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lastPkgTv.setPadding(0, dp(2), 0, dp(6));
        card4.addView(lastPkgTv);

        card4.addView(makeButton("Підставити останній відкритий додаток", 0xFF3949AB, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String last = BotConfig.get().lastExternalPackage;
                if (last == null || last.isEmpty() || last.contains("launcher") || last.contains("settings")) {
                    Toast.makeText(MainActivity.this, "Спочатку відкрий свою гру і повернись сюди", Toast.LENGTH_SHORT).show();
                    return;
                }
                pkgFilterEt.setText(last);
                Toast.makeText(MainActivity.this, "Збережено пакет: " + last, Toast.LENGTH_SHORT).show();
            }
        }));
        root.addView(card4);

        scroll.addView(root);
        setContentView(scroll);

        // Automatically check GitHub Releases on startup and launch Update Window if newer version exists
        GitHubUpdater.checkOnStartup(this, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatuses();
        GitHubUpdater.resumePendingInstallIfReady(this);
    }

    private void startBackgroundBot(boolean withVision) {
        if (!canDrawOverlays()) {
            Toast.makeText(this, "Спочатку дай дозвіл 1 (Поверх вікон)", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        if (!isAccessibilityEnabled()) {
            Toast.makeText(this, "Спочатку увімкни пункт 2 (Спецможливості -> Shelly Bot)", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (!withVision || OverlayBotService.hasActiveProjection()) {
            Intent svc = new Intent(this, OverlayBotService.class);
            svc.setAction(OverlayBotService.ACTION_START_OVERLAY_ONLY);
            startOverlayService(svc);
            Toast.makeText(this, "Меню запущено зверху! Відкриваю Brawl Stars...", Toast.LENGTH_SHORT).show();
            launchBrawlStarsApp();
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            Toast.makeText(this, "Обери «Увесь екран» -> Розпочати", Toast.LENGTH_LONG).show();
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
        } else {
            Intent svc = new Intent(this, OverlayBotService.class);
            svc.setAction(OverlayBotService.ACTION_START_OVERLAY_ONLY);
            startOverlayService(svc);
            moveTaskToBack(true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJECTION) {
            Intent svc = new Intent(this, OverlayBotService.class);
            if (resultCode == RESULT_OK && data != null) {
                svc.setAction(OverlayBotService.ACTION_START_PROJECTION);
                svc.putExtra(OverlayBotService.EXTRA_RESULT_CODE, resultCode);
                svc.putExtra(OverlayBotService.EXTRA_RESULT_DATA, data);
                startOverlayService(svc);
                Toast.makeText(this, "Зір бота активний! Відкриваю Brawl Stars...", Toast.LENGTH_SHORT).show();
                launchBrawlStarsApp();
            } else {
                svc.setAction(OverlayBotService.ACTION_START_OVERLAY_ONLY);
                startOverlayService(svc);
                Toast.makeText(this, "Запущено без запису екрана (режим авто-руху). У бою тисни ▶ СТАРТ.", Toast.LENGTH_LONG).show();
                moveTaskToBack(true);
            }
            refreshStatuses();
        }
    }

    private void launchBrawlStarsApp() {
        PackageManager pm = getPackageManager();
        BotConfig cfg = BotConfig.get();

        // 1. Prefer the exact custom Brawl Stars copy previously opened by the user
        String lastPkg = cfg.lastExternalPackage;
        if (lastPkg != null && !lastPkg.isEmpty() && cfg.matchesTargetGame(lastPkg)) {
            if (tryStartPackage(pm, lastPkg)) return;
        }

        // 2. Try standard Brawl Stars package
        if (tryStartPackage(pm, "com.supercell.brawlstars")) return;

        // 3. Scan installed launcher apps matching targetPackageFilter (custom BS / Null's / Retro / etc.)
        try {
            Intent mainQuery = new Intent(Intent.ACTION_MAIN);
            mainQuery.addCategory(Intent.CATEGORY_LAUNCHER);
            java.util.List<ResolveInfo> apps = pm.queryIntentActivities(mainQuery, 0);
            if (apps != null) {
                for (ResolveInfo ri : apps) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg != null && !pkg.equals(getPackageName()) && cfg.matchesTargetGame(pkg)) {
                        if (tryStartPackage(pm, pkg)) return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        moveTaskToBack(true);
    }

    private boolean tryStartPackage(PackageManager pm, String pkg) {
        try {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(launch);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void startOverlayService(Intent svc) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
    }

    private void openOverlaySettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean canDrawOverlays() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private boolean isAccessibilityEnabled() {
        if (BotAccessibilityService.getInstance() != null) return true;
        String enabled = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName() + "/");
    }

    private void refreshStatuses() {
        boolean ov = canDrawOverlays();
        boolean ac = isAccessibilityEnabled();
        boolean running = OverlayBotService.isRunning();
        boolean pr = OverlayBotService.hasActiveProjection();
        boolean inst = GitHubUpdater.canInstallPackages(this);

        overlayStatusTv.setText("1. Кнопка поверх гри: " + (ov ? "✅ Дозволено" : "❌ Потрібен дозвіл"));
        overlayStatusTv.setTextColor(ov ? 0xFF69F0AE : 0xFFFF8A80);

        accessStatusTv.setText("2. Спецможливості (Джойстик): " + (ac ? "✅ Активно" : "❌ Вимкнено"));
        accessStatusTv.setTextColor(ac ? 0xFF69F0AE : 0xFFFF8A80);

        String st3 = pr ? "✅ Активний (Розумний зір)" : (running ? "✅ Активний (Авто-рух)" : "⚪ Не запущено");
        projStatusTv.setText("3. Фонове меню бота: " + st3);
        projStatusTv.setTextColor(running ? 0xFF69F0AE : 0xFFFFD54F);

        installPermTv.setText("🔄 Авто-оновлення GitHub: " + (inst ? "✅ Дозвіл надано" : "⚪ Дай дозвіл авто-встановлення"));
        installPermTv.setTextColor(inst ? 0xFF69F0AE : 0xFFFFD54F);

        String last = BotConfig.get().lastExternalPackage;
        lastPkgTv.setText("Останній помічений пакет: " + ((last == null || last.isEmpty()) ? "немає" : last));
    }

    private void mainRefreshDelayed() {
        getWindow().getDecorView().postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshStatuses();
            }
        }, 250L);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(0xFF1D1830, 0xFF4527A0, dp(1), dp(14)));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeCardTitle(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setPadding(0, 0, 0, dp(8));
        parent.addView(tv);
        return tv;
    }

    private TextView makeButton(String text, int bgColor, View.OnClickListener listener) {
        TextView btn = new TextView(this);
        btn.setText(text);
        btn.setGravity(Gravity.CENTER);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setBackground(roundRect(bgColor, 0x55FFFFFF, dp(1), dp(10)));
        btn.setPadding(dp(12), dp(10), dp(12), dp(10));
        btn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btn.setOnClickListener(listener);
        return btn;
    }

    private GradientDrawable roundRect(int fill, int stroke, int strokePx, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setStroke(strokePx, stroke);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
