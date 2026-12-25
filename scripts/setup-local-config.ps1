# Create shared, per-user IntelliJ environment files without overwriting local edits.
$ErrorActionPreference = 'Stop'
$target = Join-Path $HOME 'NexaBank_Config'
$templates = Join-Path (Split-Path $PSScriptRoot) 'config/templates'
if (!(Test-Path -LiteralPath $target)) {
    $null = New-Item -ItemType Directory -Path $target
    if ($env:OS -eq 'Windows_NT') {
        $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        icacls.exe $target /inheritance:r /grant:r "*${sid}:(OI)(CI)F" | Out-Null
        if ($LASTEXITCODE) { throw "Could not restrict access to $target" }
    } else {
        chmod 700 $target
        if ($LASTEXITCODE) { throw "Could not restrict access to $target" }
    }
}
foreach ($name in 'database.env', 'transaction.env') {
    $file = Join-Path $target $name
    if (Test-Path -LiteralPath $file) {
        Write-Output "Kept existing $file"
        continue
    }
    [IO.File]::Copy((Join-Path $templates "$name.example"), $file, $false)
    Write-Output "Created $file"
}
