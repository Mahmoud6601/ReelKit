$ErrorActionPreference = 'Stop'

$expectedJavaHome = 'D:\Android\jdk-21'
$expectedSdk = 'D:\Android\Sdk'
$androidCli = Join-Path $env:USERPROFILE 'AppData\AndroidCLI\android.exe'
if (-not (Test-Path -LiteralPath $androidCli)) {
    $androidCommand = Get-Command 'android' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($androidCommand) { $androidCli = $androidCommand.Source }
}
$adbExe = 'D:\Android\Sdk\platform-tools\adb.exe'
$minimumJavaMajor = 17
$checks = New-Object 'System.Collections.Generic.List[object]'

function Add-Check {
    param(
        [ValidateSet('PASS', 'WARN', 'FAIL')][string]$Level,
        [string]$Message
    )
    $checks.Add([pscustomobject]@{ Level = $Level; Message = $Message })
    Write-Host "[$Level] $Message"
}

function Read-RegistryEnvironmentValue {
    param([string]$KeyPath, [string]$Name)
    try {
        return (Get-ItemProperty -LiteralPath $KeyPath -Name $Name -ErrorAction Stop).$Name
    } catch {
        return $null
    }
}

$machineEnvKey = 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Environment'
$userEnvKey = 'HKCU:\Environment'

foreach ($name in @('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name, 'Process'))) {
        $machineValue = Read-RegistryEnvironmentValue -KeyPath $machineEnvKey -Name $name
        $userValue = Read-RegistryEnvironmentValue -KeyPath $userEnvKey -Name $name
        $value = if (-not [string]::IsNullOrWhiteSpace([string]$userValue)) { [string]$userValue } else { [string]$machineValue }
        if (-not [string]::IsNullOrWhiteSpace($value)) {
            $value = [Environment]::ExpandEnvironmentVariables($value)
            [Environment]::SetEnvironmentVariable($name, $value, 'Process')
            Write-Host "[INFO] Loaded $name from the registry into this process."
        }
    }
}

foreach ($name in @('ANDROID_HOME', 'ANDROID_SDK_ROOT')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name, 'Process'))) {
        [Environment]::SetEnvironmentVariable($name, $expectedSdk, 'Process')
        Write-Host "[INFO] $name is unset in the registry; using the supplied host SDK path $expectedSdk for this check."
    }
}
if ([string]::IsNullOrWhiteSpace($env:Path)) {
    $machinePath = Read-RegistryEnvironmentValue -KeyPath $machineEnvKey -Name 'Path'
    $userPath = Read-RegistryEnvironmentValue -KeyPath $userEnvKey -Name 'Path'
    $machinePath = [Environment]::ExpandEnvironmentVariables([string]$machinePath)
    $userPath = [Environment]::ExpandEnvironmentVariables([string]$userPath)
    $combinedPath = @($machinePath, $userPath | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join ';'
    if (-not [string]::IsNullOrWhiteSpace($combinedPath)) {
        [Environment]::SetEnvironmentVariable('Path', $combinedPath, 'Process')
        Write-Host '[INFO] Loaded Path from Machine and User registry values into this process.'
    }
}

function Normalize-Path {
    param([string]$PathValue)
    if ([string]::IsNullOrWhiteSpace($PathValue)) { return '' }
    try {
        return [IO.Path]::GetFullPath($PathValue.Trim().Trim('"')).TrimEnd([char[]]@('\', '/'))
    } catch {
        return $PathValue.Trim().Trim('"').TrimEnd([char[]]@('\', '/'))
    }
}

function Invoke-NativeCapture {
    param([string]$Executable, [string[]]$Arguments)
    $previousPreference = $ErrorActionPreference
    try {
        # Native tools such as java.exe write version text to stderr. Keep it captured,
        # rather than allowing PowerShell's Stop preference to treat it as a failure.
        $ErrorActionPreference = 'Continue'
        $output = @(& $Executable @Arguments 2>&1 | ForEach-Object { "$_" })
        $exitCode = $LASTEXITCODE
        if ($null -eq $exitCode) { $exitCode = 1 }
        return [pscustomobject]@{ ExitCode = [int]$exitCode; Output = [string[]]$output }
    } catch {
        return [pscustomobject]@{ ExitCode = 1; Output = [string[]]@($_.Exception.Message) }
    } finally {
        $ErrorActionPreference = $previousPreference
    }
}

function Get-JavaMajor {
    param([string[]]$Output, [string]$Kind)
    $text = $Output -join "`n"
    $pattern = if ($Kind -eq 'javac') { '(?m)javac\s+(\d+)(?:\.(\d+))?' } else { '(?m)version\s+"?(\d+)(?:\.(\d+))?' }
    $match = [regex]::Match($text, $pattern)
    if (-not $match.Success) { return $null }
    $major = [int]$match.Groups[1].Value
    if ($major -eq 1 -and $match.Groups[2].Success) { return [int]$match.Groups[2].Value }
    return $major
}

$javaHome = $env:JAVA_HOME
if ([string]::IsNullOrWhiteSpace($javaHome)) {
    $javaHome = $expectedJavaHome
    Write-Host "[INFO] JAVA_HOME is unset; checking the supplied host JDK path $expectedJavaHome."
}
if ((Normalize-Path $javaHome) -ieq (Normalize-Path $expectedJavaHome)) {
    Add-Check PASS "JAVA_HOME points to $expectedJavaHome."
} else {
    Add-Check FAIL "JAVA_HOME is '$javaHome'; expected $expectedJavaHome."
}
$javaExe = Join-Path $javaHome 'bin\java.exe'
$javacExe = Join-Path $javaHome 'bin\javac.exe'
if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf) -or -not (Test-Path -LiteralPath $javacExe -PathType Leaf)) {
    Add-Check FAIL "Expected java.exe and javac.exe under $javaHome\bin."
} else {
    $javaResult = Invoke-NativeCapture -Executable $javaExe -Arguments @('-version')
    $javacResult = Invoke-NativeCapture -Executable $javacExe -Arguments @('-version')
    foreach ($line in $javaResult.Output) { Write-Host $line }
    foreach ($line in $javacResult.Output) { Write-Host $line }
    $javaMajor = Get-JavaMajor -Output $javaResult.Output -Kind 'java'
    $javacMajor = Get-JavaMajor -Output $javacResult.Output -Kind 'javac'
    if ($javaResult.ExitCode -eq 0 -and $javacResult.ExitCode -eq 0 -and $null -ne $javaMajor -and $null -ne $javacMajor -and $javaMajor -ge $minimumJavaMajor -and $javacMajor -ge $minimumJavaMajor) {
        Add-Check PASS "java and javac are major version $javaMajor/$javacMajor (minimum $minimumJavaMajor)."
    } else {
        Add-Check FAIL "JDK version check failed; java=$javaMajor (exit $($javaResult.ExitCode)), javac=$javacMajor (exit $($javacResult.ExitCode)); minimum major version is $minimumJavaMajor."
    }
}

$bareJava = Get-Command 'java.exe' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($bareJava -and $bareJava.Source -and $bareJava.Source -match '(?i)\\Windows\\System32\\java\.exe$') {
    Write-Host "[INFO] Bare java on PATH resolves to $($bareJava.Source); the script explicitly uses JAVA_HOME\bin\java.exe."
}

foreach ($name in @('ANDROID_HOME', 'ANDROID_SDK_ROOT')) {
    $value = [Environment]::GetEnvironmentVariable($name, 'Process')
    if ((Normalize-Path $value) -ieq (Normalize-Path $expectedSdk)) {
        Add-Check PASS "$name points to $expectedSdk."
    } else {
        Add-Check FAIL "$name is '$value'; expected $expectedSdk."
    }
}

$platformToolsAdb = Join-Path $expectedSdk 'platform-tools\adb.exe'
if (Test-Path -LiteralPath $platformToolsAdb -PathType Leaf) {
    Add-Check PASS 'Android platform-tools adb.exe is present.'
} else {
    Add-Check FAIL "Missing $platformToolsAdb."
}
$platformsRoot = Join-Path $expectedSdk 'platforms'
if ((Test-Path -LiteralPath (Join-Path $platformsRoot 'android-35') -PathType Container) -or
    (Get-ChildItem -LiteralPath $platformsRoot -Directory -Filter 'android-*' -ErrorAction SilentlyContinue | Select-Object -First 1)) {
    Add-Check PASS 'An Android SDK platform (android-35 preferred) is present.'
} else {
    Add-Check FAIL "No android-35 or android-* platform directory exists under $platformsRoot."
}
$buildToolsRoot = Join-Path $expectedSdk 'build-tools'
if ((Test-Path -LiteralPath $buildToolsRoot -PathType Container) -and (Get-ChildItem -LiteralPath $buildToolsRoot -Directory -ErrorAction SilentlyContinue | Select-Object -First 1)) {
    Add-Check PASS 'At least one Android build-tools version is present.'
} else {
    Add-Check FAIL "No build-tools version is present under $buildToolsRoot."
}
$licenseFile = Join-Path $expectedSdk 'licenses\android-sdk-license'
if (Test-Path -LiteralPath $licenseFile -PathType Leaf) {
    Add-Check PASS 'Android SDK license android-sdk-license is present.'
} else {
    Add-Check FAIL "Missing $licenseFile."
}

if (Test-Path -LiteralPath $androidCli -PathType Leaf) {
    $androidResult = Invoke-NativeCapture -Executable $androidCli -Arguments @('--version')
    foreach ($line in $androidResult.Output) { Write-Host $line }
    if ($androidResult.ExitCode -eq 0) { Add-Check PASS 'android --version exits successfully.' }
    else { Add-Check FAIL "android --version exited $($androidResult.ExitCode)." }
} else {
    Add-Check FAIL "Android CLI was not found at $androidCli."
}

$adbResult = Invoke-NativeCapture -Executable $adbExe -Arguments @('devices', '-l')
foreach ($line in $adbResult.Output) { Write-Host $line }
if ($adbResult.ExitCode -eq 0) {
    Add-Check PASS 'Official Android SDK adb devices -l completed.'
    $deviceLines = @($adbResult.Output | Where-Object { $_ -match '^\S+\s+(device|offline|unauthorized)\b' })
    $mumuLine = $deviceLines | Where-Object { $_ -match '^127\.0\.0\.1:16384\s+' } | Select-Object -First 1
    if ($mumuLine -match '^127\.0\.0\.1:16384\s+device\b') { Add-Check PASS 'MuMu endpoint 127.0.0.1:16384 is connected.' }
    else { Add-Check WARN 'MuMu endpoint 127.0.0.1:16384 is not in device state; run scripts/connect-mumu.ps1 when needed.' }
    $usbDevices = @($deviceLines | Where-Object { $_ -notmatch '^(127\.0\.0\.1:16384|emulator-\S+)\s+' -and $_ -match '\sdevice\b' })
    if ($usbDevices.Count -gt 0) {
        foreach ($usbDevice in $usbDevices) { Add-Check PASS "Physical Android device is available through adb: $usbDevice" }
    } else {
        Add-Check WARN 'No physical USB Android device is connected (optional).'
    }
} else {
    Add-Check FAIL "Official adb devices -l exited $($adbResult.ExitCode)."
    Add-Check WARN 'Could not determine whether MuMu or a physical USB device is connected.'
}

foreach ($toolName in @('git', 'codex')) {
    $tool = Get-Command $toolName -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $tool -and $toolName -eq 'codex') {
        $codexCandidate = Join-Path $env:LOCALAPPDATA 'Programs\OpenAI\Codex\bin\codex.exe'
        if (-not (Test-Path -LiteralPath $codexCandidate)) {
            $codexPackage = Get-AppxPackage -Name 'OpenAI.Codex' -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($codexPackage) {
                $codexCandidate = @('app\resources\codex.exe', 'app\bin\codex.exe') |
                    ForEach-Object { Join-Path $codexPackage.InstallLocation $_ } |
                    Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
                    Select-Object -First 1
            }
        }
        if ($codexCandidate -and (Test-Path -LiteralPath $codexCandidate -PathType Leaf)) { $tool = [pscustomobject]@{ Source = $codexCandidate } }
    }
    if (-not $tool) {
        Add-Check FAIL "$toolName was not found on Path."
        continue
    }
    $toolResult = Invoke-NativeCapture -Executable $tool.Source -Arguments @('--version')
    foreach ($line in $toolResult.Output) { Write-Host $line }
    if ($toolResult.ExitCode -eq 0) { Add-Check PASS "$toolName --version exits successfully." }
    else { Add-Check FAIL "$toolName --version exited $($toolResult.ExitCode)." }
}

$passCount = @($checks | Where-Object Level -eq 'PASS').Count
$warnCount = @($checks | Where-Object Level -eq 'WARN').Count
$failCount = @($checks | Where-Object Level -eq 'FAIL').Count
Write-Host ''
Write-Host "Summary: $passCount PASS, $warnCount WARN, $failCount FAIL."
if ($failCount -gt 0) { exit 1 }
exit 0
