import http from 'k6/http';
import { check, sleep } from 'k6';
const base = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const id = __ENV.PRODUCT_ID;
if (!id) throw new Error('PRODUCT_ID is required');
export const options = {
  vus: Number(__ENV.VUS || 100), duration: __ENV.DURATION || '60s',
  summaryTrendStats: ['avg','min','med','max','p(95)','p(99)'],
  thresholds: { http_req_failed: ['rate<0.01'], checks: ['rate>0.99'] },
};
export default function () {
  const r = http.get(`${base}/api/v1/products/${id}`, {tags:{name:'GET product'},timeout:'30s'});
  check(r, {'product response valid': x => {try {return x.status===200 && x.json('id')===id;} catch (_) {return false;}}});
  // Fixed pacing keeps the baseline and tuned workloads comparable.
  sleep(0.05);
}
