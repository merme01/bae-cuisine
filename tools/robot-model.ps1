# Which robot is this, and what belongs to it. Dot-sourced by tools\restore-robot.ps1 and
# tools\install-robot.ps1: ONLY functions here, no param() block and no variable at the top level.
# Dot-sourcing runs in the caller's scope, so anything else would overwrite the caller's own
# variables — $adb in particular, which install-robot.ps1 receives from toque-setup.ps1 with -Adb.

# Same positive recognition as BoardModel.detect (core): a model must be identified positively.
# Returns the stock app package, or $null when the robot is ambiguous — then we refuse, we do not guess.
function Get-StockPackage([string]$productModel, [string]$platform, [string]$hardware) {
    $chips = @($platform, $hardware) | ForEach-Object { $_.Trim().ToLowerInvariant() }
    $smart = ($productModel.Trim().ToLowerInvariant() -eq "spm288") -or ($chips -contains "mt8167")
    $connect = ($chips -contains "mt6580")
    if ($smart -and -not $connect) { return "com.tecpal.device.mc30" }   # Smart SKMS 1200
    if ($connect -and -not $smart) { return "de.silpion.mc2" }           # Connect SKMC 1200
    return $null
}

# Home activity (category.HOME) of the stock app, when it was actually seen on the robot.
# Same values as BoardModel.stockHomeActivity. "" when it is not known: set-home-activity finds the
# home activity of a bare package by itself, and no class name is invented here.
function Get-StockHomeActivity([string]$stockPackage) {
    if ($stockPackage -eq "com.tecpal.device.mc30") { return "com.tecpal.device.activity.MainActivity" }
    return ""
}
