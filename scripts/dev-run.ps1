# Internal psmux entry point. Use dev-start.ps1 instead of invoking this directly.
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $projectRoot
$logDirectory = Join-Path $projectRoot 'logs'
$null = New-Item -ItemType Directory -Force -Path $logDirectory
$logName = 'dev-server-{0}-{1}.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID
$exitCode = 1
$null = Start-Transcript -Path (Join-Path $logDirectory $logName)
try {
  if ($env:JAVA_HOME) { $env:PATH = "$(Join-Path $env:JAVA_HOME 'bin');$env:PATH" }
  & clojure -M:dev
  $exitCode = $LASTEXITCODE
} catch {
  Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
} finally {
  $null = Stop-Transcript
}
exit $exitCode
