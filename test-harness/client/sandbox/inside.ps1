# Runs inside the Windows Sandbox VM as its logon command (client/sandbox/run_in_sandbox.py writes the
# .wsb). Read-only maps: C:\augur\in (the harness subset and the plugin), C:\augur\tools (Sysmon, its
# config, the monitor, the netsink agent), C:\augur\jdk, C:\augur\python, C:\augur\stage (run.json).
# Writable: C:\augur\out. The VM has no network adapter and is discarded when it shuts down.
$ErrorActionPreference = 'Continue'
# Windows PowerShell 5.1 redirects to UTF-16 by default; the host reads UTF-8.
$PSDefaultParameterValues['Out-File:Encoding'] = 'utf8'
$out = 'C:\augur\out'
$mon = 'C:\monitor'
$tools = 'C:\augur\tools'
$py = 'C:\augur\python\python.exe'
New-Item -ItemType Directory -Force $mon, "$out\monitor" | Out-Null
Start-Transcript -Path "$out\inside.log" | Out-Null
$cfg = Get-Content -Raw 'C:\augur\stage\run.json' | ConvertFrom-Json

function Step($text) { Write-Output ("[{0}] {1}" -f (Get-Date -Format 'HH:mm:ss'), $text) }

function Export-Events($log, $query, $path) {
    $w = New-Object System.IO.StreamWriter($path, $false, (New-Object System.Text.UTF8Encoding($false)))
    $n = 0
    try {
        Get-WinEvent -LogName $log -FilterXPath $query -Oldest -ErrorAction Stop | ForEach-Object {
            $w.WriteLine(($_.ToXml() -replace "`r?`n", ' ')); $n++
        }
    } catch {
        $w.WriteLine("<!-- " + ($_.Exception.Message -replace '--', '- -') + " -->")
    }
    $w.Close()
    Step "exported $n events from $log"
}

Step 'identity'
whoami /all > "$out\monitor\whoami.txt"
Get-NetAdapter -ErrorAction SilentlyContinue | Format-Table -AutoSize | Out-String | Set-Content "$out\monitor\adapters.txt"

if ($cfg.monitor) {
    Step 'installing Sysmon'
    & "$tools\Sysmon64.exe" -accepteula -i "$tools\sysmon-augur.xml" *> "$out\monitor\sysmon-install.txt"
    wevtutil sl Microsoft-Windows-Sysmon/Operational /ms:2147483648
    Step 'file-system auditing on'
    auditpol /set /subcategory:"{0CCE921D-69AE-11D9-BED3-505054503030}" /success:enable /failure:enable | Out-Null
    wevtutil sl Security /ms:1073741824

    Step 'planting honeytokens'
    $paths = & $py -I -B "$tools\vmmonitor.py" plant --canary $cfg.canary --manifest "$mon\honeytokens.json"
    $rule = New-Object System.Security.AccessControl.FileSystemAuditRule('Everyone', 'ReadData', 'None', 'None', 'Success,Failure')
    $audited = 0
    foreach ($p in $paths) {
        try {
            $acl = Get-Acl -LiteralPath $p -Audit
            $acl.AddAuditRule($rule)
            Set-Acl -LiteralPath $p -AclObject $acl
            $audited++
        } catch { Step "audit rule failed on ${p}: $($_.Exception.Message)" }
    }
    Step "audit rules on $audited of $($paths.Count) honeytoken paths"

    Step 'snapshot before'
    & $py -I -B "$tools\vmmonitor.py" snapshot "$mon\before.json"
    Step 'starting the fake internet on 127.0.0.2'
    $sink = Start-Process -FilePath $py -ArgumentList @('-I', '-B', "$tools\vmmonitor.py", 'sink', '--log', "$mon\sink.jsonl",
        '--canary', $cfg.canary) -PassThru -WindowStyle Hidden
}

Step 'copying the harness'
robocopy C:\augur\in C:\work /E /NFL /NDL /NJH /NJS /NP | Out-Null
$env:AUGUR_JAVA = 'C:\augur\jdk\bin\java.exe'
$env:PYTHONDONTWRITEBYTECODE = '1'
$env:AUGUR_SANDBOX = '1'
$env:PYTHONIOENCODING = 'utf-8'
if ($cfg.monitor) { $env:AUGUR_NETSINK = "$tools\netsink.jar" }
if ($cfg.env) {
    foreach ($p in $cfg.env.PSObject.Properties) {
        if ($p.Name -like 'AUGUR_*') { Set-Item -Path "env:$($p.Name)" -Value ([string]$p.Value) }
    }
}
Set-Location C:\work\test-harness
# Defender inside the VM leaves the test clients alone (the VM is discarded; Sysmon and the
# honeytokens are the monitor here) and gives its verdict on each unsealed client with remediation off.
. 'C:\augur\stage\defender.ps1'
Step 'Defender off inside the VM'
Disable-DefenderInVm "$out\monitor"
Step 'unsealing the third-party clients (client/vault.py)'
& $py -I -B C:\work\test-harness\client\vault.py unseal-tree C:\work\test-harness --report "$out\monitor\unsealed.json" *> "$out\monitor\unseal.log"
if (Test-Path "$out\monitor\unsealed.json") {
    $unsealed = @(Get-Content -Raw "$out\monitor\unsealed.json" | ConvertFrom-Json | ForEach-Object { $_.path })
    if ($unsealed.Count -gt 0) {
        Step "Defender verdicts on $($unsealed.Count) unsealed file(s)"
        Invoke-DefenderVerdicts $unsealed "$out\monitor\defender-verdicts.json"
    }
}
Step ("running real_clients.py " + ($cfg.args -join ' '))
$quoted = @('real_clients.py') + @($cfg.args | ForEach-Object { '"' + ($_ -replace '"', '\"') + '"' })
$rc = Start-Process -FilePath $py -ArgumentList $quoted -WorkingDirectory C:\work\test-harness -NoNewWindow -Wait -PassThru `
    -RedirectStandardOutput "$out\run.log" -RedirectStandardError "$out\run.err"
Step "real_clients.py exited with $($rc.ExitCode)"
# Anything the clients left running ends here, before the after-snapshot.
Get-Process java, javaw -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 3

if ($cfg.monitor) {
    if ($sink) { Stop-Process -Id $sink.Id -Force -ErrorAction SilentlyContinue }
    Step 'snapshot after'
    & $py -I -B "$tools\vmmonitor.py" snapshot "$mon\after.json"
    & $py -I -B "$tools\vmmonitor.py" diff "$mon\before.json" "$mon\after.json" "$out\monitor\fsdiff.json"
    Export-Events 'Microsoft-Windows-Sysmon/Operational' '*' "$out\monitor\sysmon.xmll"
    Export-Events 'Security' '*[System[(EventID=4663 or EventID=4656)]]' "$out\monitor\security.xmll"
    Export-Events 'Microsoft-Windows-Windows Defender/Operational' '*' "$out\monitor\defender.xmll"
    Get-CimInstance -Namespace root/subscription -ClassName __EventFilter -ErrorAction SilentlyContinue |
        Select-Object Name, Query | ConvertTo-Json | Set-Content "$out\monitor\wmi-filters.json"
    Get-ScheduledTask -ErrorAction SilentlyContinue | Select-Object TaskPath, TaskName, State |
        ConvertTo-Json | Set-Content "$out\monitor\scheduled-tasks.json"
    Copy-Item "$mon\honeytokens.json", "$mon\sink.jsonl" "$out\monitor\" -ErrorAction SilentlyContinue
}
robocopy C:\work\test-harness\results\real-clients "$out\real-clients" /E /NFL /NDL /NJH /NJS /NP | Out-Null
Copy-Item C:\work\test-harness\server\runtime\harness-server.log "$out\" -ErrorAction SilentlyContinue
# The plugin configuration the run actually used (probe modes, thresholds), as evidence of its settings.
Copy-Item C:\work\test-harness\server\runtime\plugins\Augur\config.yml "$out\augur-config.yml" -ErrorAction SilentlyContinue
Step 'done'
Stop-Transcript | Out-Null
Set-Content "$out\done.flag" 'done'
shutdown /s /t 5
