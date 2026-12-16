import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
const base = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const sale = __ENV.SALE_ID;
const run = __ENV.RUN_ID;
const vus = Number(__ENV.VUS || 1000);
if (!sale || !run || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}$/i.test(run)) throw new Error('SALE_ID and RUN_ID (UUID prefix) required');
const accepted = new Counter('orders_accepted');
const rejected = new Counter('quota_rejected');
const unexpected = new Counter('unexpected_errors');
export const options = {
  scenarios: { flash: {executor:'per-vu-iterations',vus,iterations:1,maxDuration:'3m'} },
  summaryTrendStats:['avg','min','med','max','p(95)','p(99)'],
  thresholds: { checks:['rate==1'], unexpected_errors:['count==0'], dropped_iterations:['count==0'] },
};
// Treat only the exact expected quota error as a valid rejection.
// http_req_failed counts every 409 as an HTTP error; unexpected_errors separates business from system failure.
http.setResponseCallback(http.expectedStatuses(201));
export default function () {
  const customer = `${run}-${exec.vu.idInTest.toString(16).padStart(12,'0')}`;
  const r = http.post(`${base}/api/v1/orders`, JSON.stringify({customerId:customer,flashSaleId:sale,quantity:1}), {
    headers:{'Content-Type':'application/json','Idempotency-Key':`perf-${customer}`},tags:{name:'POST order'},timeout:'120s'
  });
  let body; try {body=r.json();} catch (_) {body={};}
  const ok = r.status===201 && Boolean(body && body.id);
  const quota = r.status===409 && body && body.code==='FLASH_SALE_INSUFFICIENT_QUANTITY';
  accepted.add(ok?1:0); rejected.add(quota?1:0); unexpected.add(ok||quota?0:1);
  check(r, {'created or expected quota rejection':()=>Boolean(ok||quota)});
}
