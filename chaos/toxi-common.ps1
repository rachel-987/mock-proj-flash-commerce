# Dot-source from utility scripts. Limit fault injection to named local proxies.
function Toxi($method,$path,$body=$null,[int]$ApiPort=8474) {
    $p=@{Method=$method;Uri="http://127.0.0.1:$ApiPort$path";UserAgent='FlashCommerce-Chaos-Test/1.0';TimeoutSec=10;ErrorAction='Stop'}
    if ($null -ne $body) {$p.ContentType='application/json';$p.Body=ConvertTo-Json -InputObject $body -Depth 6 -Compress}
    Invoke-RestMethod @p
}
function ProxyPort($target) {if ($target -eq 'redis') {8475} else {8474}}
function CheckProxy($target) {
    $p=Toxi GET "/proxies/$target" $null (ProxyPort $target)
    $listen='15433';$upstream='host.docker.internal:5433'
    if ($target -eq 'redis') {$listen='16379';$upstream='host.docker.internal:6379'}
    if ($p.upstream -ne $upstream -or $p.listen -notmatch ":$listen$") {throw 'Unexpected proxy mapping; no change performed'}
    $p
}
function AddDemoToxic($target,$name,$type,$attributes) {
    $p=CheckProxy $target
    if (!$p.enabled -or @($p.toxics | Where-Object {$_}).Count -gt 0) {throw 'Proxy disabled or already has a fault; clear your demo faults first'}
    Toxi POST "/proxies/$target/toxics" @{name=$name;type=$type;stream='downstream';toxicity=1.0;attributes=$attributes} (ProxyPort $target) | Out-Null
    Write-Host "Fault $name active on $target. Run clear-toxics.ps1 after demo."
}
