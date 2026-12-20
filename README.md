# Shelly Bot v1.2 (APK для Android-телефона та LDPlayer)

Фоновий Android-додаток для твоєї копії Brawl Stars (смартфони Android 7–15 та **LDPlayer**) із системою **авто-оновлень через GitHub Releases**.

## Створення твого GitHub-репозиторію та випуск оновлень (1 команда)

У папці проєкту запусти у PowerShell:
```powershell
powershell -ExecutionPolicy Bypass -File .\publish-update.ps1 -Version "1.2"
```
Що зробить скрипт автоматично:
1. Один раз відкриє браузер для входу у твій GitHub.
2. Сам створить публічний репозиторій `<твій-нік>/shelly-bot`.
3. Вшиє `<твій-нік>/shelly-bot` прямо всередину `ShellyBot.apk`.
4. Збере APK одним постійним ключем (`keystore/shellybot.keystore`, щоб підпис завжди збігався) та викладе реліз `v1.2` з прикріпленим `ShellyBot.apk`.

Щоб випустити наступне оновлення (наприклад `1.3`), просто запусти:
```powershell
powershell -ExecutionPolicy Bypass -File .\publish-update.ps1 -Version "1.3" -Notes "Покращено ухиляння Шеллі"
```

## Як працює авто-оновлення на телефоні / LDPlayer

1. Один раз у додатку **Shelly Bot** натисни **«Дозволити авто-встановлення оновлень»** (дозвіл на встановлення APK).
2. При кожному відкритті додатку він перевіряє `GitHub Releases`. Якщо вийшла новіша версія — **одразу без запитів «Оновити? Так/Ні» відкривається вікно оновлення**, завантажує новий APK і запускає тихе оновлення (`PackageInstaller` з `USER_ACTION_NOT_REQUIRED` на Android 12+).
   *(Примітка Android OS: найперше оновлення поверх APK, встановленого вручну через файловий менеджер, Android попросить підтвердити один раз для передачі прав інсталятора самому `Shelly Bot`; усі наступні оновлення після цього ставляться без системного вікна підтвердження).*

## Звичайна локальна збірка APK

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1
```

## PylaAI Neural Models Attribution
On-device neural terrain segmentation (`tileDetector.onnx`) and entity/ground-keypoint detection (`mainInGameModel.onnx`) are sourced from [PylaAI/PylaAI](https://github.com/PylaAI/PylaAI) under the **CC BY-NC 4.0** (Non-Commercial) license.
