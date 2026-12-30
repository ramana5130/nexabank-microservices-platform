# Manage the existing NexaBank containers on Windows Docker Desktop.
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Position=0)]
    [ValidateSet('start','stop','status')]
    [string]$Action = 'status',
    [ValidateRange(10,900)][int]$TimeoutSeconds = 180
)

$ErrorActionPreference = 'Stop'
# Dependencies first. Reverse this list for shutdown.
$containers = @(
    'mssql-local'
    'nexabank-microservices-platform-keycloak-db-1'
    'nexabank-microservices-platform-keycloak-1'
    'nexabank-kafka-lab-kafka-1'
    'nexabank-kafka-lab-ui-1'
)

function Invoke-LocalDocker {
    $result = & docker --context desktop-linux @args
    if ($LASTEXITCODE -ne 0) {
        throw "Docker $($args[0]) failed. Check Docker Desktop and the desktop-linux context."
    }
    return $result
}

function Get-ContainerState($name) {
    $state = Invoke-LocalDocker inspect --type container --format '{{json .State}}' $name
    return ($state | ConvertFrom-Json)
}

function Test-LocalSqlReady($name) {
    # Windows PowerShell can turn redirected native stderr into a terminating
    # error. Only this probe may fail while the database starts.
    $ErrorActionPreference = 'Continue'
    $output = 'SELECT 1' | & docker --context desktop-linux exec -i $name bash -c 'SQLCMDPASSWORD=$MSSQL_SA_PASSWORD /opt/mssql-tools18/bin/sqlcmd -C -b -l 3 -t 3 -S localhost -U sa' 2>&1
    if ($LASTEXITCODE -eq 0) { return $true }
    Write-Verbose "SQL Server not ready yet. $output"
    return $false
}

function Wait-ContainerReady($name) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        $state = Get-ContainerState $name
        if (!$state.Running -or $state.Paused) { throw "$name is $($state.Status). Check docker logs $name." }
        if ($state.Health) {
            if ($state.Health.Status -eq 'healthy') { return }
        } elseif ($name -eq 'mssql-local') {
            if (Test-LocalSqlReady $name) { return }
        } elseif ($name -eq 'nexabank-kafka-lab-ui-1') {
            try {
                $response = Invoke-WebRequest 'http://127.0.0.1:8090/' -UseBasicParsing -TimeoutSec 3
                if ($response.StatusCode -eq 200) { return }
            } catch {
                # HTTP is still starting.
            }
        } else {
            throw "$name has no configured Docker health check."
        }
        Start-Sleep -Seconds 2
    } while ($timer.Elapsed.TotalSeconds -lt $TimeoutSeconds)
    throw "$name did not become ready in $TimeoutSeconds seconds. Check docker logs $name."
}

$existing = @(Invoke-LocalDocker ps -a --format '{{.Names}}')
$missing = @($containers | Where-Object { $_ -notin $existing })
if ($Action -eq 'start' -and $missing.Count) {
    throw "Missing containers: $($missing -join ', '). Check the local setup. No containers were created."
}

if ($Action -eq 'stop') { [array]::Reverse($containers) }
foreach ($name in $containers) {
    if ($name -notin $existing) { Write-Warning "$name missing"; continue }
    $state = Get-ContainerState $name
    switch ($Action) {
        'status' {
            [pscustomobject]@{ Container = $name; State = $state.Status; Health = $state.Health.Status }
        }
        'start' {
            if (!$PSCmdlet.ShouldProcess($name, 'Start if needed and check readiness')) { continue }
            if (!$state.Running) {
                Write-Host "Starting $name..."
                $null = Invoke-LocalDocker start $name
            }
            Wait-ContainerReady $name
            Write-Host "$name ready"
        }
        'stop' {
            if (!$state.Running) { Write-Host "$name already stopped"; continue }
            if ($PSCmdlet.ShouldProcess($name, 'Stop container')) {
                $null = Invoke-LocalDocker stop --timeout 60 $name
                Write-Host "$name stopped"
            }
        }
    }
}
