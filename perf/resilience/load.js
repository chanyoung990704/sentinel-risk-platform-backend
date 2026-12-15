import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
const auth = JSON.parse(__ENV.AUTH_LIST);
export const options = {
  scenarios: { dashboard: { executor:'constant-arrival-rate', rate:Number(__ENV.RATE),
    timeUnit:'1s', duration:__ENV.SECONDS_PER_STEP+'s', preAllocatedVUs:64, gracefulStop:'12s' }},
  summaryTrendStats:['med','p(95)','p(99)']
};
export default function() {
  const r=http.get('http://127.0.0.1:'+__ENV.LAB_PORT+'/api/dashboard/summary',
    { headers:{Authorization:auth[exec.scenario.iterationInTest%auth.length]},timeout:'10s' });
  check(r, { valid: x => x.status===200 && x.json('data.latestActualQuarter')==='2025Q3' });
}
export function handleSummary(data) {
  const m=data.metrics, d=m.http_req_duration.values;
  return {stdout:[__ENV.MODE,__ENV.RATE,__ENV.SECONDS_PER_STEP,m.http_reqs.values.count,
    m.checks.values.fails,m.dropped_iterations?.values.count||0,d.med,d['p(95)'],d['p(99)']].join(',')+'\n'};
}
