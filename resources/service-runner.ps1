param(
  [Parameter(Mandatory)][string]$LogFile,
  [Parameter(Mandatory)][string]$CommandBase64
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$encoding = [Text.UTF8Encoding]::new($false)
# Native UTF-8 output must be decoded before it reaches the UTF-8 log writer.
[Console]::InputEncoding = $encoding
[Console]::OutputEncoding = $encoding
$OutputEncoding = $encoding
$PSStyle.OutputRendering = 'Ansi'
$maximumBytes = 262144
$exitCode = 1
$finished = $false

function Write-ServiceLog {
  param([string]$Text)
  # Bound individual lines as well as the total file size.
  if ($Text.Length -gt 16000) { $Text = $Text.Substring(0, 16000) + ' [line truncated]' }
  $bytes = $encoding.GetBytes($Text + [Environment]::NewLine)
  $size = 0
  if (Test-Path -LiteralPath $LogFile) { $size = (Get-Item -LiteralPath $LogFile).Length }
  if ($size + $bytes.Length -gt $maximumBytes) {
    for ($index = 3; $index -ge 1; $index--) {
      $source = if ($index -eq 1) { $LogFile } else { "$LogFile.$($index - 1)" }
      $destination = "$LogFile.$index"
      if (Test-Path -LiteralPath $source) {
        Move-Item -LiteralPath $source -Destination $destination -Force
      }
    }
  }
  $share = [IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete
  $stream = [IO.File]::Open($LogFile, [IO.FileMode]::Append, [IO.FileAccess]::Write, $share)
  try { $stream.Write($bytes, 0, $bytes.Length) } finally { $stream.Dispose() }
}

try {
  Write-ServiceLog "--- Started $([DateTime]::UtcNow.ToString('o')) ---"
  # A child shell isolates user 'exit' statements from this runner's final log entry.
  # Keep it in this console so psmux Ctrl+C reaches the service as well as the runner.
  $shell = Join-Path $PSHOME 'pwsh.exe'
  $command = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($CommandBase64))
  $bootstrap = @'
$encoding = [Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = $encoding
[Console]::OutputEncoding = $encoding
$OutputEncoding = $encoding
$PSStyle.OutputRendering = 'Ansi'
'@
  $encoded = [Convert]::ToBase64String(
    [Text.Encoding]::Unicode.GetBytes($bootstrap + [Environment]::NewLine + $command))
  & $shell -NoLogo -NoProfile -NonInteractive -EncodedCommand $encoded 2>&1 |
    ForEach-Object {
      $line = $_.ToString()
      Write-ServiceLog $line
      Write-Output $line
    }
  $exitCode = $LASTEXITCODE
  $finished = $true
} catch {
  Write-ServiceLog ("Runner error: " + $_.Exception.Message)
} finally {
  $result = if ($finished) { "exit code $exitCode" } else { 'interrupted; exit code unavailable' }
  Write-ServiceLog "--- Ended $([DateTime]::UtcNow.ToString('o')); $result ---"
}
exit $exitCode
