import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8765';
const ADMIN_USER = __ENV.ADMIN_USER || 'admin';
const ADMIN_PASS = __ENV.ADMIN_PASS || 'admin123';
const GUEST_USER = __ENV.GUEST_USER || 'satya';
const GUEST_PASS = __ENV.GUEST_PASS || 'pass123';

const bookingsSucceeded = new Counter('flash_sale_201_created');
const bookingsConflict = new Counter('flash_sale_409_conflict');
const bookingsRateLimited = new Counter('flash_sale_429_ratelimited');

export const options = {
  scenarios: {
    flash_sale_burst: {
      executor: 'per-vu-iterations',
      vus: 100,
      iterations: 1,
      maxDuration: '30s',
    },
  },
  thresholds: {
    flash_sale_201_created: ['count==1'],
  },
};

export function setup() {
  const adminLogin = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ username: ADMIN_USER, password: ADMIN_PASS }),
    { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': '10.99.0.1' } }
  );
  const adminToken = adminLogin.json('token');

  const userLogin = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ username: GUEST_USER, password: GUEST_PASS }),
    { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': '10.99.0.2' } }
  );
  const userToken = userLogin.json('token');

  // Create a flash-sale room with strictly 1 unit available
  const created = http.post(
    `${BASE_URL}/api/admin/rooms`,
    JSON.stringify({
      name: `k6 Flash Sale Suite ${Date.now()}`,
      type: 'SUITE',
      location: 'Goa',
      description: '12306-style flash-sale zero-overselling verification room',
      pricePerNight: 35000,
      maxGuests: 2,
      amenities: 'Pool,WiFi',
      image: '/images/room-suite.jpg',
      available: true,
      totalRooms: 1,
      roomsLeft: 1,
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${adminToken}`,
        'X-Forwarded-For': '10.99.0.1',
      },
    }
  );
  return {
    adminToken,
    userToken,
    roomId: created.json('id'),
  };
}

export default function (data) {
  const idemKey = `k6-flash-${data.roomId}-vu-${__VU}`;
  const res = http.post(
    `${BASE_URL}/api/bookings`,
    JSON.stringify({
      username: GUEST_USER,
      roomId: data.roomId,
      promoCode: 'VIP10',
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.userToken}`,
        'Idempotency-Key': idemKey,
        // Give each simulated user a distinct IP so rate limiting doesn't mask optimistic locking
        'X-Forwarded-For': `10.50.0.${__VU}`,
      },
    }
  );

  if (res.status === 201 || res.status === 200) bookingsSucceeded.add(1);
  else if (res.status === 409) bookingsConflict.add(1);
  else if (res.status === 429) bookingsRateLimited.add(1);

  check(res, {
    'status is 201 or 409 (zero 500s)': (r) => r.status === 201 || r.status === 200 || r.status === 409,
  });
}

export function teardown(data) {
  const roomRes = http.get(`${BASE_URL}/api/rooms/${data.roomId}`, {
    headers: { 'X-Forwarded-For': '10.99.0.1' },
  });
  const roomsLeft = roomRes.json('roomsLeft');
  console.log(`[Flash Sale Audit] Room ${data.roomId} final roomsLeft=${roomsLeft} (expected 0)`);

  // Clean up test room
  http.del(`${BASE_URL}/api/admin/rooms/${data.roomId}`, null, {
    headers: { Authorization: `Bearer ${data.adminToken}`, 'X-Forwarded-For': '10.99.0.1' },
  });
}
