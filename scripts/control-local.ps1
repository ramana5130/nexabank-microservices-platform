param(
    [Parameter(Mandatory)][ValidateSet('start','stop')][string]$Action,
    [Parameter(Mandatory)][ValidateSet('customer-service','account-service','transaction-service',
        'ledger-service','ledger-service-2','ledger-service-3','ledger-service-4','notification-service','api-gateway')][string]$Name
)

$ErrorActionPreference = 'Stop'
$control = Join-Path (Split-Path $PSScriptRoot) 'build/local-control'
$ready = Join-Path $control 'ready'
if (![IO.File]::Exists($ready)) {
    throw 'Start scripts\start-local.ps1 in this checkout and wait for "All services ready". Restart older launchers once.'
}
$session, $owner, $timeout = [IO.File]::ReadAllText($ready).Split(' ')
if ($session -notmatch '^[a-f0-9]{32}$' -or !(Get-Process -Id $owner -ErrorAction SilentlyContinue)) {
    throw 'Launcher unavailable. Restart scripts\start-local.ps1.'
}

$id = [guid]::NewGuid().ToString('N')
$request = Join-Path $control "$session.$id.$Action.$Name.request"
$reply = "$request.reply"
$timer = [Diagnostics.Stopwatch]::StartNew()
try {
    [IO.File]::WriteAllText($request, '')
    while (![IO.File]::Exists($reply)) {
        if ($timer.Elapsed.TotalSeconds -gt ([int]$timeout + 30) -or
            ![IO.File]::Exists($ready) -or ![IO.File]::ReadAllText($ready).StartsWith($session)) {
            throw 'Launcher did not confirm the request. Check the launcher terminal and service logs.'
        }
        Start-Sleep -Milliseconds 250
    }
    $result = [IO.File]::ReadAllText($reply)
    if ($result.StartsWith('ERROR:')) { throw $result }
    Write-Host $result
} finally {
    [IO.File]::Delete($request)
    [IO.File]::Delete($reply)
}
