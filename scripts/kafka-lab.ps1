$ErrorActionPreference = 'Stop'
$compose = Join-Path $PSScriptRoot '../docker-compose.kafka.yml'
docker compose -f $compose up -d --wait
if ($LASTEXITCODE -ne 0) { throw 'Check Docker Desktop and the Kafka lab logs.' }

# Give each exercise a fresh topic so previous records cannot satisfy our assertions.
$run = [guid]::NewGuid().ToString('N').Substring(0, 10)
$topic = "lab.transfers.completed.$run"
$exec = @('compose', '-f', $compose, 'exec', '-T', 'kafka')
$broker = @('--bootstrap-server', 'kafka:29092')
$topics = '/opt/kafka/bin/kafka-topics.sh'
docker @exec $topics @broker --create --topic $topic --partitions 3 --replication-factor 1
if ($LASTEXITCODE -ne 0) { throw 'Topic creation failed' }
docker @exec $topics @broker --describe --topic $topic
if ($LASTEXITCODE -ne 0) { throw 'Topic description failed' }

$record = 'T1001|{"eventId":"E1001","type":"TransferCompleted","transferId":"T1001","from":"Asha","to":"Ram","amount":500,"currency":"INR"}'
$record | docker @exec /opt/kafka/bin/kafka-console-producer.sh @broker --topic $topic --property parse.key=true --property 'key.separator=|'
if ($LASTEXITCODE -ne 0) { throw 'Publish failed' }

foreach ($group in @("ledger-$run","notifications-$run")) {
    Write-Host "Reading as $group"
    $line = docker @exec /opt/kafka/bin/kafka-console-consumer.sh @broker --topic $topic --group $group --from-beginning --max-messages 1 --timeout-ms 30000 --property print.partition=true --property print.offset=true --property print.key=true
    if ($LASTEXITCODE -ne 0 -or !$line -or !$line.Trim().EndsWith($record.Split('|')[1])) {
        throw "Event verification failed for $group"
    }
    Write-Host $line
}
Write-Host "Both groups received the same event. Inspect $topic at http://127.0.0.1:8090"
