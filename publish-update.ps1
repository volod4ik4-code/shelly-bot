param(
    [string]$Version = "",
    [string]$RepoName = "shelly-bot",
    [string]$Notes = "Автоматичне оновлення Shelly Bot"
)
$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $projectRoot

# 1. Locate GitHub CLI (portable .tools\gh or system gh)
$ghCmd = Get-Command gh -ErrorAction SilentlyContinue
$gh = if ($ghCmd) { $ghCmd.Source } else {
    (Get-ChildItem "$projectRoot\.tools\gh" -Filter "gh.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
}
if (-not $gh) {
    throw "GitHub CLI (gh.exe) не знайдено."
}

# 2. Check GitHub sign-in; open 1-click browser login if needed
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $gh auth status *> $null
$loggedIn = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap

if (-not $loggedIn) {
    Write-Output "=== Увійди в свій GitHub у браузері (один раз) ==="
    & $gh auth login --hostname github.com --git-protocol https --web
    if ($LASTEXITCODE -ne 0) { throw "Авторизацію GitHub скасовано." }
}

$owner = (& $gh api user -q .login).Trim()
if (-not $owner) { throw "Не вдалося визначити логін GitHub." }
$repoSlug = "$owner/$RepoName"
Write-Output "GitHub репозиторій: https://github.com/$repoSlug"

# 3. Bake owner/repo into strings.xml so APK checks this repo automatically on startup
$stringsPath = "$projectRoot\app\src\main\res\values\strings.xml"
$stringsXml = [System.IO.File]::ReadAllText($stringsPath, [System.Text.Encoding]::UTF8)
$stringsXml = [regex]::Replace(
    $stringsXml,
    '<string name="default_github_repo">.*?</string>',
    "<string name=`"default_github_repo`">$repoSlug</string>")
[System.IO.File]::WriteAllText($stringsPath, $stringsXml, (New-Object System.Text.UTF8Encoding($false)))

# 4. Bump or read versionCode & versionName in AndroidManifest.xml
$manifestPath = "$projectRoot\app\src\main\AndroidManifest.xml"
$manifestXml = [System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8)

$codeMatch = [regex]::Match($manifestXml, 'android:versionCode="(\d+)"')
$verMatch = [regex]::Match($manifestXml, 'android:versionName="([^"]+)"')
$curCode = if ($codeMatch.Success) { [int]$codeMatch.Groups[1].Value } else { 3 }
$curVer = if ($verMatch.Success) { $verMatch.Groups[1].Value } else { "1.2" }

if ([string]::IsNullOrWhiteSpace($Version)) {
    $Version = $curVer
} else {
    $Version = $Version.TrimStart('v', 'V')
    if ($Version -ne $curVer) {
        $curCode++
    }
    $manifestXml = [regex]::Replace($manifestXml, 'android:versionCode="\d+"', "android:versionCode=`"$curCode`"")
    $manifestXml = [regex]::Replace($manifestXml, 'android:versionName="[^"]+"', "android:versionName=`"$Version`"")
    [System.IO.File]::WriteAllText($manifestPath, $manifestXml, (New-Object System.Text.UTF8Encoding($false)))
}

# 5. Build, test, and sign lightweight ABI-split APKs (arm64-v8a + x86_64, no ONNX models bundled)
Write-Output "=== Збірка ShellyBot-arm64.apk (arm64-v8a, v$Version, code $curCode) ==="
& powershell -ExecutionPolicy Bypass -File "$projectRoot\build-apk.ps1" -Abi "arm64-v8a" -OutApk "$projectRoot\ShellyBot-arm64.apk"
if ($LASTEXITCODE -ne 0) { throw "Помилка збірки arm64 APK." }

Write-Output "=== Збірка ShellyBot-x86_64.apk (LDPlayer/x86_64, v$Version, code $curCode) ==="
& powershell -ExecutionPolicy Bypass -File "$projectRoot\build-apk.ps1" -Abi "x86_64" -OutApk "$projectRoot\ShellyBot-x86_64.apk" -SkipTests
if ($LASTEXITCODE -ne 0) { throw "Помилка збірки x86_64 APK." }

# 6. Ensure Git repo + remote GitHub repo exist and push code
if (-not (Test-Path "$projectRoot\.git")) {
    & git init -b main
}
$gitName = (& git config user.name)
if (-not $gitName) {
    & git config user.name $owner
    & git config user.email "$owner@users.noreply.github.com"
}

& git add -A
$status = (& git status --porcelain)
if ($status) {
    & git commit -m "Release v$Version"
}

$ErrorActionPreference = "Continue"
& $gh repo view $repoSlug *> $null
$repoExists = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap

if (-not $repoExists) {
    Write-Output "=== Створення публічного репозиторію $repoSlug на GitHub ==="
    & $gh repo create $repoSlug --public --source="$projectRoot" --remote=origin --push
    if ($LASTEXITCODE -ne 0) { throw "Не вдалося створити репозиторій на GitHub." }
} else {
    $remotes = (& git remote)
    if ($remotes -notcontains "origin") {
        & git remote add origin "https://github.com/$repoSlug.git"
    } else {
        & git remote set-url origin "https://github.com/$repoSlug.git"
    }
    & $gh auth setup-git
    & git push -u origin main
}

# 6b. Ensure permanent pyla-models-v1 release exists (non-latest) for 1-time ONNX model download
$modelsTag = "pyla-models-v1"
$ErrorActionPreference = "Continue"
& $gh release view $modelsTag --repo $repoSlug *> $null
$modelsRelExists = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap
if (-not $modelsRelExists -and (Test-Path "$projectRoot\app\vendor\models\mainInGameModel.onnx")) {
    Write-Output "=== Завантаження PylaAI ONNX моделей у постійний реліз $modelsTag (один раз) ==="
    & $gh release create $modelsTag `
        "$projectRoot\app\vendor\models\mainInGameModel.onnx" `
        "$projectRoot\app\vendor\models\gamemodeElementsModel.onnx" `
        "$projectRoot\app\vendor\models\tileDetector.onnx" `
        --repo $repoSlug --title "PylaAI ONNX Models v1" --notes "Permanent ONNX model cache so APK updates stay ~6 MB." --latest=false
    if ($LASTEXITCODE -ne 0) { throw "Не вдалося створити реліз $modelsTag." }
}

# 7. Create or update GitHub Release with lightweight ShellyBot.apk (arm64) + ShellyBot-x86_64.apk
$tag = "v$Version"
$ErrorActionPreference = "Continue"
& $gh release view $tag --repo $repoSlug *> $null
$relExists = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap

if ($relExists) {
    Write-Output "=== Оновлення APK у релізі $tag ==="
    & $gh release upload $tag "$projectRoot\ShellyBot-arm64.apk" "$projectRoot\ShellyBot-x86_64.apk" --repo $repoSlug --clobber
} else {
    Write-Output "=== Публікація нового GitHub Release $tag ==="
    & $gh release create $tag "$projectRoot\ShellyBot-arm64.apk" "$projectRoot\ShellyBot-x86_64.apk" --repo $repoSlug --title "Shelly Bot $tag" --notes $Notes
}
if ($LASTEXITCODE -ne 0) { throw "Не вдалося опублікувати GitHub Release." }

Write-Output "=== ГОТОВО! Реліз $tag опубліковано: https://github.com/$repoSlug/releases/tag/$tag ==="
