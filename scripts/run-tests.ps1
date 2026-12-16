$ErrorActionPreference='Stop'
if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) {throw 'Stop application before shared-database tests'}
# Reject inherited proxy/profile overrides rather than silently testing a different environment.
foreach ($name in @('SPRING_PROFILES_ACTIVE','SPRING_DATASOURCE_URL','SPRING_DATA_REDIS_PORT','APP_MESSAGING_KAFKA_ENABLED','APP_MESSAGING_OUTBOX_ENABLED','APP_SAGA_ENABLED','SPRING_APPLICATION_JSON','SPRING_CONFIG_LOCATION','SPRING_CONFIG_ADDITIONAL_LOCATION')) {
    if (Test-Path "Env:$name") {throw "Remove inherited $name in a clean test terminal"}
}
$root=Split-Path -Parent $PSScriptRoot
$dir=Join-Path $root ('diagnostics/logs'); New-Item -ItemType Directory -Force $dir | Out-Null
$log=Join-Path $dir ('final-regression-'+(Get-Date -Format yyyyMMdd-HHmmss-fff)+'.log')
Push-Location $root
try {
    $ErrorActionPreference='Continue'
    & .\mvnw.cmd clean test '-Dspring.profiles.active=test' '-Duser.timezone=UTC' 2>&1 | Tee-Object -FilePath $log
    $code=$LASTEXITCODE
    $ErrorActionPreference='Stop'
    if ($code -ne 0) {throw "Maven failed ($code). Log: $log"}
    Write-Host "PASS: $log"
} finally {Pop-Location}
