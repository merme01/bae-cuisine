# Gives control back to the stock Monsieur Cuisine app and removes Toque.
# Usage: powershell -ExecutionPolicy Bypass -File tools\restore-robot.ps1 [-Ip 192.168.1.x] [-Uninstall]
param([string]$Ip = "", [switch]$Uninstall)
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }
if ($Ip -ne "") { & $adb connect "${Ip}:5555" | Out-Host }
& $adb push tools\robot\restore.sh /data/local/tmp/toque-restore.sh | Out-Null
# The exit code is read: restore.sh now refuses to disable Bae while Bae is still the home app, and a
# script that printed that refusal then said "done" would leave the robot one reboot from a dead end.
$out = & $adb shell "su -c 'sh /data/local/tmp/toque-restore.sh; echo exit=`$?'"
Write-Host $out
if ($out -notmatch "exit=0") {
    Write-Host "STOP: restore.sh did not succeed on the robot; Bae was NOT removed and the robot was not restarted. Fix the cause above, then try again."
    exit 2
}
if ($Uninstall) { & $adb uninstall app.toque | Out-Host }
& $adb reboot
Write-Host "Robot restarted on the stock app."
