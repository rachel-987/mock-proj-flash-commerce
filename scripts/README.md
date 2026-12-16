# Local automation (Windows PowerShell 5.1)

Run from project root. Existing Docker containers are reused. No Git, volume deletion or container recreation is performed. Fresh Compose is opt-in and requires matching local DB configuration. Scripts are local development only.

```powershell
.\scripts\start-infrastructure.ps1
# Terminal A (foreground)
.\scripts\start-gateway.ps1
# Terminal B (foreground)
.\scripts\start-app.ps1 -Build
# Terminal C, after app is ready
.\scripts\smoke-test.ps1 -ConfirmLocalWrite
.\scripts\export-openapi.ps1
```

Stop foreground app with Ctrl+C in its own terminal (no PID killing helper). Keep Docker running. In a clean terminal run ` .\scripts\run-tests.ps1 ` then the existing ` .\scripts\run-pact.ps1 ` as documented in README-PACT. Smoke test retains uniquely identified fixtures; do not run concurrent traffic or gateway experiments. It does not reset gateway mode or prove Kafka delivery independently. Use existing CE-04 for that.

See `../chaos/README.md`, `../profiling/README.md`, and existing performance guide. No claim that new scripts have passed Windows runtime tests until locally executed.
