param([string]$BaseUrl='http://127.0.0.1:8080')
$ErrorActionPreference='Stop'
if (([uri]$BaseUrl).Host -notin @('localhost','127.0.0.1','::1')) {throw 'Local app only'}
$path=Join-Path (Split-Path -Parent $PSScriptRoot) 'docs/architecture/openapi.json'
$r=Invoke-WebRequest -UseBasicParsing -Uri ($BaseUrl.TrimEnd('/')+'/v3/api-docs') -TimeoutSec 30
$spec=$r.Content | ConvertFrom-Json
if (!$spec.openapi -or !$spec.paths) {throw 'Invalid OpenAPI response'}
New-Item -ItemType Directory -Force (Split-Path -Parent $path) | Out-Null
[IO.File]::WriteAllText($path,$r.Content,(New-Object Text.UTF8Encoding($false)))
Write-Host "OpenAPI $($spec.openapi): $path"
