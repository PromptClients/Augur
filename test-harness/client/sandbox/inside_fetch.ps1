# Logon command of the fetch VM (client/sandbox/fetch_in_sandbox.py). This VM has a network adapter,
# because it downloads; it runs nothing it downloads. Read-only maps: C:\augur\cfg (this script,
# defender.ps1, vault.py, manifest.json), C:\augur\python. Writable: C:\augur\out (sealed vaults and
# reports only; the plain jars stay in C:\fetch inside the VM and vanish with it).
$ErrorActionPreference = 'Continue'
$PSDefaultParameterValues['Out-File:Encoding'] = 'utf8'
$out = 'C:\augur\out'
$cfg = 'C:\augur\cfg'
$py = 'C:\augur\python\python.exe'
Start-Transcript -Path "$out\inside.log" | Out-Null
. "$cfg\defender.ps1"

function Step($text) { Write-Output ("[{0}] {1}" -f (Get-Date -Format 'HH:mm:ss'), $text) }

Step 'Defender off inside the VM (real-time, behaviour, cloud, sample upload)'
Disable-DefenderInVm $out
$env:AUGUR_SANDBOX = '1'
$env:PYTHONDONTWRITEBYTECODE = '1'
$env:PYTHONIOENCODING = 'utf-8'

Step 'downloading the pinned files'
$p = Start-Process -FilePath $py -ArgumentList @('-I', '-B', "$cfg\vault.py", 'fetch', '--manifest', "$cfg\manifest.json",
    '--work', 'C:\fetch', '--out', "$out\vault", '--report', "$out\fetch-report.json") -NoNewWindow -Wait -PassThru `
    -RedirectStandardOutput "$out\fetch.log" -RedirectStandardError "$out\fetch.err"
Step "vault.py fetch exited with $($p.ExitCode)"

Step 'Defender verdicts (scan only, remediation disabled)'
$files = @(Get-ChildItem C:\fetch\files -File -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
Invoke-DefenderVerdicts $files "$out\defender-verdicts.json"
Remove-Item C:\fetch -Recurse -Force -ErrorAction SilentlyContinue

Step 'done'
Stop-Transcript | Out-Null
Set-Content "$out\done.flag" 'done'
shutdown /s /t 5
