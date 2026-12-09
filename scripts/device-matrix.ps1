#Requires -Version 5.1
<#
.SYNOPSIS
    Runs the IDUPI instrumented smoke test on a fleet of emulator AVDs.

.DESCRIPTION
    Builds the debug app and androidTest APKs once, then for each AVD boots the
    emulator headless, installs both APKs, runs DeviceMatrixSmokeTest, pulls the
    per-screen screenshots and the crash buffer, and writes a summary under
    build/device-matrix/. At most two emulators run at the same time.

.PARAMETER Avds
    AVD names, comma separated. Defaults to the six IDUPI prototype phones.

.PARAMETER Apk
    App APK under test. Defaults to app/build/outputs/apk/personal/debug/app-personal-debug.apk.

.PARAMETER FontScale
    System font scale applied to AVDs whose name contains "large" (default 1.3).
#>
[CmdletBinding()]
param(
    [string[]]$Avds = @(),
    [string]$Apk = "",
    [double]$FontScale = 1.3
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$sdkRoot = if ($env:ANDROID_HOME) {
    $env:ANDROID_HOME
} elseif ($env:ANDROID_SDK_ROOT) {
    $env:ANDROID_SDK_ROOT
} else {
    Join-Path $env:LOCALAPPDATA "Android\Sdk"
}
$emulator = Join-Path $sdkRoot "emulator\emulator.exe"
$adb = Join-Path $sdkRoot "platform-tools\adb.exe"

$defaultAvds = @(
    "idupi-small-29",
    "idupi-pixel-31",
    "idupi-pixel8-34",
    "Pixel_8",
    "idupi-large-36",
    "idupi-tablet-34"
)

if ($Avds.Count -eq 0) {
    $Avds = $defaultAvds
} elseif ($Avds.Count -eq 1 -and $Avds[0] -like "*,*") {
    $Avds = $Avds[0] -split ","
}
$targets = @($Avds | ForEach-Object { $_.Trim() } | Where-Object { $_ })

if (-not (Test-Path $emulator)) {
    throw "emulator not found at $emulator (set ANDROID_HOME or install the SDK)"
}
if (-not (Test-Path $adb)) {
    throw "adb not found at $adb (set ANDROID_HOME or install platform-tools)"
}

$installedAvds = @(& $emulator -list-avds 2>$null | ForEach-Object { $_.Trim() })
$missing = @($targets | Where-Object { $_ -notin $installedAvds })
if ($missing.Count -gt 0) {
    throw "AVD(s) not found: $($missing -join ', '). Available: $($installedAvds -join ', ')"
}

$appApk = if ([string]::IsNullOrWhiteSpace($Apk)) {
    Join-Path $repoRoot "app\build\outputs\apk\personal\debug\app-personal-debug.apk"
} else {
    $Apk
}
$testApk = Join-Path $repoRoot "app\build\outputs\apk\androidTest\personal\debug\app-personal-debug-androidTest.apk"
$outputRoot = Join-Path $repoRoot "build\device-matrix"

Write-Host "== IDUPI device matrix =="
Write-Host "SDK:   $sdkRoot"
Write-Host "AVDs:  $($targets -join ', ')"
Write-Host "Build: assembling debug + androidTest APKs"

Push-Location $repoRoot
try {
    & .\gradlew.bat :app:assemblePersonalDebug :app:assemblePersonalDebugAndroidTest
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed with exit code $LASTEXITCODE"
    }
} finally {
    Pop-Location
}

if (-not (Test-Path $appApk)) { throw "app APK not found: $appApk" }
if (-not (Test-Path $testApk)) { throw "androidTest APK not found: $testApk" }

New-Item -ItemType Directory -Force -Path $outputRoot | Out-Null

function Get-FreePort {
    param([int[]]$Exclude = @())
    for ($port = 5554; $port -le 5680; $port += 2) {
        if ($Exclude -contains $port) { continue }
        $available = $true
        try {
            $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $port)
            $listener.Start()
            $listener.Stop()
        } catch {
            $available = $false
        }
        if ($available) { return $port }
    }
    throw "no free emulator port in 5554..5680"
}

$ports = @{}
$chosen = @()
foreach ($avd in $targets) {
    $port = Get-FreePort -Exclude $chosen
    $ports[$avd] = $port
    $chosen += $port
}

# The worker is self-contained: Start-Job runs it in a separate process, so it
# cannot see the functions or variables defined above.
$worker = {
    param($cfg)

    $ErrorActionPreference = "Continue"
    $started = Get-Date
    $serial = "emulator-$($cfg.Port)"
    $result = [ordered]@{
        avd         = $cfg.Avd
        api         = ""
        install     = "failed"
        tests       = "failed"
        crashes     = 0
        screenshots = 0
        duration    = ""
        error       = ""
    }
    $emulatorProcess = $null

    New-Item -ItemType Directory -Force -Path $cfg.OutDir | Out-Null
    $emulatorLog = Join-Path $cfg.OutDir "emulator.log"
    $emulatorErr = Join-Path $cfg.OutDir "emulator.err.log"

    try {
        $emulatorArgs = @(
            "-avd", $cfg.Avd,
            "-no-window",
            "-no-snapshot",
            "-no-audio",
            "-no-boot-anim",
            "-gpu", "swiftshader_indirect",
            "-port", "$($cfg.Port)"
        )
        $emulatorProcess = Start-Process -FilePath $cfg.Emulator `
            -ArgumentList $emulatorArgs `
            -PassThru `
            -NoNewWindow `
            -RedirectStandardOutput $emulatorLog `
            -RedirectStandardError $emulatorErr

        $deadline = (Get-Date).AddMinutes(6)
        $booted = $false
        while ((Get-Date) -lt $deadline) {
            if ($emulatorProcess.HasExited) { break }
            $boot = (& $cfg.Adb -s $serial shell getprop sys.boot_completed 2>$null | Out-String).Trim()
            if ($boot -eq "1") {
                $booted = $true
                break
            }
            Start-Sleep -Seconds 2
        }
        if (-not $booted) {
            throw "emulator did not reach sys.boot_completed"
        }
        # BOOT_COMPLETED lags sys.boot_completed on a software-GPU emulator.
        # Installing while that broadcast is still pending can start a process
        # from the previous APK path and crash inside the framework.
        Start-Sleep -Seconds 10

        & $cfg.Adb -s $serial shell input keyevent 82 2>$null | Out-Null
        & $cfg.Adb -s $serial shell wm dismiss-keyguard 2>$null | Out-Null
        & $cfg.Adb -s $serial shell settings put global window_animation_scale 0 2>$null | Out-Null
        & $cfg.Adb -s $serial shell settings put global transition_animation_scale 0 2>$null | Out-Null
        & $cfg.Adb -s $serial shell settings put global animator_duration_scale 0 2>$null | Out-Null
        $fontScale = if ($cfg.IsLarge) { $cfg.FontScale } else { 1.0 }
        & $cfg.Adb -s $serial shell settings put system font_scale $fontScale 2>$null | Out-Null

        $result.api = (& $cfg.Adb -s $serial shell getprop ro.build.version.sdk 2>$null | Out-String).Trim()

        # Install over the existing build first. Only a release-signed leftover
        # (INSTALL_FAILED_UPDATE_INCOMPATIBLE) needs the uninstall: uninstalling
        # during a pending boot broadcast starts a stale process and crashes
        # inside ActivityThread, which is not the app under test.
        $appInstall = (& $cfg.Adb -s $serial install -r -t $cfg.AppApk 2>&1 | Out-String)
        if ($appInstall -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
            & $cfg.Adb -s $serial uninstall com.idupi.app 2>&1 | Out-Null
            & $cfg.Adb -s $serial uninstall com.idupi.app.test 2>&1 | Out-Null
            Start-Sleep -Seconds 2
            $appInstall = (& $cfg.Adb -s $serial install -r -t $cfg.AppApk 2>&1 | Out-String)
        }
        $testInstall = (& $cfg.Adb -s $serial install -r -t $cfg.TestApk 2>&1 | Out-String)
        if ($testInstall -notmatch "Success") {
            & $cfg.Adb -s $serial uninstall com.idupi.app.test 2>&1 | Out-Null
            Start-Sleep -Seconds 1
            $testInstall = (& $cfg.Adb -s $serial install -r -t $cfg.TestApk 2>&1 | Out-String)
        }
        Set-Content -Path (Join-Path $cfg.OutDir "install.log") -Value ($appInstall + "`n" + $testInstall) -Encoding UTF8
        $installOk = ($appInstall -match "Success") -and ($testInstall -match "Success")
        $result.install = if ($installOk) { "ok" } else { "failed" }
        if (-not $installOk) {
            throw "APK install failed"
        }

        # Fresh data is part of the contract: no server profile, no old drawer state.
        & $cfg.Adb -s $serial shell pm clear com.idupi.app 2>&1 | Out-Null
        Start-Sleep -Seconds 3
        & $cfg.Adb -s $serial logcat -b crash -c 2>&1 | Out-Null

        $instrument = (& $cfg.Adb -s $serial shell am instrument -w -r `
            -e class com.idupi.app.DeviceMatrixSmokeTest `
            com.idupi.app.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | Out-String)
        Set-Content -Path (Join-Path $cfg.OutDir "instrumentation.log") -Value $instrument -Encoding UTF8

        $passedMatch = [regex]::Match($instrument, "OK \((\d+) test")
        if ($passedMatch.Success -and $instrument -notmatch "FAILURES!!!") {
            $result.tests = "$($passedMatch.Groups[1].Value) passed"
        } else {
            $result.tests = "failed"
        }

        $remoteShots = "/sdcard/Android/data/com.idupi.app/files/device-matrix"
        $localShots = Join-Path $cfg.OutDir "screenshots"
        New-Item -ItemType Directory -Force -Path $localShots | Out-Null
        & $cfg.Adb -s $serial pull "$remoteShots/." $localShots 2>&1 | Out-Null
        $result.screenshots = @(Get-ChildItem -Path $localShots -Filter "*.png" -File -ErrorAction SilentlyContinue).Count

        $logcat = (& $cfg.Adb -s $serial logcat -d 2>&1 | Out-String)
        Set-Content -Path (Join-Path $cfg.OutDir "logcat.log") -Value $logcat -Encoding UTF8
        $crash = (& $cfg.Adb -s $serial logcat -b crash -d 2>&1 | Out-String)
        Set-Content -Path (Join-Path $cfg.OutDir "crash.log") -Value $crash -Encoding UTF8
        $appCrashes = [regex]::Matches($crash, "Process: com\.idupi\.app").Count
        if ($appCrashes -eq 0 -and $crash -match "FATAL EXCEPTION" -and $crash -match "com\.idupi\.app") {
            $appCrashes = 1
        }
        $result.crashes = $appCrashes
    } catch {
        $result.error = $_.Exception.Message
    } finally {
        if ($emulatorProcess) {
            & $cfg.Adb -s $serial emu kill 2>$null | Out-Null
            Start-Sleep -Seconds 2
            if (-not $emulatorProcess.HasExited) {
                Stop-Process -Id $emulatorProcess.Id -Force -ErrorAction SilentlyContinue
            }
        }
        $result.duration = "{0:n0}s" -f ((Get-Date) - $started).TotalSeconds
    }

    return [pscustomobject]$result
}

$rows = New-Object System.Collections.Generic.List[object]
for ($index = 0; $index -lt $targets.Count; $index += 2) {
    $chunk = @($targets[$index..([Math]::Min($index + 1, $targets.Count - 1))])
    $jobs = @()
    foreach ($avd in $chunk) {
        $cfg = [pscustomobject]@{
            Avd      = $avd
            Port     = $ports[$avd]
            Emulator = $emulator
            Adb      = $adb
            AppApk   = (Resolve-Path $appApk).Path
            TestApk  = (Resolve-Path $testApk).Path
            OutDir   = (Join-Path $outputRoot $avd)
            IsLarge  = $avd -like "*large*"
            FontScale = $FontScale
        }
        $jobs += Start-Job -ScriptBlock $worker -ArgumentList $cfg -Name "matrix-$avd"
    }

    $jobs | Wait-Job | Out-Null
    foreach ($job in $jobs) {
        $received = @(Receive-Job -Job $job)
        if ($received.Count -gt 0) {
            $rows.Add($received[-1])
        } else {
            $rows.Add([pscustomobject]@{
                avd         = ($job.Name -replace "^matrix-", "")
                api         = ""
                install     = "failed"
                tests       = "failed"
                crashes     = 0
                screenshots = 0
                duration    = ""
                error       = "the worker returned no result"
            })
        }
        Remove-Job -Job $job
    }

    Write-Host ""
    Write-Host "Finished: $($chunk -join ', ')"
    $rows | Format-Table avd, api, install, tests, crashes, screenshots, duration -AutoSize
}

$failures = @($rows | Where-Object {
    $_.install -ne "ok" -or
    $_.tests -notmatch "passed" -or
    $_.crashes -gt 0 -or
    $_.screenshots -lt 11 -or
    $_.error
})

$summaryPath = Join-Path $outputRoot "summary.md"
$summary = New-Object System.Collections.Generic.List[string]
$summary.Add("# IDUPI device matrix")
$summary.Add("")
$summary.Add("Generated: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')")
$summary.Add("")
$summary.Add("App APK: ``$appApk``")
$summary.Add("")
$summary.Add("| AVD | API | Install | Instrumentation | Crashes | Screenshots | Duration |")
$summary.Add("| --- | --- | --- | --- | --- | --- | --- |")
foreach ($row in $rows) {
    $summary.Add("| $($row.avd) | $($row.api) | $($row.install) | $($row.tests) | $($row.crashes) | $($row.screenshots) | $($row.duration) |")
}
$summary.Add("")
if ($failures.Count -eq 0) {
    $summary.Add("Result: PASSED")
} else {
    $summary.Add("Result: FAILED")
    foreach ($row in $failures) {
        $why = @()
        if ($row.install -ne "ok") { $why += "install" }
        if ($row.tests -notmatch "passed") { $why += "instrumentation" }
        if ($row.crashes -gt 0) { $why += "crash" }
        if ($row.screenshots -lt 11) { $why += "screenshots" }
        if ($row.error) { $why += $row.error }
        $summary.Add("- $($row.avd): $($why -join ', ')")
    }
}
Set-Content -Path $summaryPath -Value $summary -Encoding UTF8

Write-Host ""
$rows | Format-Table avd, api, install, tests, crashes, screenshots, duration -AutoSize
Write-Host "Summary: $summaryPath"
Write-Host "Screenshots: $outputRoot\<avd>\screenshots"

if ($failures.Count -gt 0 -or $rows.Count -ne $targets.Count) {
    exit 1
}
exit 0
