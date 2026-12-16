# Manual fault injection and automated experiments

Local isolated environment only. Keep existing CE-02/03/04 scripts unchanged. Manual faults persist until explicitly cleared; do not run automated experiments concurrently. All commands from project root.

## PostgreSQL latency

Existing Toxiproxy container must expose API 8474 and proxy 15433. Run ` .\chaos\setup-toxiproxy.ps1 `, then start the app with ` .\scripts\start-app.ps1 -PostgresProxy `. Use an inventory GET (not a warm catalog cache read). Run ` .\chaos\add-latency.ps1 -Milliseconds 500 ` and observe latency. Always run ` .\chaos\clear-toxics.ps1 ` after demo. Existing CE-03 uses a specific fixture; consult its parameters.

## Optional Redis timeout demo

Existing Toxiproxy does not expose a Redis proxy port. Only if wanted, create a separate local proxy container without changing the existing containers:

```powershell
.\chaos\setup-toxiproxy.ps1 -Target redis -CreateRedisContainer
# Restart app in its own terminal with Redis routing enabled:
.\scripts\start-app.ps1 -RedisProxy
# Use an uncached product ID or wait for default L1 expiry.
.\chaos\add-redis-timeout.ps1
# Observe product read behavior and duration; always restore:
.\chaos\clear-toxics.ps1 -Target redis
```

API port 8475; Redis proxy 16379 -> host Redis 6379. Timeout toxic blocks responses; the configured Redis client timeout limits individual operations, not total HTTP time. Restart app without -RedisProxy to return to direct Redis. This optional experiment is not yet verified; do not record it as PASS until tested.

## Automated checks

` .\chaos\ce-01-redis-outage.ps1 -ProductId <existing-product-uuid> -ConfirmOutage ` stops and restores the existing Redis container; requires default L1 TTL and a valid product. Evidence saved under docs/evidence/chaos. ` .\chaos\ce-05-recovery-check.ps1 ` checks connectivity and clean PostgreSQL proxy, not all business invariants. Existing CE-02/03/04 retain their own setup and evidence requirements. Manual cleanup removes only fc-demo-latency and fc-demo-timeout, not other experiments' faults.
