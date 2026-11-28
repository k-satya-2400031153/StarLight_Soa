/* =====================================================
   BACKEND INTEGRATION POINTS
   =====================================================
   Uses VITE_API_BASE_URL when deployed to cloud (Vercel/Nginx)
   and defaults to local API Gateway (http://localhost:8765).
   ===================================================== */

export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? 'http://localhost:8765';

// ===== API ENDPOINTS =====
export const ENDPOINTS = {
  // Auth Service
  AUTH_LOGIN:      '/api/auth/login',
  AUTH_REGISTER:   '/api/auth/register',

  // Room Service
  ROOMS_LIST:      '/api/rooms',
  ROOMS_SEARCH:    '/api/rooms/search',
  ROOMS_BY_ID:     '/api/rooms',

  // Reviews (Room Service + Booking Service stay verification)
  REVIEWS_BY_ROOM: '/api/reviews/room',
  REVIEWS_CREATE:  '/api/reviews',
  REVIEWS_DELETE:  '/api/reviews',

  // Booking Service
  BOOKINGS_PROMOS: '/api/bookings/promos',
  BOOKINGS_CREATE: '/api/bookings',
  BOOKINGS_USER:   '/api/bookings/user',
  BOOKINGS_UPDATE: '/api/bookings',
  BOOKINGS_CANCEL: '/api/bookings',

  // Admin RBAC Routes (Gateway -> Microservices)
  ADMIN_USERS:     '/api/admin/users',
  ADMIN_BOOKINGS:  '/api/admin/bookings',
  ADMIN_ROOMS:     '/api/admin/rooms',
  ADMIN_STATUS:    '/api/admin/system-status',
};

export const getAuthToken = () => localStorage.getItem('starlight_token');

export const getAuthHeaders = () => ({
  'Content-Type': 'application/json',
  'Authorization': `Bearer ${getAuthToken()}`,
});

export const getPublicHeaders = () => ({
  'Content-Type': 'application/json',
});
