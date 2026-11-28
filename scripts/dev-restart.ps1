#Requires -Version 7.0
param([ValidateRange(1, 3600)][int]$TimeoutSeconds = 120)

. (Join-Path $PSScriptRoot 'dev-common.ps1')
exit (Invoke-DevAction -Action 'restart' -TimeoutSeconds $TimeoutSeconds)
