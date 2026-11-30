$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ([Guid]::NewGuid().ToString())
$null = New-Item -ItemType Directory -Path $root
$runner = Join-Path $PSScriptRoot '../resources/service-runner.ps1'
$file = Join-Path $root 'current.log'

function Invoke-TestCommand {
  param([string]$Command)
  $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($Command))
  & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -File $runner `
    -LogFile $file -CommandBase64 $encoded | Out-Null
  return $LASTEXITCODE
}

try {
  $code = Invoke-TestCommand "Write-Output 'hello'; [Console]::Error.WriteLine('failure'); exit 7"
  $text = Get-Content -LiteralPath $file -Raw
  if ($code -ne 7 -or $text -notmatch 'hello' -or $text -notmatch 'failure' -or
      $text -notmatch 'Started' -or $text -notmatch 'Ended.*exit code 7') {
    throw 'Output, error, or exit metadata was not preserved.'
  }
  $native = Join-Path $root 'unicode-output.cjs'
  @'
const text = '\u001b[38;2;255;71;133m\u256d\u2500 Storybook \ud55c\uae00 \u2713\u001b[39m';
process.stdout.write(text + '\n');
process.stderr.write(text + '\n');
'@ | Set-Content -LiteralPath $native -Encoding utf8NoBOM
  $previousInput = [Console]::InputEncoding
  $previousOutput = [Console]::OutputEncoding
  try {
    # Reproduce a service launched from a legacy Korean console code page.
    [Console]::InputEncoding = [Text.Encoding]::GetEncoding(949)
    [Console]::OutputEncoding = [Text.Encoding]::GetEncoding(949)
    $code = Invoke-TestCommand ("& node '" + $native.Replace("'", "''") + "'")
  } finally {
    [Console]::InputEncoding = $previousInput
    [Console]::OutputEncoding = $previousOutput
  }
  $text = [IO.File]::ReadAllText($file, [Text.UTF8Encoding]::new($false, $true))
  $expected = "`e[38;2;255;71;133m╭─ Storybook 한글 ✓`e[39m"
  if ($code -ne 0 -or ([regex]::Matches($text, [regex]::Escape($expected))).Count -ne 2) {
    throw 'Native UTF-8 stdout/stderr or ANSI escapes were not preserved.'
  }
  $code = Invoke-TestCommand "1..1500 | ForEach-Object { 'x' * 1000 }; exit 0"
  $files = @(Get-ChildItem -LiteralPath $root -Filter 'current.log*')
  if ($code -ne 0 -or $files.Count -ne 4) { throw 'Rotation did not retain four files.' }
  foreach ($item in $files) {
    if ($item.Length -gt 262144) { throw 'Log size limit exceeded.' }
  }
  Write-Output 'Service runner tests passed (Unicode, ANSI, stderr, exit code, rotation).'
} finally {
  # Only delete files created directly inside this test's unique temporary directory.
  Get-ChildItem -LiteralPath $root -File | Remove-Item -Force
  Remove-Item -LiteralPath $root
}
