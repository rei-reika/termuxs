# One-step helper script to compile com.android.termuxs into an installable Android APK.
# Requirements: JDK 17+, Android SDK (ANDROID_HOME), and upstream termux-app modules
# (:terminal-emulator, :terminal-view, :termux-shared) cloned into this folder.

$ErrorActionPreference = "Stop"

if (-not $env:ANDROID_HOME -and -not $env:ANDROID_SDK_ROOT) {
    Write-Error "ANDROID_HOME is not set. Install Android Studio / Android Command-Line Tools and JDK 17 first, or use .github/workflows/build-apk.yml to build in GitHub Actions."
    exit 1
}

if (-not (Test-Path ".\terminal-emulator")) {
    Write-Host "Cloning upstream termux-app engine modules..."
    git clone --depth 1 https://github.com/termux/termux-app.git _upstream
    Copy-Item -Recurse "_upstream\terminal-emulator" ".\terminal-emulator"
    Copy-Item -Recurse "_upstream\terminal-view" ".\terminal-view"
    Copy-Item -Recurse "_upstream\termux-shared" ".\termux-shared"
    Remove-Item -Recurse -Force "_upstream"
}

if (Test-Path ".\gradlew.bat") {
    .\gradlew.bat :app:assembleRelease
} else {
    gradle :app:assembleRelease
}

$apk = Get-ChildItem ".\app\build\outputs\apk\release\*.apk" | Select-Object -First 1
if ($apk) {
    Copy-Item $apk.FullName ".\com.android.termuxs.apk" -Force
    Write-Host "Built installable APK: $(Resolve-Path .\com.android.termuxs.apk)"
    Write-Host "Install to phone via USB: adb install -r .\com.android.termuxs.apk"
}
