# Gives control back to the stock Monsieur Cuisine app and removes Toque.
# Usage: powershell -ExecutionPolicy Bypass -File tools\restore-robot.ps1 [-Ip 192.168.1.x] [-Uninstall]
#        [-StockPackage de.silpion.mc2]
# Works on both robots: the stock app is not the same package on a Connect and on a Smart, and
# Bae disabled the motor service of the package of *this* robot. Re-enabling the other one would
# bring the stock app back unable to cook, so the model is recognised from the robot itself.
param([string]$Ip = "", [switch]$Uninstall, [string]$StockPackage = "")
# Get-StockPackage / Get-StockHomeActivity: shared with install-robot.ps1, in a file that holds
# nothing but functions (see its header).
. (Join-Path $PSScriptRoot "robot-model.ps1")
# Dot-sourcing (". restore-robot.ps1") only loads the functions, for tests: nothing above this line
# writes a variable, so a caller's own $adb is never overwritten.
if ($MyInvocation.InvocationName -eq ".") { return }

$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }

if ($Ip -ne "") { & $adb connect "${Ip}:5555" | Out-Host }
if ($StockPackage -eq "") {
    $props = (& $adb shell "getprop ro.product.model; getprop ro.board.platform; getprop ro.hardware") -split "`r?`n" |
        ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
    if ($props.Count -lt 3) {
        Write-Host "STOP: the robot did not answer which model it is (adb unreachable?). Nothing was changed. Switch the robot on, plug the cable in (a Smart only answers over Wi-Fi: -Ip <IP>), then try again."
        exit 2
    }
    $StockPackage = Get-StockPackage $props[0] $props[1] $props[2]
    if (-not $StockPackage) {
        Write-Host ("STOP: this robot is neither recognised as a Connect SKMC 1200 nor as a Smart SKMS 1200 (model '" + $props[0] + "', platform '" + $props[1] + "', hardware '" + $props[2] + "'). Nothing was changed: re-enabling the wrong stock app would leave the robot unable to cook. Give the package yourself with -StockPackage if you know it.")
        exit 2
    }
    Write-Host "Stock app of this robot: $StockPackage"
}
$StockHome = Get-StockHomeActivity $StockPackage
& $adb push tools\robot\restore.sh /data/local/tmp/toque-restore.sh | Out-Null
# The exit code is read: restore.sh refuses to disable Bae while Bae is still the home app, and a
# script that printed that refusal then said "done" would leave the robot one reboot from a dead end.
$out = & $adb shell "su -c 'sh /data/local/tmp/toque-restore.sh $StockPackage $StockHome; echo exit=`$?'"
Write-Host $out
if ($out -notmatch "exit=0") {
    Write-Host "STOP: restore.sh did not succeed on the robot; Bae was NOT removed and the robot was not restarted. Fix the cause above, then try again."
    exit 2
}
if ($Uninstall) { & $adb uninstall app.toque | Out-Host }
& $adb reboot
Write-Host "Robot restarted on the stock app."
