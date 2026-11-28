# Creates a shortcut for the current user only; does not launch the server.
#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$startup = [Environment]::GetFolderPath('Startup')
if (!$startup) { throw 'The current user Startup folder is unavailable.' }
$shortcutPath = Join-Path $startup 'psmux-dashboard-dev.lnk'
if (Test-Path -LiteralPath $shortcutPath) {
  throw 'Startup shortcut already exists. Run dev-startup-uninstall.ps1 first.'
}
$pwsh = Join-Path $PSHOME 'pwsh.exe'
$startScript = Join-Path $PSScriptRoot 'dev-start.ps1'
$shell = New-Object -ComObject WScript.Shell
try {
  $shortcut = $shell.CreateShortcut($shortcutPath)
  $shortcut.TargetPath = $pwsh
  $shortcut.Arguments = '-NoLogo -NoProfile -WindowStyle Hidden -File "{0}"' -f $startScript
  $shortcut.WorkingDirectory = $projectRoot
  $shortcut.Description = 'Start the psmux dashboard development server at user logon.'
  $shortcut.Save()
  [void][Runtime.InteropServices.Marshal]::ReleaseComObject($shortcut)
} finally {
  [void][Runtime.InteropServices.Marshal]::ReleaseComObject($shell)
}
Write-Host "Installed startup shortcut: $shortcutPath"
