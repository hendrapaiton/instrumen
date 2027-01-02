<#
.SYNOPSIS
  Gerbang mutu lokal Windows (cermin scripts/verify.sh) untuk repo Instrumen.

.DESCRIPTION
  Di Windows TIDAK memakai apksim (D12 hanya berlaku di Linux/WSL).
  Instrumented test dijalankan di AVD/emulator Android API 33
  (default: androbalap_api33) atau perangkat fisik yang terhubung via adb.

  Prasyarat: JDK 17, Android SDK Windows dengan platform android-33
  (ANDROID_HOME, atau %LOCALAPPDATA%\Android\Sdk). Script ini menulis
  ulang sdk.dir di local.properties bila menunjuk SDK yang tidak ada
  (mis. sisa konfigurasi WSL /root/android-sdk) — local.properties
  memang tidak di-commit.

.PARAMETER AvdName
  Nama AVD yang dijalankan bila tidak ada perangkat/emulator terhubung.
  Default: androbalap_api33.

.PARAMETER SkipInstrumented
  Lewati tahap instrumented test (connectedDebugAndroidTest).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts/verify.ps1
  powershell -ExecutionPolicy Bypass -File scripts/verify.ps1 -SkipInstrumented
#>
[CmdletBinding()]
param(
    [string]$AvdName = 'androbalap_api33',
    [switch]$SkipInstrumented
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Invoke-Gradle {
    param([Parameter(Mandatory)][string[]]$Tasks)
    Write-Host "== .\gradlew $Tasks =="
    & .\gradlew.bat --no-daemon @Tasks
    if ($LASTEXITCODE -ne 0) { throw "Gradle gagal (exit $LASTEXITCODE): $($Tasks -join ' ')" }
}

# --- sdk.dir: arahkan ke SDK Windows bila local.properties menunjuk path tak valid ---
$sdkHome = $env:ANDROID_HOME
if (-not $sdkHome) { $sdkHome = $env:ANDROID_SDK_ROOT }
if (-not $sdkHome -or -not (Test-Path $sdkHome)) {
    $sdkHome = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
}
if (Test-Path $sdkHome) {
    $localProps = Join-Path $root 'local.properties'
    $current = if (Test-Path $localProps) { Get-Content $localProps -Raw } else { '' }
    $sdkDirLine = ($current -split "`r?`n" | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1)
    $currentSdkDir = if ($sdkDirLine) { ($sdkDirLine -replace '^sdk\.dir=', '').Trim().Trim('"') } else { '' }
    if (-not $currentSdkDir -or -not (Test-Path $currentSdkDir)) {
        Set-Content -Path $localProps -Value "sdk.dir=$($sdkHome -replace '\\', '/')" -Encoding ascii
        Write-Host "local.properties: sdk.dir -> $sdkHome"
    }
}

# --- Gerbang Gradle non-instrumented ---
Invoke-Gradle -Tasks @(
    'assembleDebug', 'assembleRelease', 'testDebugUnitTest',
    ':core:common:test', ':core:domain:test', ':core:model:test',
    'lintDebug', 'detekt', 'ktlintCheck'
)

# --- Instrumented test di AVD/emulator Windows (bukan apksim) ---
if ($SkipInstrumented) {
    Write-Host "SKIP instrumented (-SkipInstrumented)"
} else {
    $adb = Join-Path $sdkHome 'platform-tools\adb.exe'
    $emulator = Join-Path $sdkHome 'emulator\emulator.exe'
    if (-not (Test-Path $adb)) { throw "adb tidak ditemukan di $sdkHome\platform-tools" }

    $devices = (& $adb devices) -join "`n"
    $hasDevice = $devices -match '(?m)^(emulator-\d+|\S+)\s+device$'

    if (-not $hasDevice) {
        if (-not (Test-Path $emulator)) {
            throw "Tidak ada perangkat terhubung dan emulator.exe tidak ditemukan di $sdkHome\emulator. Jalankan AVD '$AvdName' manual atau pakai -SkipInstrumented."
        }
        Write-Host "== Menyalakan AVD $AvdName =="
        Start-Process -FilePath $emulator -ArgumentList @('-avd', $AvdName, '-no-snapshot-save') | Out-Null
        & $adb wait-for-device
        $booted = $false
        for ($i = 0; $i -lt 60 -and -not $booted; $i++) {
            Start-Sleep -Seconds 10
            $booted = ((& $adb shell getprop sys.boot_completed 2>$null) -join '').Trim() -eq '1'
        }
        if (-not $booted) { throw "AVD $AvdName tidak selesai boot dalam 10 menit." }
    }

    Invoke-Gradle -Tasks @('connectedDebugAndroidTest')
}

Write-Host "VERIFY OK"
