# PowerShell 7. Local synthetic customers only. Run after Flyway V2.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot)
$issuer = 'http://localhost:8180/realms/nexabank'
$expected = [ordered]@{
    'asha.phase2' = 'D817C435-B191-491B-AC51-2AE9C6B0F50F'
    'ram.g' = '04E50E1E-113B-446D-A5B9-CCA53639EB48'
    'asha.mehta' = '9AF664CD-9A34-4E20-9463-CD3FB9D2D308'
}

function Invoke-CustomerSql([string]$query) {
    $output = $query | docker exec -i mssql-local sh -c 'SQLCMDPASSWORD="${MSSQL_SA_PASSWORD:-$SA_PASSWORD}" /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U sa -d customer_db -b -y 0 -x'
    if ($LASTEXITCODE) { throw "Customer SQL failed: $output" }
    $output -join "`n"
}

function Read-Customers {
    (Invoke-CustomerSql @'
SET NOCOUNT ON;
SELECT id, first_name, last_name, email, kyc_status, identity_issuer, identity_subject
FROM dbo.customers FOR JSON PATH, INCLUDE_NULL_VALUES;
'@) | ConvertFrom-Json
}

$ErrorActionPreference='Stop'
$base='http://localhost:8180'
$admin="$base/admin/realms/nexabank"
$config = @{}
foreach ($line in Get-Content .env) {
    if ($line -match '^([A-Z0-9_]+)=(.*)$') { $config[$Matches[1]] = $Matches[2] }
}
$token=Invoke-RestMethod "$base/realms/master/protocol/openid-connect/token" -Method Post -Body @{client_id='admin-cli';grant_type='password';username=$config.KC_BOOTSTRAP_ADMIN_USERNAME;password=$config.KC_BOOTSTRAP_ADMIN_PASSWORD}
$headers=@{Authorization="Bearer $($token.access_token)"}

function Invoke-RealmApi($path, $method='Get', $payload=$null) {
    $params = @{Headers=$headers; Method=$method; Uri="$admin/$path"; MaximumRedirection=0}
    if ($null -ne $payload) {
        $params.Body = ConvertTo-Json -InputObject $payload -Depth 6 -Compress
        $params.ContentType = 'application/json'
    }
    Invoke-RestMethod @params
}

if ((Invoke-RestMethod "$issuer/.well-known/openid-configuration").issuer -cne $issuer) {
    throw 'Unexpected issuer'
}
$role = Invoke-RealmApi 'roles/CUSTOMER'
$rows = Read-Customers
$values = foreach ($name in $expected.Keys) {
    $id = $expected[$name]
    $email = "$name@example.com"
    $row = $rows | Where-Object id -EQ $id
    if (!$row -or $row.email -cne $email) { throw "Unexpected customer $id" }
    $key = 'NEXABANK_' + $name.ToUpperInvariant().Replace('.', '_')
    $users = Invoke-RealmApi "users?username=$name&exact=true"
    if (!$users) {
        if ($row.identity_subject -or $config["${key}_SUBJECT"] -or (Invoke-RealmApi "users?email=$email&exact=true")) {
            throw "Existing link or email conflict for $name"
        }
        $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(20)) + 'a!'
        $newUser = @{
            username=$name; email=$email; firstName=$row.first_name; lastName=$row.last_name
            enabled=$true; emailVerified=$false
            credentials=@(@{type='password'; value=$password; temporary=$false})
        }
        $created = Invoke-WebRequest "$admin/users" -Headers $headers -Method Post -MaximumRedirection 0 -ContentType 'application/json' -Body (ConvertTo-Json $newUser -Depth 6)
        $subject = ([guid](([uri]$created.Headers.Location[0]).Segments[-1])).ToString()
        Add-Content .env "`n${key}_SUBJECT=$subject`n${key}_PASSWORD=$password"
    } else {
        $subject = ([guid]$users[0].id).ToString()
        if ($subject -cne $config["${key}_SUBJECT"]) { throw "Unrecognized Keycloak identity for $name" }
    }
    $user = Invoke-RealmApi "users/$subject"
    if (!$user.enabled -or $user.username -cne $name -or $user.email -cne $email) { throw "Unexpected profile for $name" }
    if ($row.identity_subject -and ($row.identity_subject -cne $subject -or $row.identity_issuer -cne $issuer)) {
        throw "Refusing to replace existing link for $name"
    }
    $path = "users/$subject/role-mappings/realm"
    if ((Invoke-RealmApi $path).name -cnotcontains 'CUSTOMER') {
        $null = Invoke-RealmApi $path Post @($role)
    }
    if ((Invoke-RealmApi $path).name -cnotcontains 'CUSTOMER') { throw "Missing role for $name" }
    "('$id','$email','$subject')"
}

Invoke-CustomerSql @"
SET NOCOUNT ON;
SET XACT_ABORT ON;
SET ARITHABORT ON;
SET QUOTED_IDENTIFIER ON;
BEGIN TRANSACTION;
DECLARE @links TABLE(id uniqueidentifier PRIMARY KEY, email nvarchar(255),
    subject nvarchar(255) COLLATE Latin1_General_100_BIN2);
INSERT INTO @links VALUES $($values -join ',');
UPDATE c SET identity_issuer = N'$issuer', identity_subject = l.subject,
    version = version + 1, updated_at = SYSDATETIMEOFFSET()
FROM dbo.customers c JOIN @links l ON l.id=c.id AND l.email=c.email
WHERE c.identity_subject IS NULL AND c.identity_issuer IS NULL;
IF (SELECT COUNT(*) FROM dbo.customers c WITH (UPDLOCK,HOLDLOCK)
    JOIN @links l ON l.id=c.id AND l.email=c.email
    WHERE c.identity_issuer=N'$issuer' AND c.identity_subject=l.subject) <> 3
    THROW 50001, 'Identity conflict or missing customer', 1;
COMMIT;
"@
Read-Customers | Where-Object { $expected.Values -contains $_.id } |
    Select-Object email, kyc_status, identity_subject
