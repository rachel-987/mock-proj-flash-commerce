# Shared acceptance helpers. Compatible with Windows PowerShell 5.1.
$ErrorActionPreference = 'Stop'
$script:ProjectRoot = Split-Path -Parent $PSScriptRoot
$script:AcceptanceRoot = $PSScriptRoot

function New-RunDirectory([string]$Directory = '') {
    if (!$Directory) {
        $Directory = Join-Path $script:AcceptanceRoot ('results/' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8))
    }
    New-Item -ItemType Directory -Path $Directory -Force | Out-Null
    return (Resolve-Path -LiteralPath $Directory).Path
}

function Invoke-NativeLogged {
    param([Parameter(Mandatory=$true)][string]$Executable, [string[]]$Arguments=@(), [string]$LogFile='')
    Get-Command $Executable -ErrorAction Stop | Out-Null
    $previousPreference = $ErrorActionPreference
    try {
        # Windows PowerShell wraps native stderr in ErrorRecord objects.
        # Preserve their message as text; judge the command by its exit code.
        $ErrorActionPreference = 'Continue'
        # Start from a nonzero code in case a native process cannot launch.
        $global:LASTEXITCODE = 1
        if ($LogFile) {
            & $Executable @Arguments 2>&1 | ForEach-Object { $_.ToString() } | Tee-Object -FilePath $LogFile | Out-Host
        } else {
            & $Executable @Arguments 2>&1 | ForEach-Object { $_.ToString() } | Out-Host
        }
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $previousPreference }
    if ($code -ne 0) { throw "Native command failed (exit $code): $Executable. Log: $LogFile" }
}

function Invoke-ChildScript {
    param([string]$RelativePath,[string[]]$Arguments=@(),[string]$LogFile='')
    $file = Join-Path $script:ProjectRoot $RelativePath
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing script: $file" }
    # A child process isolates exit statements and environment changes.
    Invoke-NativeLogged -Executable 'powershell.exe' -Arguments (@('-NoProfile','-File',$file) + $Arguments) -LogFile $LogFile
}

function Invoke-AcceptanceStage {
    param([string]$Name,[string]$ResultDirectory,[scriptblock]$Action)
    $run = New-RunDirectory $ResultDirectory
    $stageDir = Join-Path $run $Name
    if (Test-Path -LiteralPath $stageDir) { throw "Stage directory already exists: $stageDir" }
    New-Item -ItemType Directory -Path $stageDir | Out-Null
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $status = 'FAIL'; $message = ''; $caught = $null
    Write-Host "`n=== FlashCommerce: $Name ===" -ForegroundColor Cyan
    Push-Location $script:ProjectRoot
    try {
        & $Action $stageDir
        $status = 'PASS'
    } catch {
        $caught = $_; $message = $_.Exception.Message
        Write-Host $message -ForegroundColor Red
    } finally {
        Pop-Location
        $sw.Stop()
        [ordered]@{stage=$Name;status=$status;seconds=[math]::Round($sw.Elapsed.TotalSeconds,2);finishedUtc=[DateTime]::UtcNow.ToString('o');message=$message} |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $stageDir 'stage-result.json') -Encoding UTF8
        $color = if ($status -eq 'PASS') {'Green'} else {'Red'}
        Write-Host "$Name : $status | $stageDir" -ForegroundColor $color
    }
    if ($null -ne $caught) { throw $caught }
}

function Assert-TestEnvironment {
    # Tests use the project's local shared database; never silently stop a JVM.
    if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) { throw 'Stop the local application before running Maven/Pact acceptance tests.' }
    foreach ($name in @('SPRING_PROFILES_ACTIVE','SPRING_DATASOURCE_URL','SPRING_DATA_REDIS_HOST','SPRING_DATA_REDIS_PORT','SPRING_KAFKA_BOOTSTRAP_SERVERS','KAFKA_BOOTSTRAP_SERVERS','APP_MESSAGING_KAFKA_ENABLED','APP_MESSAGING_OUTBOX_ENABLED','APP_SAGA_ENABLED','SPRING_APPLICATION_JSON','SPRING_CONFIG_LOCATION','SPRING_CONFIG_ADDITIONAL_LOCATION','PAYMENT_GATEWAY_URL')) {
        if (Test-Path "Env:$name") { throw "Use a clean test terminal; inherited override: $name" }
    }
}

function Assert-SurefireResults {
    param([datetime]$StartedUtc,[string[]]$Expected=@(),[string]$OutputFile)
    $reportDir = Join-Path $script:ProjectRoot 'target/surefire-reports'
    $files = @(Get-ChildItem -LiteralPath $reportDir -Filter 'TEST-*.xml' -File -ErrorAction Stop | Where-Object { $_.LastWriteTimeUtc -ge $StartedUtc })
    if (!$files.Count) { throw 'No fresh Surefire XML reports were produced.' }
    $rows = @()
    foreach ($file in $files) {
        [xml]$xml = Get-Content -LiteralPath $file.FullName -Raw
        $suite = $xml.DocumentElement
        $name = [string]$suite.GetAttribute('name')
        $short = ($name -split '\.')[-1]
        if ($Expected.Count -gt 0 -and $short -notin $Expected) { continue }
        $rows += [pscustomobject]@{class=$name;tests=[int]$suite.GetAttribute('tests');failures=[int]$suite.GetAttribute('failures');errors=[int]$suite.GetAttribute('errors');skipped=[int]$suite.GetAttribute('skipped')}
    }
    $totals = [ordered]@{classes=$rows.Count;tests=0;failures=0;errors=0;skipped=0}
    foreach ($row in $rows) { foreach ($key in @('tests','failures','errors','skipped')) { $totals[$key] += $row.$key } }
    $executed = @($rows | Where-Object { $_.tests -gt 0 } | ForEach-Object { ($_.class -split '\.')[-1] })
    $missing = @($Expected | Where-Object { $_ -notin $executed })
    [ordered]@{totals=$totals;classes=@($rows);missingClasses=$missing} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $OutputFile -Encoding UTF8
    Write-Host ("Tests: {0}; failures: {1}; errors: {2}; skipped: {3}" -f $totals.tests,$totals.failures,$totals.errors,$totals.skipped)
    if ($missing.Count -or $totals.tests -le 0 -or $totals.failures -or $totals.errors -or $totals.skipped) { throw "Incomplete or unsuccessful test reports. Missing classes: $($missing -join ', '). See $OutputFile" }
}

function Invoke-MavenAcceptance {
    param([string[]]$Tests=@(),[string]$StageDir,[switch]$Full)
    Assert-TestEnvironment
    $argsList = @('test','-Dspring.profiles.active=test','-Duser.timezone=UTC','-Dsurefire.failIfNoSpecifiedTests=true')
    if ($Full) { $argsList = @('clean') + $argsList }
    else {
        if (!$Tests.Count) { throw 'No test classes specified.' }
        $argsList += ('-Dtest=' + ($Tests -join ','))
    }
    $start = [DateTime]::UtcNow
    Invoke-NativeLogged -Executable (Join-Path $script:ProjectRoot 'mvnw.cmd') -Arguments $argsList -LogFile (Join-Path $StageDir 'maven.txt')
    Assert-SurefireResults -StartedUtc $start -Expected $Tests -OutputFile (Join-Path $StageDir 'test-counts.json')
}

function Assert-LocalApp {
    $health = Invoke-RestMethod 'http://127.0.0.1:8080/actuator/health' -TimeoutSec 10
    if ($health.status -ne 'UP') { throw 'Local application health is not UP.' }
}

function Invoke-LocalApi {
    param([string]$Method,[string]$Path,$Body=$null)
    $p = @{Method=$Method;Uri=('http://127.0.0.1:8080/api/v1/' + $Path);TimeoutSec=30}
    if ($null -ne $Body) { $p.ContentType='application/json'; $p.Body=ConvertTo-Json -InputObject $Body -Compress }
    Invoke-RestMethod @p
}

function New-ProductFixture([string]$Prefix) {
    $p = Invoke-LocalApi POST 'products' @{sku=($Prefix + '-' + [guid]::NewGuid().ToString('N'));name="$Prefix fixture";description='Local acceptance fixture';price=18000000}
    if (!$p.id) { throw 'Product creation did not return an ID.' }
    if ($p.status -ne 'ACTIVE') { Invoke-LocalApi PATCH "products/$($p.id)/activate" | Out-Null }
    return [guid]$p.id
}
