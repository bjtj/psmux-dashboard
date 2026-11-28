# Removes only this checkout's shortcut; leaves any running server untouched.
#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$startup = [Environment]::GetFolderPath('Startup')
if (!$startup) { throw 'The current user Startup folder is unavailable.' }
$shortcutPath = Join-Path $startup 'psmux-dashboard-dev.lnk'
if (!(Test-Path -LiteralPath $shortcutPath)) {
  Write-Host 'Startup shortcut is not installed.'
  exit 0
}
$shell = New-Object -ComObject WScript.Shell
try {
  $shortcut = $shell.CreateShortcut($shortcutPath)
  $startScript = Join-Path $PSScriptRoot 'dev-start.ps1'
  $expected = '-NoLogo -NoProfile -WindowStyle Hidden -File "{0}"' -f $startScript
  if ($shortcut.Arguments -ne $expected) {
    throw 'Shortcut belongs to another configuration; it was not removed.'
  }
  [void][Runtime.InteropServices.Marshal]::ReleaseComObject($shortcut)
} finally {
  [void][Runtime.InteropServices.Marshal]::ReleaseComObject($shell)
}
Remove-Item -LiteralPath $shortcutPath
Write-Host 'Startup shortcut removed. Any running development server is unchanged.'
