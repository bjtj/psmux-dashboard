#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../scripts/dev-common.ps1')
$script:Assertions = 0

function Assert-Dev {
  param([bool]$Condition, [string]$Message)
  $script:Assertions++
  if (!$Condition) { throw $Message }
}

function Assert-DevThrows {
  param([scriptblock]$Action, [string]$Pattern)
  $caught = $null
  try { & $Action } catch { $caught = $_.Exception.Message }
  Assert-Dev ($null -ne $caught -and $caught -like $Pattern) "Expected error: $Pattern"
}

# No real psmux process, HTTP request, or startup shortcut is used in this suite.
function Invoke-DevPsmux {
  param([string[]]$Arguments)
  $script:Calls.Add(($Arguments -join ' '))
  if ($Arguments[0] -eq 'has-session') {
    if (!$script:SessionResults.Count) { throw 'Unexpected session query.' }
    return @{ ExitCode = $script:SessionResults.Dequeue() }
  }
  return @{ ExitCode = 0 }
}

function Test-Path {
  param([string]$LiteralPath)
  if ($LiteralPath -like '*resources/public/app.css') { return $true }
  return Microsoft.PowerShell.Management\Test-Path -LiteralPath $LiteralPath
}

function Test-DevHttp { return $script:HttpReady }

function Test-DevPortInUse { return $script:PortBusy }

function Resolve-DevExecutable { param([string]$Name) return $Name }

function Invoke-DevProcess {
  param([string]$Executable, [string[]]$Arguments)
  return @{ ExitCode = 0; Output = ''; Error = 'openjdk version "21.0.7"' }
}

function Start-Sleep { param([int]$Milliseconds) }

function Reset-DevScenario {
  param([int[]]$Results, [bool]$Http = $false, [bool]$Busy = $false)
  $script:SessionResults = [Collections.Generic.Queue[int]]::new()
  foreach ($result in $Results) { $script:SessionResults.Enqueue($result) }
  $script:Calls = [Collections.Generic.List[string]]::new()
  $script:HttpReady = $Http
  $script:PortBusy = $Busy
}

$sample = [IO.Path]::GetTempFileName()
$savedEnvironment = @{}
try {
  foreach ($key in @('PORT', 'DASHBOARD_HOST', 'PSMUX_BIN')) {
    $savedEnvironment[$key] = [Environment]::GetEnvironmentVariable($key)
    [Environment]::SetEnvironmentVariable($key, $null)
  }
  [IO.File]::WriteAllText($sample, "PORT='4100'`nPSMUX_BIN=C:\Apps\psmux.exe`n")
  $settings = Read-DevSettings $sample
  Assert-Dev ($settings.PORT -eq '4100') 'Quoted port should be parsed.'
  Assert-Dev ($settings.PSMUX_BIN -eq 'C:\Apps\psmux.exe') 'Paths should remain literal.'
  $env:PORT = '4200'
  Assert-Dev ((Read-DevSettings $sample).PORT -eq '4200') 'Environment should take precedence.'
  $env:PORT = ' '
  Assert-Dev ((Read-DevSettings $sample).PORT -eq '4100') 'Blank environment should be ignored.'
  [IO.File]::WriteAllText($sample, "PORT='4100")
  Assert-DevThrows { Read-DevSettings $sample } '*quoting*'
  [IO.File]::WriteAllText($sample, 'PORT=70000')
  Assert-DevThrows { Read-DevSettings $sample } '*65535*'

  $script:DevSettings = @{ PORT = '3000'; DASHBOARD_HOST = '::' }
  Assert-Dev ((Get-DevUrl) -eq 'http://[::1]:3000/login') 'IPv6 wildcard should use loopback.'
  Reset-DevScenario @(0) -Http $true
  Start-DevServer
  Assert-Dev ($script:Calls.Count -eq 1) 'Existing ready session must not be duplicated.'
  Reset-DevScenario @(0)
  Assert-DevThrows { Start-DevServer } '*Session exists*'
  Reset-DevScenario @(1) -Busy $true
  Assert-DevThrows { Start-DevServer } '*port is already in use*'
  Assert-Dev ($script:Calls.Count -eq 1) 'Busy port must prevent session creation.'
  Reset-DevScenario @(2)
  Assert-DevThrows { Start-DevServer } '*Cannot query*'
  Reset-DevScenario @(1, 0) -Http $true
  Start-DevServer
  Assert-Dev ($script:Calls[1] -like 'new-session -d -s dashboard *') 'Start should detach.'
  Reset-DevScenario @(1, 1)
  Assert-DevThrows { Start-DevServer } '*session exited*'
  Reset-DevScenario @(1, 0)
  Assert-DevThrows { Start-DevServer -TimeoutSeconds 0 } '*startup timed out*'
  Assert-Dev (!($script:Calls -match 'kill')) 'Startup timeout must not kill sessions.'
  Reset-DevScenario @(1)
  Stop-DevServer
  Assert-Dev ($script:Calls.Count -eq 1) 'Stopping an absent session must be harmless.'
  Reset-DevScenario @(0, 1)
  Stop-DevServer
  Assert-Dev ($script:Calls[1] -eq 'send-keys -t dashboard C-c') 'Stop should send Ctrl+C.'
  Reset-DevScenario @(0, 0)
  Assert-DevThrows { Stop-DevServer -TimeoutSeconds 0; Start-DevServer } '*Shutdown timed out*'
  Assert-Dev (!($script:Calls -match 'new-session|kill')) 'Failed stop must prevent restart.'
  Write-Host "$script:Assertions script assertions passed. No real services were touched."
} finally {
  Remove-Item -LiteralPath $sample
  foreach ($key in $savedEnvironment.Keys) {
    [Environment]::SetEnvironmentVariable($key, $savedEnvironment[$key])
  }
}
