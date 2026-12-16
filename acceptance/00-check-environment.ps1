[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'environment' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    $java='java'; if ($env:JAVA_HOME) { $java=Join-Path $env:JAVA_HOME 'bin/java.exe' }
    Invoke-NativeLogged $java @('-version') (Join-Path $dir 'java.txt')
    $version = Get-Content -LiteralPath (Join-Path $dir 'java.txt') -Raw
    if ($version -match 'version\s+"(\d+)') {
        if ([int]$Matches[1] -lt 21) {throw 'JDK 21 or newer is required by pom.xml.'}
    } else {throw 'Could not identify the Java version.'}
    $javac='javac'; if ($env:JAVA_HOME) {$javac=Join-Path $env:JAVA_HOME 'bin/javac.exe'}
    Invoke-NativeLogged $javac @('-version') (Join-Path $dir 'javac.txt')
    Invoke-NativeLogged (Join-Path $script:ProjectRoot 'mvnw.cmd') @('-v') (Join-Path $dir 'maven.txt')
    Invoke-NativeLogged 'python' @('--version') (Join-Path $dir 'python.txt')
    Invoke-NativeLogged 'docker' @('info','--format','{{.ServerVersion}}') (Join-Path $dir 'docker.txt')
    foreach ($port in @(5433,6379,9092)) {
        $tcp=New-Object Net.Sockets.TcpClient
        try { $task=$tcp.ConnectAsync('127.0.0.1',$port); if (!$task.Wait(3000) -or !$tcp.Connected) { throw "Local port $port is unreachable." } }
        finally { $tcp.Dispose() }
        Write-Host "TCP $port : reachable"
    }
    Invoke-NativeLogged 'docker' @('exec','product-postgres','pg_isready','-U','app','-d','flashcommerce') (Join-Path $dir 'postgres.txt')
    Invoke-NativeLogged 'docker' @('exec','flashcommerce-redis','redis-cli','ping') (Join-Path $dir 'redis.txt')
    if ((Get-Content -LiteralPath (Join-Path $dir 'redis.txt') -Raw).Trim() -ne 'PONG') { throw 'Redis did not return PONG.' }
    Invoke-NativeLogged 'docker' @('exec','flash-commerce-kafka','/opt/kafka/bin/kafka-topics.sh','--bootstrap-server','localhost:9092','--list') (Join-Path $dir 'kafka.txt')
    $optional=@()
    foreach ($tool in @('k6','jcmd','jfr')) {
        $command=if ($tool -ne 'k6' -and $env:JAVA_HOME) {Join-Path $env:JAVA_HOME "bin/$tool.exe"} else {$tool}
        $available=[bool](Get-Command $command -ErrorAction SilentlyContinue)
        $optional += [pscustomobject]@{tool=$tool;available=$available}
        Write-Host "Optional runtime tool $tool : $available"
    }
    $optional | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $dir 'optional-tools.json') -Encoding UTF8
    Write-Host 'Service readiness checked. Actual database authentication is verified by integration tests.'
}
