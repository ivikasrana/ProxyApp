param([switch]$Install, [switch]$Release, [switch]$All, [switch]$Quick)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$dist = Join-Path (Get-Location).Path 'dist'
$variants = if ($All) { @('debug', 'release') } elseif ($Release) { @('release') } else { @('debug') }

Push-Location $root
try {
    New-Item -ItemType Directory -Force $dist | Out-Null
    if (-not $Quick) {
        & "$root\gradlew.bat" --stop
        Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" | Where-Object { $_.CommandLine -match 'KotlinCompileDaemon' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        Remove-Item (Join-Path $root 'app\build') -Recurse -Force -ErrorAction SilentlyContinue
        if (Test-Path (Join-Path $root 'app\build')) { Write-Host "Some files in app\build are in use (close Android Studio for a fully clean build); continuing" -ForegroundColor Yellow }
    }

    $outs = foreach ($variant in $variants) {
        $apkDir = Join-Path $root "app\build\outputs\apk\$variant"
        $out = Join-Path $dist $(if ($variant -eq 'release') { 'ProxyApp-release.apk' } else { 'ProxyApp.apk' })
        Remove-Item $out -ErrorAction SilentlyContinue
        if (Test-Path $apkDir) { Remove-Item (Join-Path $apkDir '*.apk') -ErrorAction SilentlyContinue }
        if ($variant -eq 'release') {
            & "$root\gradlew.bat" :app:assembleRelease
        } else {
            & "$root\gradlew.bat" :app:assembleDebug
        }
        if ($LASTEXITCODE -ne 0) { throw "Gradle $variant build failed (exit $LASTEXITCODE)" }
        $apk = Get-ChildItem $apkDir -Filter '*.apk' -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $apk) { throw "APK not found in $apkDir" }
        if ($apk.Name -like '*unsigned*') { Write-Host "Release APK is unsigned (no signingConfig); it cannot be installed as is" -ForegroundColor Yellow }
        Copy-Item $apk.FullName $out -Force
        Write-Host "Built $out ($([math]::Round((Get-Item $out).Length / 1MB, 1)) MB, $(Get-Date -Format 'yyyy-MM-dd HH:mm'))" -ForegroundColor Green
        $out
    }

    if ($Install) {
        $sdk = (Get-Content "$root\local.properties" | Where-Object { $_ -like 'sdk.dir=*' }) -replace '^sdk.dir=', '' -replace '\\\\', '\' -replace ':\\', ':\' -replace '/', '\'
        $adb = Join-Path $sdk 'platform-tools\adb.exe'
        if (-not (Test-Path $adb)) { $adb = 'adb' }
        & $adb install -r @($outs)[0]
        if ($LASTEXITCODE -ne 0) { throw "adb install failed" }
    }
}
finally { Pop-Location }
