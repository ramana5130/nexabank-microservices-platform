param([Parameter(Mandatory, Position=0)][string]$Name)
& "$PSScriptRoot/control-local.ps1" start $Name
