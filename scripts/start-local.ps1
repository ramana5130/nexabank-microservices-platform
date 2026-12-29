# Run in a foreground PowerShell terminal. Ctrl+C stops this session's JVMs.
[CmdletBinding()]
param(
    [ValidateRange(10, 900)][int]$TimeoutSeconds = 180,
    [switch]$CheckOnly
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$config = Join-Path $HOME 'NexaBank_Config'
$services = [ordered]@{
    'customer-service' = 8081
    'account-service' = 8082
    'transaction-service' = 8083
    'ledger-service' = 8084
    'api-gateway' = 8080
}
$processes = [System.Collections.Stack]::new()
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$logs = Join-Path $root 'build/local-logs'

function Get-LocalImport($name, $key) {
    $file = Join-Path $config "$name.env"
    if (!(Test-Path -LiteralPath $file) -or
            !(Select-String -LiteralPath $file -Pattern "^$key=\s*\S" -Quiet)) {
        throw "Set $key in $file first. Run scripts/setup-local-config.ps1 for missing files."
    }
    return ([uri]$file).AbsoluteUri + '[.properties]'
}

function Assert-LocalProcesses {
    foreach ($child in $processes) {
        if ($child.HasExited) { throw "A service exited (PID $($child.Id)). Check $logs." }
    }
}

if (!(Test-Path -LiteralPath $java)) { throw 'Set JAVA_HOME to your JDK 21 folder.' }
$db = Get-LocalImport 'database' 'MSSQL_SA_PASSWORD'
$transaction = Get-LocalImport 'transaction' 'TRANSACTION_CLIENT_SECRET'
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
$busy = $services.Values | Where-Object { $_ -in $listeners.Port }
if ($busy) { throw "Ports already in use: $($busy -join ', '). Stop those applications before starting." }

Push-Location $root
try {
    & .\gradlew.bat bootJar --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed.' }
    $null = New-Item -ItemType Directory -Force -Path $logs
    foreach ($name in $services.Keys) {
        $port = $services[$name]
        $jar = Get-ChildItem "backend/$name/build/libs/*.jar" |
            Where-Object Name -NotLike '*-plain.jar' |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (!$jar) { throw "Missing bootJar for $name" }
        $arguments = @('-jar', ('"' + $jar.FullName + '"'), "--server.port=$port")
        if ($name -eq 'ledger-service') {
            # Share only Kafka settings. The posting client secret belongs to Transaction.
            foreach ($line in Get-Content -LiteralPath (Join-Path $config 'transaction.env')) {
                if ($line -match '^KAFKA_EVENTS_ENABLED=(true|false)$' -or
                    $line -match '^KAFKA_BOOTSTRAP_SERVERS=[a-zA-Z0-9.,:-]+$') {
                    $arguments += "--$line"
                }
            }
        }
        if ($name -ne 'api-gateway') {
            $imports = if ($name -eq 'transaction-service') { "$db,$transaction" } else { $db }
            $arguments += "--spring.config.import=$imports"
        }
        Write-Host "Starting $name on $port..."
        $child = Start-Process -FilePath $java -ArgumentList $arguments -WindowStyle Hidden -PassThru -WorkingDirectory $root -RedirectStandardOutput "$logs/$name.log" -RedirectStandardError "$logs/$name.err.log"
        $processes.Push($child)
        $timer = [Diagnostics.Stopwatch]::StartNew()
        while ($true) {
            Assert-LocalProcesses
            if ($timer.Elapsed.TotalSeconds -ge $TimeoutSeconds) { throw "$name timed out. Check $logs/$name.log" }
            try {
                $health = Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 3
                if ($health.status -eq 'UP') { break }
            } catch {
                # Connection refused and HTTP 503 are expected during startup.
            }
            Start-Sleep -Seconds 1
        }
        Write-Host "$name UP ($port)"
    }
    Assert-LocalProcesses
    if (!$CheckOnly) {
        Write-Host "All services ready. Logs: $logs. Press Ctrl+C to stop."
        while ($true) { Start-Sleep -Seconds 2; Assert-LocalProcesses }
    }
} finally {
    while ($processes.Count) {
        $child = $processes.Pop()
        if (!$child.HasExited) { $child.Kill(); $child.WaitForExit() }
        $child.Dispose()
    }
    Pop-Location
}
