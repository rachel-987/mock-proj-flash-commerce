param([switch]$FreshCompose)
$ErrorActionPreference='Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    # Existing containers are reused; fresh Compose is explicit to avoid collisions.
    $names=@('product-postgres','flashcommerce-redis','flash-commerce-kafka')
    $existing=@(& docker ps -a --format '{{.Names}}')
    if ($LASTEXITCODE -ne 0) { throw 'Docker unavailable' }
    if ($FreshCompose) {
        if (@($names | Where-Object {$_ -in $existing}).Count) { throw 'Existing local containers detected. Reuse them instead of creating a second stack.' }
        & docker compose config --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Invalid compose configuration' }
        & docker compose up -d
        if ($LASTEXITCODE -ne 0) { throw 'Compose startup failed' }
    } else {
        foreach ($name in $names) { if ($name -notin $existing) {throw "Missing $name; inspect compose and use -FreshCompose only for a fresh environment"} }
        foreach ($name in $names) {
            $running=& docker inspect -f '{{.State.Running}}' $name
            if ($LASTEXITCODE -ne 0) {throw "Inspect failed: $name"}
            if ($running -ne 'true') { & docker start $name; if ($LASTEXITCODE -ne 0) {throw "Start failed: $name"} }
        }
    }
    foreach ($port in @(5433,6379,9092)) {
        $ready=$false
        for ($i=0;$i -lt 30;$i++) {
            $tcp=New-Object Net.Sockets.TcpClient
            try {$task=$tcp.ConnectAsync('127.0.0.1',$port); if ($task.Wait(500) -and $tcp.Connected) {$ready=$true;break}} catch {} finally {$tcp.Dispose()}
            Start-Sleep -Seconds 1
        }
        if (!$ready) {throw "Port $port not reachable"}
    }
    Write-Host 'Infrastructure TCP ports reachable; database credentials and broker readiness are checked by app/tests.'
} finally {Pop-Location}
