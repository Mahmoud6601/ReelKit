param([int]$Port = 16384)

$ErrorActionPreference = 'Stop'
$adbExe = 'D:\Android\Sdk\platform-tools\adb.exe'
$endpoint = "127.0.0.1:$Port"

function Invoke-AdbCapture {
    param([string[]]$Arguments)
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = @(& $adbExe @Arguments 2>&1 | ForEach-Object { "$_" })
        $exitCode = $LASTEXITCODE
        if ($null -eq $exitCode) { $exitCode = 1 }
        return [pscustomobject]@{ ExitCode = [int]$exitCode; Output = [string[]]$output }
    } catch {
        return [pscustomobject]@{ ExitCode = 1; Output = [string[]]@($_.Exception.Message) }
    } finally {
        $ErrorActionPreference = $previousPreference
    }
}

if (-not (Test-Path -LiteralPath $adbExe -PathType Leaf)) {
    Write-Host "[FAIL] Official Android SDK adb not found at $adbExe."
    exit 1
}

$connectResult = Invoke-AdbCapture -Arguments @('connect', $endpoint)
foreach ($line in $connectResult.Output) { Write-Host $line }
if ($connectResult.ExitCode -ne 0) {
    Write-Host "[FAIL] Could not connect to MuMu at $endpoint."
    exit 1
}

$connected = $false
for ($attempt = 0; $attempt -lt 15; $attempt++) {
    $stateResult = Invoke-AdbCapture -Arguments @('-s', $endpoint, 'get-state')
    if ($stateResult.ExitCode -eq 0 -and ($stateResult.Output -join "`n") -match '(?m)^device\s*$') {
        $connected = $true
        break
    }
    Start-Sleep -Seconds 1
}
if (-not $connected) {
    Write-Host "[FAIL] MuMu at $endpoint did not reach device state."
    exit 1
}
Write-Host "[PASS] MuMu at $endpoint is in device state."

$properties = @(
    @{ Name = 'ro.product.model'; Label = 'Model' },
    @{ Name = 'ro.build.version.release'; Label = 'Android release' },
    @{ Name = 'ro.build.version.sdk'; Label = 'API level' },
    @{ Name = 'ro.product.cpu.abi'; Label = 'CPU ABI' }
)
foreach ($property in $properties) {
    $propertyResult = Invoke-AdbCapture -Arguments @('-s', $endpoint, 'shell', 'getprop', $property.Name)
    if ($propertyResult.ExitCode -eq 0) {
        Write-Host "$($property.Label): $($propertyResult.Output -join ' ')"
    } else {
        Write-Host "[FAIL] Could not read $($property.Name) from MuMu."
        exit 1
    }
}
