import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8765';
const GUEST_USER = __ENV.GUEST_USER || 'satya';
const GUEST_PASS = __ENV.GUEST_PASS || 'pass123';
const ROOM_ID = Number(__ENV.ROOM_ID || 1);

const mlLatency = new Trend('ml_pricing_latency_ms', true);
const fallbackBookings = new Counter('checkout_base_rate_fallback');
const dynamicBookings = new Counter('checkout_ml_dynamic');

export const options = {
  scenarios: {
    ml_pricing_load: {
      executor: 'constant-vus',
      vus: 10,
      duration: '30s',
      exec: 'mlPricingCall',
    },
    resilient_checkout: {
      executor: 'constant-vus',
      vus: 4,
      duration: '30s',
      exec: 'checkoutDuringChaos',
    },
  },
  thresholds: {
    // Even if you run `docker stop starlight-ml-service` mid-test, checkout must keep succeeding via fallback!
    'http_req_failed{scenario:resilient_checkout}': ['rate<0.02'],
  },
};

export function setup() {
  const login = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ username: GUEST_USER, password: GUEST_PASS }),
    { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': '10.88.0.1' } }
  );
  return { token: login.json('token') };
}

export function mlPricingCall() {
  const res = http.post(
    `${BASE_URL}/api/ml/predict/pricing`,
    JSON.stringify({
      room_type: 'SUITE',
      base_price: 45000,
      lead_time_days: 7,
      stay_nights: 2,
      guests: 2,
      arrival_month: 12,
      is_weekend: true,
      occupancy_ratio: 0.88,
      has_promo: false,
      previous_cancellations: 0,
    }),
    { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': `10.70.0.${__VU}` } }
  );
  if (res.status === 200 || res.status === 201) {
    mlLatency.add(res.timings.duration);
  }
  sleep(0.1);
}

export function checkoutDuringChaos(data) {
  // Run `docker stop starlight-ml-service` halfway through to verify 500ms timeout + Circuit Breaker fallback
  const res = http.post(
    `${BASE_URL}/api/bookings`,
    JSON.stringify({
      username: GUEST_USER,
      roomId: ROOM_ID,
      promoCode: 'STARLIGHT15',
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.token}`,
        'Idempotency-Key': `k6-ml-chaos-${__VU}-${__ITER}-${Date.now()}`,
        'X-Forwarded-For': `10.75.0.${__VU}`,
      },
    }
  );
  const ok = check(res, { 'checkout succeeds despite ML chaos': (r) => r.status === 201 || r.status === 200 });
  if (ok) {
    const tag = res.json('pricingReasonTag');
    if (tag === 'BASE_RATE_FALLBACK') fallbackBookings.add(1);
    else dynamicBookings.add(1);
  }
  sleep(0.3);
}
