param([string]$Profiles='saga,resilience',[switch]$Build,[switch]$PostgresProxy,[switch]$RedisProxy)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) {throw 'Port 8080 is occupied. Stop your existing app first.'}
$health=Invoke-RestMethod 'http://127.0.0.1:8089/health' -TimeoutSec 5
if ($health.status -ne 'UP') {throw 'Start the mock gateway first'}
Push-Location $root
try {
    if ($Build) { & .\mvnw.cmd '-DskipTests' package; if ($LASTEXITCODE -ne 0) {throw 'Build failed'} }
    $jars=@(Get-ChildItem target -Filter '*.jar' -ErrorAction SilentlyContinue | Where-Object {$_.Name -notmatch 'sources|javadoc'})
    if ($jars.Count -ne 1) {throw 'Expected one executable jar. Run with -Build after cleaning stale artifacts.'}
    $java='java'; if ($env:JAVA_HOME) {$java=Join-Path $env:JAVA_HOME 'bin/java.exe'}
    $dbPort=5433; if ($PostgresProxy) {$dbPort=15433}
    $redisPort=6379; if ($RedisProxy) {$redisPort=16379}
    $argsList=@('-Duser.timezone=UTC','-jar',$jars[0].FullName,"--spring.profiles.active=$Profiles","--spring.datasource.url=jdbc:postgresql://127.0.0.1:$dbPort/flashcommerce",'--spring.data.redis.host=127.0.0.1',"--spring.data.redis.port=$redisPort",'--server.port=8080')
    Write-Host 'Foreground application; Ctrl+C stops it. No unrelated process is terminated.'
    & $java @argsList
    if ($LASTEXITCODE -ne 0) {throw "Java exit: $LASTEXITCODE"}
} finally {Pop-Location}
