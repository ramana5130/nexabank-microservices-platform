# Run in a foreground PowerShell terminal. Ctrl+C stops this session's JVMs.
[CmdletBinding()]
param(
    [ValidateRange(10, 900)][int]$TimeoutSeconds = 180,
    [switch]$CheckOnly,
    [ValidateRange(1,4)][int]$LedgerInstances = 1
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$config = Join-Path $HOME 'NexaBank_Config'
$services = [ordered]@{
    'customer-service' = 8081
    'account-service' = 8082
    'transaction-service' = 8083
    'ledger-service' = 8084
    'ledger-service-2' = 8085
    'ledger-service-3' = 8086
    'ledger-service-4' = 8087
    'notification-service' = 8091
    'api-gateway' = 8080
}
$startup = $services.Keys | Where-Object {
    $_ -notmatch '^ledger-service-(\d)$' -or [int]$Matches[1] -le $LedgerInstances
}
$processes = @{}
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

function Assert-LocalProcesses([switch]$AllowConsumerExit) {
    foreach ($service in @($processes.Keys)) {
        $child = $processes[$service]
        if (!$child.HasExited) { continue }
        if ($AllowConsumerExit -and ($service -like 'ledger-service*' -or $service -eq 'notification-service')) {
            Write-Warning "$service exited unexpectedly. Check $logs/$service.log and restart it with start-service.ps1."
            Stop-LocalApplication $service
        } else {
            throw "$service exited (PID $($child.Id)). Check $logs."
        }
    }
}

if (!(Test-Path -LiteralPath $java)) { throw 'Set JAVA_HOME to your JDK 21 folder.' }
$db = Get-LocalImport 'database' 'MSSQL_SA_PASSWORD'
$transaction = Get-LocalImport 'transaction' 'TRANSACTION_CLIENT_SECRET'
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
$busy = $startup | ForEach-Object { $services[$_] } | Where-Object { $_ -in $listeners.Port }
if ($busy) { throw "Ports already in use: $($busy -join ', '). Stop those applications before starting." }

function Stop-LocalApplication($name) {
    $child = $processes[$name]
    if (!$child) { return }
    if (!$child.HasExited) {
        $child.Kill()
        $child.WaitForExit()
    }
    $child.Dispose()
    $processes.Remove($name)
    Write-Host "$name stopped"
}

function Start-LocalApplication($name) {
    if ($processes.ContainsKey($name)) { return }
    try {
        $port = $services[$name]
        $active = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
        if ($port -in $active.Port) { throw "Port $port is already in use." }
        $module = $name -replace '^ledger-service-[2-4]$', 'ledger-service'
        $jar = Get-ChildItem "backend/$module/build/libs/*.jar" |
            Where-Object Name -NotLike '*-plain.jar' |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (!$jar) { throw "Missing bootJar for $name" }
        $arguments = @('-jar', ('"' + $jar.FullName + '"'), "--server.port=$port")
        if ($module -in 'ledger-service','notification-service') {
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
        $processes[$name] = $child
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
    } catch {
        Stop-LocalApplication $name
        throw
    }
}

function Invoke-LocalRequests {
    foreach ($request in Get-ChildItem -LiteralPath $control -Filter "$session.*.request" -File) {
        $parts = $request.Name.Split('.')
        if ($parts.Count -ne 5 -or $parts[1] -notmatch '^[a-f0-9]{32}$') { continue }
        $action = $parts[2]
        $name = $parts[3]
        if (!$services.Contains($name) -or $action -notin 'start','stop') { continue }
        # Claim the request before acting so a timed-out client can cancel queued work.
        try { [IO.File]::Move($request.FullName, "$($request.FullName).claimed") } catch { continue }
        [IO.File]::Delete("$($request.FullName).claimed")
        try {
            if ($action -eq 'start') {
                Start-LocalApplication $name
                $result = "$name UP ($($services[$name]))"
            } else {
                Stop-LocalApplication $name
                $result = "$name stopped"
            }
        } catch {
            $result = "ERROR: $($_.Exception.Message)"
            Write-Warning $result
        }
        $response = "$($request.FullName).reply"
        [IO.File]::WriteAllText("$response.tmp", $result)
        [IO.File]::Move("$response.tmp", $response)
    }
}

$control = Join-Path $root 'build/local-control'
$session = [guid]::NewGuid().ToString('N')
$ready = Join-Path $control 'ready'
Push-Location $root
try {
    & .\gradlew.bat bootJar --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed.' }
    $null = New-Item -ItemType Directory -Force -Path $logs
    foreach ($name in $startup) { Start-LocalApplication $name }
    Assert-LocalProcesses
    if (!$CheckOnly) {
        $null = New-Item -ItemType Directory -Force -Path $control
        [IO.File]::WriteAllText($ready, "$session $PID $TimeoutSeconds")
        Write-Host "All services ready. Logs: $logs. Press Ctrl+C to stop."
        Write-Host 'Use scripts\stop-service.ps1 or scripts\start-service.ps1 in another terminal.'
        while ($true) {
            Assert-LocalProcesses -AllowConsumerExit
            Invoke-LocalRequests
            Start-Sleep -Milliseconds 500
        }
    }
} finally {
    if ([IO.File]::Exists($ready) -and [IO.File]::ReadAllText($ready).StartsWith($session)) {
        [IO.File]::Delete($ready)
    }
    $order = @($services.Keys)
    [array]::Reverse($order)
    foreach ($name in $order) {
        try { Stop-LocalApplication $name } catch { Write-Warning $_ }
    }
    Pop-Location
}
