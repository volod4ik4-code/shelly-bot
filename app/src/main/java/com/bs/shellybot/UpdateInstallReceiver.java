package com.bs.shellybot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import java.io.File;

public class UpdateInstallReceiver extends BroadcastReceiver {

    public static final String ACTION_INSTALL_COMMIT = "com.bs.shellybot.INSTALL_COMMIT_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();

        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            try {
                File cached = new File(context.getCacheDir(), "shelly_update.apk");
                if (cached.exists()) {
                    cached.delete();
                }
            } catch (Throwable ignored) {
            }
            Intent launch = new Intent(context, MainActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            launch.putExtra("just_updated", true);
            try {
                context.startActivity(launch);
            } catch (Throwable ignored) {
            }
            return;
        }

        if (ACTION_INSTALL_COMMIT.equals(action)) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                OverlayBotService.stopForSystemDialog(context);
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    GitHubUpdater.onInstallerFeedback(
                            "Підтвердь перше оновлення системи (наступні оновлення йтимуть без запиту)...",
                            false, false);
                    try {
                        context.startActivity(confirm);
                    } catch (Throwable t) {
                        GitHubUpdater.onInstallerFeedback("Не вдалося відкрити вікно встановлення: " + t.getMessage(), true, true);
                    }
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                GitHubUpdater.onInstallerFeedback("✅ Оновлення успішно встановлено!", true, false);
            } else {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                GitHubUpdater.onInstallerFeedback(
                        "Помилка встановлення (" + status + ")" + (msg != null ? ": " + msg : ""),
                        true, true);
            }
        }
    }
}
