# Local lab only. Review the dead letter and resolve the failure before using -Publish.
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][guid]$TransferId,
    [Parameter(Mandatory)][guid]$EventId,
    [switch]$Publish
)
$ErrorActionPreference = 'Stop'
# Both interpolated values are typed GUIDs. Never publish arbitrary DLT input.
$query = @"
SET NOCOUNT ON;
SELECT CONVERT(nvarchar(4000),o.payload)
FROM dbo.transfer_outbox o JOIN dbo.transfers t ON o.transfer_id=t.id
WHERE t.id='$TransferId'
  AND ((t.status='COMPLETED' AND o.event_type='TransferCompleted')
    OR (t.status='FAILED' AND o.event_type='TransferFailed'))
  AND o.published_at IS NOT NULL AND DATALENGTH(o.payload)<=8000
  AND JSON_VALUE(o.payload,'$.eventId')='$EventId'
  AND JSON_VALUE(o.payload,'$.eventType')=o.event_type
  AND JSON_VALUE(o.payload,'$.sourceAccountId')=t.source_account_id
  AND JSON_VALUE(o.payload,'$.targetAccountId')=t.target_account_id
  AND NOT EXISTS (SELECT 1 FROM notification_db.dbo.notifications
                  WHERE (transfer_id=t.id OR event_id='$EventId') AND channel='EMAIL');
"@
$rows = @($query | docker --context desktop-linux exec -i mssql-local bash -c 'SQLCMDPASSWORD=$MSSQL_SA_PASSWORD /opt/mssql-tools18/bin/sqlcmd -C -b -S localhost -U sa -d transaction_db -h -1 -W -w 8192')
if ($LASTEXITCODE -ne 0) { throw 'Outbox lookup failed.' }
$rows = @($rows | Where-Object { $_.Trim() })
if ($rows.Count -ne 1) { throw 'No eligible outbox event. Check both IDs and existing email rows.' }
$payload = $rows[0].Trim()
$event = $payload | ConvertFrom-Json
if ($event.transferId -cne $TransferId.ToString() -or $event.eventId -ne $EventId.ToString() -or
    $event.eventType -cnotin @('TransferCompleted', 'TransferFailed') -or $event.eventVersion -ne 1 -or $payload -match '[^ -~]') {
    throw 'Unexpected outbox payload. Inspect it manually.'
}
$topic = if ($event.eventType -ceq 'TransferCompleted') { 'nexabank.transfers.completed' } else { 'nexabank.transfers.failed' }
Write-Host "Topic $topic transfer $TransferId event $EventId amount $($event.amount) $($event.currency)"
if (!$Publish) { Write-Host 'Preview only. Use -Publish after reviewing the failure.'; return }
if ($PSCmdlet.ShouldProcess($TransferId, 'Republish original transfer event to all local subscribers')) {
    $compose = Join-Path (Split-Path $PSScriptRoot) 'docker-compose.kafka.yml'
    "$TransferId|$payload" | docker --context desktop-linux compose -f $compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:29092 --topic $topic --property parse.key=true --property 'key.separator=|' --sync
    if ($LASTEXITCODE -ne 0) { throw 'Replay unconfirmed. Check Kafka and Notification before retrying.' }
    Write-Host 'Event sent. Verify the email rows in notification_db.'
}
