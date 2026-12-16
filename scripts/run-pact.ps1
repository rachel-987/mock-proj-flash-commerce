
param([switch]$BreakingChange)

$ErrorActionPreference = 'Stop'

# Resolve the project root independently of the current working directory.
$projectRoot = Split-Path -Parent $PSScriptRoot

$maven = Join-Path $projectRoot 'mvnw.cmd'
$provider = Join-Path $projectRoot 'tools/mock-payment-gateway/server.py'
$pact = Join-Path $projectRoot 'target/pacts/FlashCommerce-MockPaymentGateway.json'

# Fail early if the script is executed from an unexpected project structure.
if (!(Test-Path $maven)) {
    throw 'Maven Wrapper not found.'
}

if (!(Test-Path $provider)) {
    throw 'Existing mock gateway not found.'
}

if (Get-NetTCPConnection -LocalPort 18089 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 18089 is already in use.'
}

$tempProvider = $null
$process = $null
$code = 1

# Preserve the caller's working directory.
Push-Location $projectRoot

try {
    # Always generate the contract before verifying it.
    # Never rely on test execution order.
    & $maven test `
        '-Dtest=PaymentGatewayConsumerPactTest' `
        '-Dspring.profiles.active=test' `
        '-Duser.timezone=UTC' `
        '-Dpact.writer.overwrite=true'

    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }

    if (!(Test-Path $pact)) {
        throw 'Expected generated Pact JSON not found.'
    }

    if ($BreakingChange) {
        # Mutate a temporary provider copy only.
        # Never alter the original provider source.
        $original = Get-Content $provider -Raw

        $changed = $original.Replace(
            '"transactionId": transaction_id',
            '"transactionReference": transaction_id'
        )

        if ($changed -eq $original) {
            throw 'Provider source no longer matches mutation anchor.'
        }

        $tempProvider = Join-Path `
            ([System.IO.Path]::GetTempPath()) `
            ('pact-breaking-' + [guid]::NewGuid() + '.py')

        Set-Content `
            -Path $tempProvider `
            -Value $changed `
            -Encoding UTF8

        $provider = $tempProvider
    }

    # Start an isolated provider instance for contract verification.
    $process = Start-Process `
        -FilePath 'python' `
        -ArgumentList @('"' + $provider + '"', '--port', '18089') `
        -PassThru

    $ready = $false

    for ($i = 0; $i -lt 40; $i++) {
        if ($process.HasExited) {
            throw 'Provider exited unexpectedly.'
        }

        try {
            $response = Invoke-WebRequest `
                -Uri 'http://127.0.0.1:18089/health' `
                -UseBasicParsing `
                -TimeoutSec 1

            if ($response.StatusCode -eq 200) {
                $ready = $true
                break
            }
        }
        catch {
            Start-Sleep -Milliseconds 250
        }
    }

    if (!$ready) {
        throw 'Provider did not become ready.'
    }

    # Verify the generated consumer contract against the provider.
    & $maven test `
        '-Dtest=PaymentGatewayProviderPactIT' `
        '-Dspring.profiles.active=test' `
        '-Duser.timezone=UTC'

    $code = $LASTEXITCODE

    if ($BreakingChange -and $code -eq 0) {
        throw 'Breaking change unexpectedly passed verification.'
    }

    if ($BreakingChange -and $code -ne 0) {
        Write-Host 'Expected nonzero Maven exit.'
        Write-Host 'Confirm the report identifies the missing transactionId, not an infrastructure error.'
    }
}
finally {
    # Always stop the temporary provider process.
    if ($null -ne $process -and !$process.HasExited) {
        Stop-Process -Id $process.Id -Force
    }

    # Remove only the temporary mutated provider.
    if ($null -ne $tempProvider) {
        Remove-Item $tempProvider `
            -Force `
            -ErrorAction SilentlyContinue
    }

    # Restore the original working directory.
    Pop-Location
}

exit $code
