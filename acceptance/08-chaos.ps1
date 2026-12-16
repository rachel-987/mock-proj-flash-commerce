[CmdletBinding()]
param(
    [ValidateSet('Redis','Gateway','Database','Kafka','Recovery')][string]$Scenario='Redis',
    [guid]$ProductId=[guid]::Empty,
    [switch]$ConfirmLocalFault,
    [string]$ResultDirectory=''
)
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name ('chaos-' + $Scenario.ToLowerInvariant()) -ResultDirectory $ResultDirectory -Action {
    param($dir)
    if ($Scenario -ne 'Recovery' -and !$ConfirmLocalFault) {throw 'Use -ConfirmLocalFault only on isolated local services. No other traffic or experiments may run.'}
    Assert-LocalApp
    $appId=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
    $app=Get-CimInstance Win32_Process -Filter "ProcessId=$appId"
    if ($app.Name -notmatch '^javaw?\.exe$') {throw 'Expected a local Java application on port 8080.'}
    $log=Join-Path $dir 'chaos.txt'
    switch ($Scenario) {
        Redis {
            $id=$ProductId
            if ($id -eq [guid]::Empty) {$id=New-ProductFixture 'CHAOS-REDIS'}
            Invoke-ChildScript 'chaos/ce-01-redis-outage.ps1' @('-ProductId',$id.ToString(),'-ConfirmOutage') $log
        }
        Gateway {
            # CE-02 assumes a fresh circuit and synchronous order completion.
            if ($app.CommandLine -notmatch '--spring\.profiles\.active=resilience(\s|"|$)') {throw 'Restart app with scripts/start-app.ps1 -Profiles resilience before CE-02.'}
            Invoke-ChildScript 'chaos/ce-02-payment-gateway.ps1' @() $log
        }
        Database {
            $links=@(Get-NetTCPConnection -RemotePort 15433 -State Established -ErrorAction SilentlyContinue | Where-Object {$_.OwningProcess -eq $appId})
            if (!$links.Count) {throw 'Run chaos/setup-toxiproxy.ps1 and start app with -PostgresProxy before CE-03.'}
            # CE-03 asserts the exact 5/5/0 inventory fixture. Create it automatically.
            $id=$ProductId
            if ($id -eq [guid]::Empty) {
                $id=New-ProductFixture 'CHAOS-DB'
                Invoke-LocalApi POST 'inventories' @{productId=$id.ToString();initialStock=5} | Out-Null
                Invoke-LocalApi POST "inventories/products/$id/reserve" @{quantity=5} | Out-Null
            }
            $inventory=Invoke-LocalApi GET "inventories/products/$id"
            if ($inventory.totalStock -ne 5 -or $inventory.reservedStock -ne 5 -or $inventory.availableStock -ne 0) {throw 'CE-03 requires inventory total/reserved/available = 5/5/0.'}
            Invoke-ChildScript 'chaos/ce-03-database-latency.ps1' @('-ProductId',$id.ToString()) $log
        }
        Kafka {
            if ($app.CommandLine -notmatch '--spring\.profiles\.active=(saga,resilience|resilience,saga)(\s|"|$)') {throw 'Restart app with scripts/start-app.ps1 -Profiles saga,resilience before CE-04.'}
            Invoke-ChildScript 'chaos/ce-04-kafka-outage.ps1' @() $log
        }
        Recovery {
            Invoke-ChildScript 'chaos/ce-05-recovery-check.ps1' @() $log
            Write-Host 'Recovery stage verifies connectivity, not all business invariants.'
        }
    }
    Write-Host 'Detailed experiment evidence: docs/evidence/chaos (created by the existing scripts).'
}
