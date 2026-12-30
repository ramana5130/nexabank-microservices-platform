# Inspect partition ownership and lag on the existing local broker.
$ErrorActionPreference = 'Stop'
$compose = Join-Path (Split-Path $PSScriptRoot) 'docker-compose.kafka.yml'
foreach ($view in @('--members','--offsets')) {
    $options = @($view)
    if ($view -eq '--members') { $options += '--verbose' }
    & docker --context desktop-linux compose -f $compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --group nexabank-ledger-v1 --describe @options
    if ($LASTEXITCODE -ne 0) { throw "Unable to inspect Ledger group. Check Docker and Kafka." }
}
