[CmdletBinding()]
param(
    [ValidateSet("patch", "minor", "major")]
    [string]$BumpType = "patch",

    [int]$VersionCode = 0,
    [string]$VersionName = "",
    [string]$ReleaseNotes = "",
    [string]$ApkUrl = "",
    [string]$StoreUrl = "",
    [switch]$ForceUpdate,
    [switch]$BuildRelease,
    [switch]$VerifySignature,

    [string]$KeystoreFile = "",
    [string]$KeystorePassword = "",
    [string]$KeyAlias = "smartai_locker",
    [string]$KeyPassword = ""
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$GradlePropsPath = Join-Path $RepoRoot "gradle.properties"
$VersionManifestPath = Join-Path $RepoRoot "website\version.json"
$GradleWrapperBat = Join-Path $RepoRoot "gradlew.bat"

if (-not (Test-Path $GradlePropsPath)) {
    throw "Missing gradle.properties at: $GradlePropsPath"
}

$propsContent = Get-Content -Path $GradlePropsPath -Raw -Encoding UTF8

$codeMatch = [regex]::Match($propsContent, '(?m)^APP_VERSION_CODE=(\d+)\s*$')
$nameMatch = [regex]::Match($propsContent, '(?m)^APP_VERSION_NAME=([0-9]+\.[0-9]+\.[0-9]+(?:[-+][A-Za-z0-9._-]+)?)\s*$')

$currentCode = if ($codeMatch.Success) { [int]$codeMatch.Groups[1].Value } else { 1 }
$currentName = if ($nameMatch.Success) { $nameMatch.Groups[1].Value } else { "1.0.0" }

$newCode = if ($VersionCode -gt 0) { $VersionCode } else { $currentCode + 1 }
if ($newCode -le $currentCode -and $VersionCode -le 0) {
    throw "Computed new versionCode ($newCode) is not greater than current ($currentCode)."
}

if (-not [string]::IsNullOrWhiteSpace($VersionName)) {
    $newName = $VersionName.Trim()
} else {
    $semverMatch = [regex]::Match($currentName, '^(\d+)\.(\d+)\.(\d+)')
    if (-not $semverMatch.Success) {
        throw "Current APP_VERSION_NAME '$currentName' is not valid MAJOR.MINOR.PATCH semver."
    }
    $major = [int]$semverMatch.Groups[1].Value
    $minor = [int]$semverMatch.Groups[2].Value
    $patch = [int]$semverMatch.Groups[3].Value

    switch ($BumpType) {
        "major" { $major++; $minor = 0; $patch = 0 }
        "minor" { $minor++; $patch = 0 }
        "patch" { $patch++ }
    }
    $newName = "$major.$minor.$patch"
}

Write-Host "Bumping SmartAi Locker version: $currentName ($currentCode) -> $newName ($newCode)" -ForegroundColor Cyan

if ($codeMatch.Success) {
    $propsContent = [regex]::Replace($propsContent, '(?m)^APP_VERSION_CODE=\d+\s*$', "APP_VERSION_CODE=$newCode")
} else {
    $propsContent = $propsContent.TrimEnd() + "`nAPP_VERSION_CODE=$newCode`n"
}

if ($nameMatch.Success) {
    $propsContent = [regex]::Replace($propsContent, '(?m)^APP_VERSION_NAME=.*$', "APP_VERSION_NAME=$newName")
} else {
    $propsContent = $propsContent.TrimEnd() + "`nAPP_VERSION_NAME=$newName`n"
}

[System.IO.File]::WriteAllText($GradlePropsPath, $propsContent, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "Updated $GradlePropsPath" -ForegroundColor Green

$apkSha256 = ""

if ($BuildRelease) {
    if (-not (Test-Path $GradleWrapperBat)) {
        throw "Missing gradlew.bat at: $GradleWrapperBat"
    }

    $gradleArgs = @(
        "clean",
        "assembleRelease",
        "--no-daemon",
        "-PAPP_VERSION_CODE=$newCode",
        "-PAPP_VERSION_NAME=$newName",
        "-PKEY_ALIAS=$KeyAlias"
    )
    if (-not [string]::IsNullOrWhiteSpace($KeystoreFile)) {
        $gradleArgs += "-PKEYSTORE_FILE=$KeystoreFile"
    }
    if (-not [string]::IsNullOrWhiteSpace($KeystorePassword)) {
        $gradleArgs += "-PKEYSTORE_PASSWORD=$KeystorePassword"
    }
    if (-not [string]::IsNullOrWhiteSpace($KeyPassword)) {
        $gradleArgs += "-PKEY_PASSWORD=$KeyPassword"
    }

    Push-Location $RepoRoot
    try {
        Write-Host "Running release build: .\gradlew.bat $($gradleArgs -join ' ')" -ForegroundColor Cyan
        & $GradleWrapperBat @gradleArgs
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle assembleRelease failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }

    $releaseDir = Join-Path $RepoRoot "app\build\outputs\apk\release"
    $apkFile = Get-ChildItem -Path $releaseDir -Filter "*.apk" -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*unsigned*" } |
        Select-Object -First 1

    if (-not $apkFile) {
        throw "No signed release APK found in $releaseDir"
    }

    $apkSha256 = (Get-FileHash -Path $apkFile.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Host "Built APK: $($apkFile.FullName) (SHA-256: $apkSha256)" -ForegroundColor Green

    if ($VerifySignature) {
        $sdkRoot = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }
        if ([string]::IsNullOrWhiteSpace($sdkRoot)) {
            throw "ANDROID_SDK_ROOT / ANDROID_HOME is not set; cannot locate zipalign/apksigner."
        }
        $latestBuildTools = Get-ChildItem -Path (Join-Path $sdkRoot "build-tools") -Directory |
            Sort-Object Name -Descending |
            Select-Object -First 1
        if (-not $latestBuildTools) {
            throw "No Android SDK build-tools directory found under $sdkRoot"
        }

        $zipalign = Join-Path $latestBuildTools.FullName "zipalign.exe"
        $apksigner = Join-Path $latestBuildTools.FullName "apksigner.bat"
        if (-not (Test-Path $zipalign)) { $zipalign = Join-Path $latestBuildTools.FullName "zipalign" }
        if (-not (Test-Path $apksigner)) { $apksigner = Join-Path $latestBuildTools.FullName "apksigner" }

        & $zipalign -c -v 4 $apkFile.FullName | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "zipalign verification failed (exit $LASTEXITCODE)"
        }
        Write-Host "zipalign check PASSED" -ForegroundColor Green

        & $apksigner verify --verbose --print-certs $apkFile.FullName
        if ($LASTEXITCODE -ne 0) {
            throw "apksigner verification failed (exit $LASTEXITCODE)"
        }
        Write-Host "apksigner v2/v3 verification PASSED" -ForegroundColor Green
    }
}

if (Test-Path $VersionManifestPath) {
    $manifest = Get-Content -Path $VersionManifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $manifest.latestVersionCode = $newCode
    $manifest.latestVersionName = $newName
    if (-not [string]::IsNullOrWhiteSpace($ReleaseNotes)) {
        $manifest.releaseNotes = $ReleaseNotes
    }
    if (-not [string]::IsNullOrWhiteSpace($ApkUrl)) {
        $manifest.apkUrl = $ApkUrl
    }
    if (-not [string]::IsNullOrWhiteSpace($StoreUrl)) {
        $manifest.storeUrl = $StoreUrl
    }
    if ($ForceUpdate.IsPresent) {
        $manifest.forceUpdate = $true
    }
    if (-not [string]::IsNullOrWhiteSpace($apkSha256)) {
        $manifest.sha256 = $apkSha256
    }

    $jsonOutput = $manifest | ConvertTo-Json -Depth 4
    [System.IO.File]::WriteAllText($VersionManifestPath, "$jsonOutput`n", (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "Synchronized $VersionManifestPath" -ForegroundColor Green
}

Write-Host "Version bump complete: v$newName (versionCode=$newCode)" -ForegroundColor Cyan
