$ErrorActionPreference='Stop'
if (Get-NetTCPConnection -LocalPort 8089 -State Listen -ErrorAction SilentlyContinue) {throw 'Port 8089 already occupied; check existing gateway'}
$path=Join-Path (Split-Path -Parent $PSScriptRoot) 'tools/mock-payment-gateway/server.py'
# Foreground process: Ctrl+C stops only this gateway.
& python $path
if ($LASTEXITCODE -ne 0) {throw 'Gateway exited with error'}
