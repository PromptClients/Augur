# Microsoft Defender inside the Windows Sandbox VM (dot-sourced by inside.ps1 and inside_fetch.ps1).
# The VM is discarded after every run, and the clients it holds are test subjects: Defender is told to
# leave them alone (real-time, behaviour and download scanning off, no cloud reports, no sample
# uploads), and asked once for its opinion of each client file with remediation disabled, so a
# detection would be recorded as evidence instead of deleting the file half way through a run.
# Measured on Windows 11 24H2 (round 14): Defender's service does not run inside Windows Sandbox at
# all (no engine, no signatures), so the status files record that and there is no verdict; the
# host's Defender only ever sees sealed vaults (client/vault.py).

function Save-DefenderStatus($path) {
    try {
        Get-MpComputerStatus -ErrorAction Stop |
            Select-Object AMServiceEnabled, AntivirusEnabled, RealTimeProtectionEnabled, BehaviorMonitorEnabled,
                IoavProtectionEnabled, OnAccessProtectionEnabled, IsTamperProtected, AMProductVersion,
                AntivirusSignatureVersion, AntivirusSignatureLastUpdated |
            ConvertTo-Json | Set-Content $path
    } catch {
        @{ error = $_.Exception.Message } | ConvertTo-Json | Set-Content $path
    }
}

function Disable-DefenderInVm($dir) {
    Save-DefenderStatus "$dir\defender-before.json"
    try {
        Set-MpPreference -DisableRealtimeMonitoring $true -DisableBehaviorMonitoring $true -DisableIOAVProtection $true `
            -DisableScriptScanning $true -MAPSReporting Disabled -SubmitSamplesConsent NeverSend -ErrorAction Stop
    } catch {
        "Set-MpPreference: $($_.Exception.Message)" | Add-Content "$dir\defender-errors.txt"
    }
    Save-DefenderStatus "$dir\defender-after.json"
}

# One custom scan per file with -DisableRemediation: no action, no quarantine, exclusions ignored;
# the console output lists what was detected (exit code 2 = threats found).
function Invoke-DefenderVerdicts($files, $path) {
    $mp = Join-Path $env:ProgramFiles 'Windows Defender\MpCmdRun.exe'
    $res = @()
    $on = $false
    try { $on = [bool](Get-MpComputerStatus -ErrorAction Stop).AntivirusEnabled } catch { }
    if (-not $on) {
        $res += [pscustomobject]@{ file = '*'; exit = -1; output = 'Defender is not running in this VM: no verdict' }
        ConvertTo-Json -InputObject @($res) -Depth 3 | Set-Content $path
        return
    }
    foreach ($f in $files) {
        if (-not (Test-Path $mp)) {
            $res += [pscustomobject]@{ file = $f; exit = -1; output = 'MpCmdRun.exe not found' }
            continue
        }
        $o = & $mp -Scan -ScanType 3 -File $f -DisableRemediation 2>&1 | Out-String
        $res += [pscustomobject]@{ file = $f; exit = $LASTEXITCODE; output = $o.Trim() }
    }
    ConvertTo-Json -InputObject @($res) -Depth 3 | Set-Content $path
}
