# Local development only. Create a service-only client and keep its secret out of Git.
$ErrorActionPreference = 'Stop'
$file = Join-Path (Split-Path $PSScriptRoot) '.env'
$config = Get-Content -LiteralPath $file | ConvertFrom-StringData
$base = 'http://localhost:8180'
$clients = "$base/admin/realms/nexabank/clients"
$login = @{
    client_id='admin-cli'; grant_type='password'
    username=$config.KC_BOOTSTRAP_ADMIN_USERNAME; password=$config.KC_BOOTSTRAP_ADMIN_PASSWORD
}
$token = Invoke-RestMethod "$base/realms/master/protocol/openid-connect/token" -Method Post -Body $login -MaximumRedirection 0
$headers = @{Authorization="Bearer $($token.access_token)"}
$query = "${clients}?clientId=transaction-service"
$existing = Invoke-RestMethod $query -Headers $headers -MaximumRedirection 0
if ($existing.Count -eq 0) {
    if ($config.TRANSACTION_CLIENT_SECRET) { throw 'Resolve the stale TRANSACTION_CLIENT_SECRET first.' }
    $definition = @{
        clientId='transaction-service'; protocol='openid-connect'; enabled=$true
        publicClient=$false; serviceAccountsEnabled=$true; fullScopeAllowed=$false
        standardFlowEnabled=$false; implicitFlowEnabled=$false; directAccessGrantsEnabled=$false
        protocolMappers=@(@{
            name='posting-audience'; protocol='openid-connect'; protocolMapper='oidc-audience-mapper'
            config=@{'included.custom.audience'='account-posting'; 'access.token.claim'='true'; 'id.token.claim'='false'}
        })
    }
    $response = Invoke-WebRequest $clients -Headers $headers -Method Post -ContentType 'application/json' -MaximumRedirection 0 -Body (ConvertTo-Json $definition -Depth 6)
    $id = ([guid](([uri]$response.Headers.Location[0]).Segments[-1])).ToString()
    $secret = (Invoke-RestMethod "$clients/$id/client-secret" -Headers $headers -MaximumRedirection 0).value
    if (!$secret) { throw 'Missing client secret' }
    Add-Content -LiteralPath $file -Value "`nTRANSACTION_CLIENT_SECRET=$secret"
} else {
    if (!$config.TRANSACTION_CLIENT_SECRET) { throw 'Existing client found. Supply its secret in .env without rotating it.' }
    $secret = $config.TRANSACTION_CLIENT_SECRET
}
$grant = @{client_id='transaction-service'; client_secret=$secret; grant_type='client_credentials'}
$issued = Invoke-RestMethod "$base/realms/nexabank/protocol/openid-connect/token" -Method Post -Body $grant -MaximumRedirection 0
# Inspect the issued claims for configuration mistakes. Account Service verifies the signature.
$payload = $issued.access_token.Split('.')[1].Replace('-', '+').Replace('_', '/')
$payload += '=' * ((4 - $payload.Length % 4) % 4)
$check = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($payload)) | ConvertFrom-Json
if (!$check.sub -or $check.azp -ne 'transaction-service' -or
    $check.aud -notcontains 'account-posting' -or $check.aud -contains 'nexabank-api') {
    throw 'Unexpected service token claims'
}
Write-Output 'Issued transaction-service token with account-posting audience.'
