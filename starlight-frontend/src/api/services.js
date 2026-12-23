/* =====================================================
   SERVICE LAYER — Starlight Stays & Resorts
   =====================================================
   Connects to Spring Boot microservices via API Gateway
   with graceful mock fallback for offline preview.
   ===================================================== */

import { API_BASE_URL, ENDPOINTS, getAuthHeaders, getPublicHeaders } from './config';
import { mockRooms, mockBookings } from './mockData';

const delay = (ms) => new Promise(resolve => setTimeout(resolve, ms));

const tryFetchOrFallback = async (fetchFn, fallbackFn) => {
  try {
    return await fetchFn();
  } catch (err) {
    if (err.isApiError) throw err;
    console.warn('Backend unavailable, using mock data:', err.message);
    return await fallbackFn();
  }
};

const apiError = (message) => {
  const err = new Error(message);
  err.isApiError = true;
  return err;
};

/* =====================================================
   AUTH SERVICE
   ===================================================== */
export const authService = {
  login: async (username, password) => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.AUTH_LOGIN}`, {
          method: 'POST',
          headers: getPublicHeaders(),
          body: JSON.stringify({ username, password }),
        });
        const data = await response.json();
        if (!response.ok || data.status === 'error') {
          throw apiError(data.message || 'Invalid credentials');
        }
        return data;
      },
      async () => {
        await delay(800);
        if (username === 'deepak' && password === 'pass123') {
          return {
            token: 'eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.mock-jwt-token-for-deepak',
            username: 'deepak',
            email: 'deepak@klu.ac.in',
            role: 'USER',
          };
        }
        throw new Error('Invalid username or password');
      }
    );
  },

  register: async (userData) => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.AUTH_REGISTER}`, {
          method: 'POST',
          headers: getPublicHeaders(),
          body: JSON.stringify({ ...userData, role: 'USER' }),
        });
        const data = await response.json();
        if (!response.ok || data.status === 'error') {
          throw apiError(data.message || 'Registration failed');
        }
        return data;
      },
      async () => {
        await delay(800);
        if (userData.username === 'deepak') {
          throw new Error('Username already exists');
        }
        return {
          code: 200,
          status: 'Registration Successful',
          username: userData.username,
        };
      }
    );
  },
};

/* =====================================================
   ROOM SERVICE
   ===================================================== */
export const roomService = {
  getAll: async () => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.ROOMS_LIST}`, {
          headers: getPublicHeaders(),
        });
        if (!response.ok) throw new Error('Failed to fetch rooms');
        return response.json();
      },
      async () => {
        await delay(600);
        return [...mockRooms];
      }
    );
  },

  search: async (filters) => {
    return tryFetchOrFallback(
      async () => {
        const params = new URLSearchParams();
        if (filters.location) params.append('location', filters.location);
        if (filters.type) params.append('type', filters.type);
        if (filters.minPrice) params.append('minPrice', filters.minPrice);
        if (filters.maxPrice && filters.maxPrice < 100000) params.append('maxPrice', filters.maxPrice);
        if (filters.guests) params.append('guests', filters.guests);

        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.ROOMS_SEARCH}?${params.toString()}`, {
          headers: getPublicHeaders(),
        });
        if (!response.ok) throw new Error('Search failed');
        return response.json();
      },
      async () => {
        await delay(700);
        let results = [...mockRooms];
        if (filters.location) {
          results = results.filter(r =>
            r.location.toLowerCase().includes(filters.location.toLowerCase())
          );
        }
        if (filters.type) {
          results = results.filter(r => r.type === filters.type);
        }
        if (filters.minPrice) {
          results = results.filter(r => r.pricePerNight >= filters.minPrice);
        }
        if (filters.maxPrice && filters.maxPrice < 100000) {
          results = results.filter(r => r.pricePerNight <= filters.maxPrice);
        }
        if (filters.guests) {
          results = results.filter(r => r.maxGuests >= filters.guests);
        }
        return results;
      }
    );
  },

  getById: async (id) => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.ROOMS_BY_ID}/${id}`, {
          headers: getPublicHeaders(),
        });
        if (!response.ok) throw new Error('Room not found');
        return response.json();
      },
      async () => {
        await delay(400);
        const room = mockRooms.find(r => r.id === id);
        if (!room) throw new Error('Room not found');
        return { ...room };
      }
    );
  },
};

/* =====================================================
   REVIEW SERVICE (ROOM-SERVICE + BOOKING-SERVICE)
   ===================================================== */
export const reviewService = {
  getByRoom: async (roomId) => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.REVIEWS_BY_ROOM}/${roomId}`, {
          headers: getPublicHeaders(),
        });
        if (!response.ok) throw new Error('Failed to fetch reviews');
        return response.json();
      },
      async () => []
    );
  },

  create: async (reviewData) => {
    const response = await fetch(`${API_BASE_URL}${ENDPOINTS.REVIEWS_CREATE}`, {
      method: 'POST',
      headers: getAuthHeaders(),
      body: JSON.stringify(reviewData),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw apiError(data.message || 'Unable to submit review');
    }
    return data;
  },

  remove: async (reviewId) => {
    const response = await fetch(`${API_BASE_URL}${ENDPOINTS.REVIEWS_DELETE}/${reviewId}`, {
      method: 'DELETE',
      headers: getAuthHeaders(),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw apiError(data.message || 'Unable to delete review');
    }
    return data;
  },
};

/* =====================================================
   BOOKING SERVICE
   ===================================================== */
export const bookingService = {
  getPromos: async () => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.BOOKINGS_PROMOS}`, {
          headers: getPublicHeaders(),
        });
        if (!response.ok) throw new Error('Failed to load promos');
        return response.json();
      },
      async () => [
        { code: 'EARLY30', discountPercent: 30, label: 'Early Bird Special — 30% Off' },
        { code: 'STARLIGHT15', discountPercent: 15, label: 'Starlight Privilege — 15% Off' },
        { code: 'VIP10', discountPercent: 10, label: 'Member Instant Perk — 10% Off' },
      ]
    );
  },

  create: async (bookingData, idempotencyKey = null) => {
    const idemKey = idempotencyKey || (typeof crypto !== 'undefined' && crypto.randomUUID
      ? `bk-${crypto.randomUUID()}`
      : `bk-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`);
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.BOOKINGS_CREATE}`, {
          method: 'POST',
          headers: {
            ...getAuthHeaders(),
            'Idempotency-Key': idemKey,
          },
          body: JSON.stringify(bookingData),
        });
        const data = await response.json().catch(() => ({}));
        if (!response.ok) {
          throw apiError(data.message || 'Booking failed');
        }
        return data;
      },
      async () => {
        await delay(1200);
        const room = mockRooms.find(r => r.id === bookingData.roomId);
        return {
          id: `BK-2026-${String(Math.floor(Math.random() * 900) + 100)}`,
          ...bookingData,
          roomName: room?.name || 'Unknown Room',
          status: 'CONFIRMED',
          createdAt: new Date().toISOString(),
        };
      }
    );
  },

  getByUser: async () => {
    return tryFetchOrFallback(
      async () => {
        const user = JSON.parse(localStorage.getItem('starlight_user'));
        if (!user || !user.username) throw new Error('User not found');
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.BOOKINGS_USER}/${user.username}`, {
          headers: getAuthHeaders(),
        });
        if (!response.ok) throw new Error('Failed to fetch bookings');
        return response.json();
      },
      async () => {
        await delay(600);
        return [...mockBookings];
      }
    );
  },

  cancel: async (bookingId) => {
    return tryFetchOrFallback(
      async () => {
        const response = await fetch(`${API_BASE_URL}${ENDPOINTS.BOOKINGS_CANCEL}/${bookingId}`, {
          method: 'DELETE',
          headers: getAuthHeaders(),
        });
        const data = await response.json();
        if (!response.ok || data.status === 'error') {
          throw apiError(data.message || 'Cancellation failed');
        }
        return data;
      },
      async () => {
        await delay(800);
        return {
          id: bookingId,
          status: 'CANCELLED',
          message: 'Booking cancelled successfully',
        };
      }
    );
  },
};

/* =====================================================
   ADMIN SERVICE (RBAC: ADMIN role required)
   ===================================================== */
export const adminService = {
  getUsers: async () => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_USERS}`, { headers: getAuthHeaders() });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to fetch users');
    return data;
  },
  getBookings: async () => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_BOOKINGS}`, { headers: getAuthHeaders() });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to fetch bookings');
    return data;
  },
  getSystemStatus: async () => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_STATUS}`, { headers: getAuthHeaders() });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to fetch status');
    return data;
  },
  createRoom: async (room) => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_ROOMS}`, {
      method: 'POST',
      headers: getAuthHeaders(),
      body: JSON.stringify(room),
    });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to create room');
    return data;
  },
  updateRoom: async (id, room) => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_ROOMS}/${id}`, {
      method: 'PUT',
      headers: getAuthHeaders(),
      body: JSON.stringify(room),
    });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to update room');
    return data;
  },
  deleteRoom: async (id) => {
    const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_ROOMS}/${id}`, {
      method: 'DELETE',
      headers: getAuthHeaders(),
    });
    const data = await res.json();
    if (!res.ok) throw apiError(data.message || 'Failed to delete room');
    return data;
  },
  getDemandAnalytics: async () => {
    try {
      const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ADMIN_DEMAND}`, { headers: getAuthHeaders() });
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  },
};

/* =====================================================
   POLYGLOT ML SERVICE (FastAPI + ONNX CPU via Gateway)
   ===================================================== */
export const mlService = {
  predictPricing: async (payload) => {
    try {
      const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ML_PRICING}`, {
        method: 'POST',
        headers: getPublicHeaders(),
        body: JSON.stringify(payload),
      });
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  },
  predictCancellationRisk: async (payload) => {
    try {
      const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ML_CANCEL_RISK}`, {
        method: 'POST',
        headers: getAuthHeaders(),
        body: JSON.stringify(payload),
      });
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  },
  analyzeReview: async (title, comment) => {
    try {
      const res = await fetch(`${API_BASE_URL}${ENDPOINTS.ML_ANALYZE_REV}`, {
        method: 'POST',
        headers: getAuthHeaders(),
        body: JSON.stringify({ title, comment }),
      });
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  },
};
