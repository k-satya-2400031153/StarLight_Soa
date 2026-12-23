import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';

const coldTrend = new Trend('search_cold_ms', true);
const warmTrend = new Trend('search_warm_ms', true);

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8765';

export const options = {
  scenarios: {
    cold_cache: {
      executor: 'per-vu-iterations',
      vus: 1,
      iterations: 15,
      exec: 'coldSearch',
    },
    warm_cache: {
      executor: 'constant-vus',
      vus: 20,
      duration: '20s',
      startTime: '5s',
      exec: 'warmSearch',
    },
  },
  thresholds: {
    search_warm_ms: ['p(95)<120'],
    http_req_failed: ['rate<0.01'],
  },
};

export function coldSearch() {
  // Unique maxPrice parameter forces a fresh cache miss on every iteration
  const uniqueMax = 40000 + __ITER * 17;
  const res = http.get(`${BASE_URL}/api/rooms/search?location=Maldives&maxPrice=${uniqueMax}`, {
    headers: { 'X-Forwarded-For': `10.10.0.${(__ITER % 200) + 1}` },
  });
  check(res, { 'cold 200': (r) => r.status === 200 });
  coldTrend.add(res.timings.duration);
}

export function warmSearch() {
  // Shared filter key hits Redis Cache-Aside after the first request
  const res = http.get(`${BASE_URL}/api/rooms/search?location=Maldives&type=DELUXE&guests=2`, {
    headers: { 'X-Forwarded-For': `10.20.${__VU}.${(__ITER % 200) + 1}` },
  });
  check(res, { 'warm 200': (r) => r.status === 200 });
  warmTrend.add(res.timings.duration);
  sleep(0.05);
}
