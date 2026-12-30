# PowerShell 7. Local synthetic identities only. No banking database access.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$envFile = Join-Path (Split-Path $PSScriptRoot) '.env'
$config = @{}
foreach ($line in Get-Content -LiteralPath $envFile) {
    if ($line -match '^([A-Z0-9_]+)=(.*)$') { $config[$Matches[1]] = $Matches[2] }
}

$base = 'http://localhost:8180'
$realm = "$base/admin/realms/nexabank"
$employees = @(
    @{username='priya'; firstName='Priya'; lastName='Sharma'; role='KYC_OFFICER'}
    @{username='ravi'; firstName='Ravi'; lastName='Kumar'; role='BANK_TELLER'}
    @{username='anjali'; firstName='Anjali'; lastName='Rao'; role='BANK_MANAGER'}
    @{username='bankadmin'; firstName='Bank'; lastName='Admin'; role='ADMIN'}
)

function Invoke-LocalRealmRequest($path, $body = $null) {
    $params = @{Uri="$realm/$path"; Headers=$headers; MaximumRedirection=0}
    if ($null -ne $body) {
        $params.Method = 'Post'
        $params.ContentType = 'application/json'
        $params.Body = ConvertTo-Json -InputObject $body -Depth 6 -Compress
    }
    Invoke-RestMethod @params
}

foreach ($employee in $employees) {
    $login = @{
        client_id='admin-cli'; grant_type='password'
        username=$config.KC_BOOTSTRAP_ADMIN_USERNAME
        password=$config.KC_BOOTSTRAP_ADMIN_PASSWORD
    }
    $token = Invoke-RestMethod "$base/realms/master/protocol/openid-connect/token" -Method Post -Body $login -MaximumRedirection 0
    $headers = @{Authorization="Bearer $($token.access_token)"}
    $name = $employee.username
    $key = 'NEXABANK_' + $name.ToUpperInvariant()
    $role = Invoke-LocalRealmRequest "roles/$($employee.role)"
    if ($role.composite -or $role.name -cne $employee.role) { throw "Unexpected role for $name" }
    $id = $config["${key}_SUBJECT"]
    if (!$id) {
        if ((Invoke-LocalRealmRequest "users?username=$name&exact=true") -or
            (Invoke-LocalRealmRequest "users?email=$name@example.com&exact=true")) {
            throw "Refusing to assign privileges to an unmanaged identity: $name"
        }
        $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) + 'a1!'
        $profile = @{
            username=$name; firstName=$employee.firstName; lastName=$employee.lastName
            email="$name@example.com"; enabled=$true; emailVerified=$false
            credentials=@(@{type='password'; value=$password; temporary=$false})
        }
        $created = Invoke-WebRequest "$realm/users" -Headers $headers -Method Post -MaximumRedirection 0 -ContentType 'application/json' -Body (ConvertTo-Json $profile -Depth 6)
        $id = ([guid](([uri]$created.Headers.Location[0]).Segments[-1])).ToString()
        Add-Content -LiteralPath $envFile -Value "`n${key}_SUBJECT=$id`n${key}_PASSWORD=$password"
    }
    $id = ([guid]$id).ToString()
    $user = Invoke-LocalRealmRequest "users/$id"
    if (!$user.enabled -or $user.username -cne $name -or $user.email -cne "$name@example.com") {
        throw "Profile mismatch for $name"
    }
    $path = "users/$id/role-mappings/realm"
    $assigned = (Invoke-LocalRealmRequest $path).name
    if ($assigned | Where-Object { $_ -notin @('default-roles-nexabank', $role.name) }) {
        throw "Unexpected direct realm roles for $name"
    }
    if ($assigned -cnotcontains $role.name) {
        $null = Invoke-LocalRealmRequest $path @($role)
    }
    $effective = (Invoke-LocalRealmRequest "$path/composite").name |
        Where-Object { $_ -in ($employees.role + 'CUSTOMER') }
    if (@($effective).Count -ne 1 -or $effective -cne $role.name) { throw "Role verification failed for $name" }
    Write-Output "$name verified: $effective"
}
