# Inspect partition ownership and lag on the existing local broker.
param(
    [Parameter(Mandatory, Position=0)]
    [ValidateSet('ledger','notification')][string]$Service
)
$ErrorActionPreference = 'Stop'
$group = "nexabank-$($Service.ToLowerInvariant())-v1"
$compose = Join-Path (Split-Path $PSScriptRoot) 'docker-compose.kafka.yml'
foreach ($view in @('--members','--offsets')) {
    $options = @($view)
    if ($view -eq '--members') { $options += '--verbose' }
    & docker --context desktop-linux compose -f $compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --group $group --describe @options
    if ($LASTEXITCODE -ne 0) { throw "Unable to inspect $group. Check Docker and Kafka." }
}
