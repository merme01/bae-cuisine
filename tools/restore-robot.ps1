# Gives control back to the stock Monsieur Cuisine app and removes Toque.
# Usage: powershell -ExecutionPolicy Bypass -File tools\restore-robot.ps1 [-Ip 192.168.1.x] [-Serial adb-serial]
#        [-Uninstall] [-StockPackage de.silpion.mc2]
# Works on both robots: the stock app is not the same package on a Connect and on a Smart, and
# Bae disabled the motor service of the package of *this* robot. Re-enabling the other one would
# bring the stock app back unable to cook, so the model is recognised from the robot itself.
param([string]$Ip = "", [string]$Serial = "", [switch]$Uninstall, [string]$StockPackage = "")
# Get-StockPackage / Get-StockHomeActivity: shared with install-robot.ps1, in a file that holds
# nothing but functions (see its header).
. (Join-Path $PSScriptRoot "robot-model.ps1")
# Dot-sourcing (". restore-robot.ps1") only loads the functions, for tests: nothing above this line
# writes a variable, so a caller's own $adb is never overwritten.
if ($MyInvocation.InvocationName -eq ".") { return }

$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }

# Runs adb on the target; returns its output (stdout + stderr), exit code in $LASTEXITCODE.
function Invoke-Adb {
    $ErrorActionPreference = "Continue"   # adb writes progress on stderr: not an error
    $out = & $adb @target @args 2>&1 | ForEach-Object { "$_" } | Out-String
    return $out.Trim()
}
function Stop-Restore([string]$why) { Write-Host ("STOP: " + $why); exit 2 }

# Always ONE target (-s): with the robot seen over USB and Wi-Fi, or a phone plugged in as well, a
# command without -s is refused, and an unchecked push would leave an older toque-restore.sh to run.
if ($Ip -ne "") {
    & $adb connect "${Ip}:5555" | Out-Host
    if ($Serial -eq "") { $Serial = "${Ip}:5555" }
}
$target = @()
if ($Serial -eq "") {
    $ready = @((& $adb devices 2>$null) | Where-Object { $_ -match "^(\S+)\tdevice\s*$" } | ForEach-Object { ($_ -split "\t")[0] })
    if ($ready.Count -eq 0) { Stop-Restore "no robot seen by adb. Nothing was changed. Switch the robot on, plug the cable in (a Smart only answers over Wi-Fi: -Ip <IP>), then try again." }
    if ($ready.Count -gt 1) { Stop-Restore ("several adb devices are connected (" + ($ready -join ", ") + "). Nothing was changed. Name the robot with -Ip <IP> or -Serial <serial>.") }
    $Serial = $ready[0]
}
$target = @("-s", $Serial)
Write-Host "Robot: $Serial"

if ($StockPackage -eq "") {
    $props = (Invoke-Adb shell "getprop ro.product.model; getprop ro.board.platform; getprop ro.hardware") -split "`r?`n" |
        ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
    if ($props.Count -lt 3) {
        Stop-Restore "the robot did not answer which model it is (adb unreachable?). Nothing was changed. Switch the robot on, plug the cable in (a Smart only answers over Wi-Fi: -Ip <IP>), then try again."
    }
    $StockPackage = Get-StockPackage $props[0] $props[1] $props[2]
    if (-not $StockPackage) {
        Stop-Restore ("this robot is neither recognised as a Connect SKMC 1200 nor as a Smart SKMS 1200 (model '" + $props[0] + "', platform '" + $props[1] + "', hardware '" + $props[2] + "'). Nothing was changed: re-enabling the wrong stock app would leave the robot unable to cook. Give the package yourself with -StockPackage if you know it.")
    }
    Write-Host "Stock app of this robot: $StockPackage"
}
$StockHome = Get-StockHomeActivity $StockPackage
# From the script's own folder: the current directory may be anything.
$out = Invoke-Adb push (Join-Path $PSScriptRoot "robot\restore.sh") /data/local/tmp/toque-restore.sh
if ($LASTEXITCODE -ne 0) { Stop-Restore ("cannot copy restore.sh to the robot (" + $out + "). Nothing was changed.") }
$out = Invoke-Adb shell "su -c 'sh /data/local/tmp/toque-restore.sh $StockPackage $StockHome; echo exit=`$?'"
Write-Host $out
if ($out -notmatch "(?m)exit=0\s*$") {
    Stop-Restore "restore.sh did not succeed on the robot; Toque was NOT removed and the robot was not restarted. Fix the cause above, then try again."
}
if ($Uninstall) {
    # What Bae left in Magisk goes with it: bae-root.sh would give silent root at every boot to any app
    # installed later as app.toque, whatever its signature (TOOL-N5). Before the uninstall: it reads Bae's uid.
    $out = Invoke-Adb shell ("su -c '" + (Get-UninstallCleanup) + "'")
    if ($out -notmatch "cleaned") { Stop-Restore ("cannot remove Bae's boot scripts from /data/adb/service.d (" + $out + "). The stock app is back; Toque was NOT uninstalled. Try again.") }
    $out = Invoke-Adb uninstall app.toque
    Write-Host $out
    if ($out -notmatch "Success" -and (Invoke-Adb shell "pm path app.toque") -match "package:") {
        Stop-Restore ("adb uninstall app.toque did not succeed (" + $out + "). The stock app is back; the robot was not restarted.")
    }
    Write-Host "Toque removed, with its Magisk policy and its boot scripts."
}
[void](Invoke-Adb reboot)
Write-Host "Robot restarted on the stock app."
