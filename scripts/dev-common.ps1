# Shared helpers; dot-sourcing this file does not start or stop any process.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script:DevRoot = Split-Path -Parent $PSScriptRoot
$script:DevNamespace = 'psmux-dashboard-dev'
$script:DevSession = 'dashboard'

function Read-DevSettings {
  param([string]$Path = (Join-Path $script:DevRoot '.env'))
  $values = @{}
  if (Test-Path -LiteralPath $Path) {
    $lineNumber = 0
    foreach ($line in [IO.File]::ReadAllLines($Path)) {
      $lineNumber++
      $text = $line.Trim().TrimStart([char]0xFEFF)
      if (!$text -or $text.StartsWith('#')) { continue }
      if ($text -notmatch '^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
        throw "Invalid .env format at line $lineNumber."
      }
      $key = $Matches[1]
      $value = $Matches[2].Trim()
      if ($value.StartsWith('"') -or $value.StartsWith("'")) {
        if ($value.Length -lt 2 -or $value[-1] -ne $value[0]) {
          throw "Invalid .env quoting at line $lineNumber."
        }
        $value = $value.Substring(1, $value.Length - 2)
      }
      $values[$key] = $value
    }
  }
  $defaults = @{ PORT = '3000'; DASHBOARD_HOST = '127.0.0.1'; PSMUX_BIN = 'psmux' }
  foreach ($key in @($defaults.Keys)) {
    $environmentValue = [Environment]::GetEnvironmentVariable($key)
    if (![string]::IsNullOrWhiteSpace($environmentValue)) {
      $defaults[$key] = $environmentValue
    } elseif ($values.ContainsKey($key) -and ![string]::IsNullOrWhiteSpace($values[$key])) {
      $defaults[$key] = $values[$key]
    }
  }
  $portNumber = 0
  if (![int]::TryParse($defaults.PORT, [ref]$portNumber) -or
      $portNumber -lt 1 -or $portNumber -gt 65535) {
    throw 'PORT must be an integer between 1 and 65535.'
  }
  return $defaults
}

function Resolve-DevExecutable {
  param([string]$Name)
  $command = Get-Command $Name -CommandType Application -ErrorAction Stop | Select-Object -First 1
  return $command.Source
}

function Invoke-DevProcess {
  param([string]$Executable, [string[]]$Arguments, [int]$TimeoutSeconds = 10)
  $info = [Diagnostics.ProcessStartInfo]::new()
  $info.FileName = $Executable
  $info.WorkingDirectory = $script:DevRoot
  $info.UseShellExecute = $false
  $info.CreateNoWindow = $true
  $info.RedirectStandardOutput = $true
  $info.RedirectStandardError = $true
  foreach ($argument in $Arguments) { $info.ArgumentList.Add($argument) }
  $process = [Diagnostics.Process]::new()
  $process.StartInfo = $info
  try {
    [void]$process.Start()
    $output = $process.StandardOutput.ReadToEndAsync()
    $errors = $process.StandardError.ReadToEndAsync()
    if (!$process.WaitForExit($TimeoutSeconds * 1000)) {
      # Kill only the timed-out CLI client, never the psmux server or its sessions.
      $process.Kill()
      throw 'Command timed out.'
    }
    return @{
      ExitCode = $process.ExitCode
      Output = $output.GetAwaiter().GetResult()
      Error = $errors.GetAwaiter().GetResult()
    }
  } finally { $process.Dispose() }
}

function Invoke-DevPsmux {
  param([string[]]$Arguments)
  return Invoke-DevProcess $script:DevPsmux (@('-L', $script:DevNamespace) + $Arguments)
}

function Test-DevSession {
  $result = Invoke-DevPsmux @('has-session', '-t', $script:DevSession)
  if ($result.ExitCode -eq 0) { return $true }
  if ($result.ExitCode -eq 1) { return $false }
  throw "Cannot query the development session (exit $($result.ExitCode))."
}

function Get-DevUrl {
  $address = $script:DevSettings.DASHBOARD_HOST
  if ($address -eq '0.0.0.0') { $address = '127.0.0.1' }
  if ($address -eq '::') { $address = '::1' }
  $builder = [UriBuilder]::new('http', $address, [int]$script:DevSettings.PORT, '/login')
  return $builder.Uri.AbsoluteUri
}

function Test-DevHttp {
  try {
    $response = Invoke-WebRequest (Get-DevUrl) -TimeoutSec 2 -SkipHttpErrorCheck
    return ($response.StatusCode -eq 200 -and $response.Content -match 'psmux dashboard')
  } catch { return $false }
}

function Test-DevPortInUse {
  # Check all local addresses: another instance must not share this configured port.
  $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties()
  return @($listeners.GetActiveTcpListeners() | Where-Object {
    $_.Port -eq [int]$script:DevSettings.PORT
  }).Count -gt 0
}

function Start-DevServer {
  param([int]$TimeoutSeconds = 120)
  if (Test-DevSession) {
    if (Test-DevHttp) { Write-Host 'Development server is already running.'; return }
    throw 'Session exists but HTTP is not ready. Inspect it with dev-attach.ps1.'
  }
  if (Test-DevPortInUse) { throw 'Configured port is already in use. No session was started.' }
  if (!(Test-Path -LiteralPath (Join-Path $script:DevRoot 'resources/public/app.css'))) {
    throw 'CSS is missing. Run npm ci and npm run build:css first.'
  }
  $null = Resolve-DevExecutable 'clojure'
  $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
  $java = Resolve-DevExecutable $java
  $check = Invoke-DevProcess $java @('-version')
  if ($check.ExitCode -ne 0 -or ($check.Output + $check.Error) -notmatch 'version "21[.\-"]') {
    throw 'JDK 21 is required. Set JAVA_HOME before starting.'
  }
  $pwsh = Join-Path $PSHOME 'pwsh.exe'
  $runner = (Join-Path $PSScriptRoot 'dev-run.ps1').Replace("'", "''")
  $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes("& '$runner'"))
  $arguments = @('new-session', '-d', '-s', $script:DevSession, '--', $pwsh)
  $arguments += @('-NoLogo', '-NoProfile', '-EncodedCommand', $encoded)
  $result = Invoke-DevPsmux $arguments
  if ($result.ExitCode -ne 0) { throw 'Failed to create the development session.' }
  $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
  do {
    if (!(Test-DevSession)) { throw 'Development session exited. Check logs/dev-server-*.log.' }
    if (Test-DevHttp) { Write-Host "Development server ready: $(Get-DevUrl)"; return }
    Start-Sleep -Milliseconds 500
  } while ([DateTime]::UtcNow -lt $deadline)
  throw 'HTTP startup timed out. Session retained for inspection; no second instance was started.'
}

function Stop-DevServer {
  param([int]$TimeoutSeconds = 30)
  if (!(Test-DevSession)) { Write-Host 'Development session is already stopped.'; return }
  $result = Invoke-DevPsmux @('send-keys', '-t', $script:DevSession, 'C-c')
  if ($result.ExitCode -ne 0) { throw 'Failed to send Ctrl+C to the development session.' }
  $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
  do {
    if (!(Test-DevSession)) { Write-Host 'Development session stopped.'; return }
    Start-Sleep -Milliseconds 500
  } while ([DateTime]::UtcNow -lt $deadline)
  throw 'Shutdown timed out. Restart cancelled; the session was not forcibly terminated.'
}

function Invoke-DevAction {
  param([ValidateSet('start', 'stop', 'restart', 'status', 'attach')][string]$Action,
        [int]$TimeoutSeconds = 120)
  $mutex = $null
  $locked = $false
  $transcript = $false
  try {
    if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Run this script with PowerShell 7.' }
    $logDirectory = Join-Path $script:DevRoot 'logs'
    $null = New-Item -ItemType Directory -Force -Path $logDirectory
    $logName = 'dev-control-{0}-{1}.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID
    $null = Start-Transcript -Path (Join-Path $logDirectory $logName)
    $transcript = $true
    $script:DevSettings = Read-DevSettings
    $script:DevPsmux = Resolve-DevExecutable $script:DevSettings.PSMUX_BIN
    if ($Action -in @('start', 'stop', 'restart')) {
      $mutex = [Threading.Mutex]::new($false, 'Local\psmux-dashboard-dev-control')
      try { $locked = $mutex.WaitOne(0) }
      catch [Threading.AbandonedMutexException] { $locked = $true }
      if (!$locked) { throw 'Another development start/stop operation is in progress.' }
    }
    switch ($Action) {
      'start' { Start-DevServer $TimeoutSeconds }
      'stop' { Stop-DevServer $TimeoutSeconds }
      'restart' { Stop-DevServer 30; Start-DevServer $TimeoutSeconds }
      'status' {
        $session = Test-DevSession
        $http = Test-DevHttp
        Write-Host "Session: $session; HTTP ready: $http; URL: $(Get-DevUrl)"
        if (!$session -or !$http) { return 1 }
      }
      'attach' {
        if (!(Test-DevSession)) { throw 'Development session is not running.' }
        & $script:DevPsmux -L $script:DevNamespace attach -t $script:DevSession
        return $LASTEXITCODE
      }
    }
    return 0
  } catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    return 1
  } finally {
    if ($locked) { $mutex.ReleaseMutex() }
    if ($null -ne $mutex) { $mutex.Dispose() }
    if ($transcript) { $null = Stop-Transcript }
  }
}
