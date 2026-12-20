param(
    [string]$ToolchainRoot = "C:\Users\1\.gemini\antigravity\brain\86e20320-4a82-449a-b64f-7df0f001fe55\scratch\toolchain",
    [string]$Abi = "arm64-v8a",
    [string]$OutApk = "",
    [switch]$BundleModels,
    [switch]$SkipTests
)
$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path

# Locate JDK 17+ (env JAVA_HOME or portable toolchain)
$javac = $null
if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\javac.exe")) {
    $javac = Get-Item "$env:JAVA_HOME\bin\javac.exe"
} else {
    $javac = Get-ChildItem -Path "$ToolchainRoot\jdk" -Filter "javac.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
}
if (-not $javac) { throw "JDK (javac.exe) not found. Set JAVA_HOME or run toolchain setup." }

$javaBin = Split-Path -Parent $javac.FullName
$env:JAVA_HOME = Split-Path -Parent $javaBin
$env:PATH = "$javaBin;$env:PATH"

# Locate Android SDK (env ANDROID_HOME, LOCALAPPDATA, or portable toolchain)
$sdkCandidates = @($env:ANDROID_HOME, "$env:LOCALAPPDATA\Android\Sdk", "$ToolchainRoot\sdk") | Where-Object { $_ -and (Test-Path $_) }
$sdkRoot = $sdkCandidates | Select-Object -First 1
if (-not $sdkRoot) { throw "Android SDK not found." }

$buildToolsDir = (Get-ChildItem "$sdkRoot\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1).FullName
$platformJar = (Get-ChildItem "$sdkRoot\platforms" -Filter "android.jar" -Recurse | Sort-Object FullName -Descending | Select-Object -First 1).FullName

$aapt2 = "$buildToolsDir\aapt2.exe"
$d8 = "$buildToolsDir\d8.bat"
$zipalign = "$buildToolsDir\zipalign.exe"
$apksigner = "$buildToolsDir\apksigner.bat"

$buildDir = "$projectRoot\build_out"
if (Test-Path $buildDir) { Remove-Item $buildDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$buildDir\res_flat", "$buildDir\gen", "$buildDir\classes", "$buildDir\test_classes", "$buildDir\dex" | Out-Null

Write-Output "[1/6] Compiling resources with aapt2..."
$resFiles = Get-ChildItem "$projectRoot\app\src\main\res" -File -Recurse
foreach ($rf in $resFiles) {
    & $aapt2 compile $rf.FullName -o "$buildDir\res_flat"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed on $($rf.FullName)" }
}

$flatArchives = @(Get-ChildItem "$buildDir\res_flat" -Filter "*.flat" | Select-Object -ExpandProperty FullName)
& $aapt2 link -o "$buildDir\unaligned.apk" `
    -I $platformJar `
    --manifest "$projectRoot\app\src\main\AndroidManifest.xml" `
    --java "$buildDir\gen" `
    --auto-add-overlay `
    @flatArchives
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Output "[2/6] Compiling Java sources..."
$ortClassesJar = "$projectRoot\app\vendor\ort\classes.jar"
$ortDesktopJar = "C:\Users\1\.gemini\antigravity\brain\86e20320-4a82-449a-b64f-7df0f001fe55\scratch\ort\onnxruntime-1.20.0.jar"
$hasOrt = Test-Path $ortClassesJar
$compileCp = if ($hasOrt) { "$platformJar;$ortClassesJar" } else { $platformJar }
$javaSources = @(
    Get-ChildItem "$projectRoot\app\src\main\java" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName
    Get-ChildItem "$buildDir\gen" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName
)
& "$javaBin\javac.exe" -encoding UTF-8 -source 8 -target 8 -bootclasspath $platformJar -classpath $compileCp -d "$buildDir\classes" @javaSources
if ($LASTEXITCODE -ne 0) { throw "javac main sources failed" }

if (-not $SkipTests) {
    Write-Output "[3/6] Running ShellySelfCheck unit tests..."
    $testRuntimeCp = if (Test-Path $ortDesktopJar) { "$buildDir\classes;$buildDir\test_classes;$ortDesktopJar;$platformJar" } else { "$buildDir\classes;$buildDir\test_classes;$compileCp" }
    $testSources = @(Get-ChildItem "$projectRoot\app\src\test\java" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName)
    & "$javaBin\javac.exe" -encoding UTF-8 -source 8 -target 8 -classpath "$compileCp;$buildDir\classes" -d "$buildDir\test_classes" @testSources
    if ($LASTEXITCODE -ne 0) { throw "javac test sources failed" }

    & "$javaBin\java.exe" -ea -cp $testRuntimeCp com.bs.shellybot.ShellySelfCheck
    if ($LASTEXITCODE -ne 0) { throw "ShellySelfCheck failed" }
} else {
    Write-Output "[3/6] Skipping unit tests (-SkipTests)..."
}

Write-Output "[4/6] Converting bytecode to DEX with d8..."
$classFiles = @(Get-ChildItem "$buildDir\classes" -Filter "*.class" -Recurse | Select-Object -ExpandProperty FullName)
$d8Inputs = if ($hasOrt) { $classFiles + @($ortClassesJar) } else { $classFiles }
& $d8 --lib $platformJar --min-api 24 --output "$buildDir\dex" @d8Inputs
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

& "$javaBin\jar.exe" -uf "$buildDir\unaligned.apk" -C "$buildDir\dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw "jar update classes.dex failed" }

if ($hasOrt) {
    $extraDir = "$buildDir\apk_extra"
    New-Item -ItemType Directory -Force -Path "$extraDir\lib" | Out-Null
    if ($Abi -eq "all") {
        Write-Output "    Packing ONNX Runtime native libs (arm64-v8a + x86_64)..."
        Copy-Item "$projectRoot\app\vendor\ort\jni\*" "$extraDir\lib\" -Recurse -Force
    } else {
        Write-Output "    Packing ONNX Runtime native libs ($Abi only)..."
        New-Item -ItemType Directory -Force -Path "$extraDir\lib\$Abi" | Out-Null
        Copy-Item "$projectRoot\app\vendor\ort\jni\$Abi\*" "$extraDir\lib\$Abi\" -Force
    }
    if ($BundleModels) {
        Write-Output "    Bundling PylaAI ONNX models inside APK..."
        New-Item -ItemType Directory -Force -Path "$extraDir\assets\models" | Out-Null
        Copy-Item "$projectRoot\app\vendor\models\*.onnx" "$extraDir\assets\models\" -Force
        & "$javaBin\jar.exe" -uf "$buildDir\unaligned.apk" -C $extraDir lib -C $extraDir assets
    } else {
        & "$javaBin\jar.exe" -uf "$buildDir\unaligned.apk" -C $extraDir lib
    }
    if ($LASTEXITCODE -ne 0) { throw "jar pack ONNX libs/models failed" }
}

Write-Output "[5/6] Aligning and signing ShellyBot.apk..."
& $zipalign -f -p 4 "$buildDir\unaligned.apk" "$buildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$keystoreDir = "$projectRoot\keystore"
New-Item -ItemType Directory -Force -Path $keystoreDir | Out-Null
$keystore = "$keystoreDir\shellybot.keystore"
if (-not (Test-Path $keystore)) {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & "$javaBin\keytool.exe" -genkeypair `
        -keystore $keystore `
        -storepass android -keypass android `
        -alias androiddebugkey `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=ShellyBot,O=BS,C=UA" *> $null
    $ErrorActionPreference = $prevEap
}
if (-not (Test-Path $keystore)) { throw "keytool failed to create keystore" }

$finalApk = if ([string]::IsNullOrWhiteSpace($OutApk)) { "$projectRoot\ShellyBot.apk" } else { $OutApk }
if (Test-Path $finalApk) { Remove-Item $finalApk -Force }

& $apksigner sign `
    --ks $keystore `
    --ks-key-alias androiddebugkey `
    --ks-pass pass:android `
    --key-pass pass:android `
    --v1-signing-enabled true `
    --v2-signing-enabled true `
    --out $finalApk `
    "$buildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

Write-Output "[6/6] Verifying signed APK..."
& $apksigner verify --verbose $finalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Remove-Item $buildDir -Recurse -Force
$sizeKB = [math]::Round((Get-Item $finalApk).Length / 1KB, 1)
Write-Output "SUCCESS: Built $finalApk (${sizeKB} KB)"
