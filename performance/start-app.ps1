param([ValidateSet('baseline','tuned')][string]$Mode='baseline')
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..')
$dir="docs/evidence/performance/$Mode"
New-Item -ItemType Directory -Force $dir | Out-Null
$jar=Get-ChildItem target -Filter '*.jar' | Where-Object {$_.Name -notmatch 'sources|javadoc'} | Select-Object -First 1
if (!$jar) {throw 'Build executable jar first: .\mvnw.cmd -DskipTests package'}
# Change only heap size. Keep collector, cache, HTTP settings and workload constant.
$heap=if ($Mode -eq 'baseline') {'256m'} else {'512m'}
$java='java'; if ($env:JAVA_HOME) {$java=Join-Path $env:JAVA_HOME 'bin/java.exe'}
# Java writes version information to stderr even on success.
# Windows PowerShell 5.1 may turn redirected native stderr into ErrorRecords.
$previousErrorAction = $ErrorActionPreference
try {
    $ErrorActionPreference = 'Continue'
    $versionOutput = & $java -version 2>&1
    $versionExitCode = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $previousErrorAction
}
if ($versionExitCode -ne 0) { throw "java -version failed (exit code $versionExitCode)" }
$versionOutput | ForEach-Object { "$_" } | Set-Content "$dir/java-version.txt"
# Disable background expiration so reservation correctness can be observed after flash test.
# Disable asynchronous payment infrastructure: this benchmark covers product reads and order reservation only.
& $java "-Xms$heap" "-Xmx$heap" '-XX:+UseG1GC' '-Duser.timezone=UTC' "-Xlog:gc*:file=$dir/gc.log:time,uptime,level,tags" -jar $jar.FullName '--app.scheduling.enabled=false' '--app.messaging.kafka.enabled=false' '--app.messaging.outbox.enabled=false' '--app.payment.saga.enabled=false' '--logging.level.com.zaxxer.hikari=INFO' '--logging.level.fstr.mock.flash_commerce.catalog.infrastructure.cache=INFO'

if ($LASTEXITCODE -ne 0) { throw "Application exited with code $LASTEXITCODE" }
