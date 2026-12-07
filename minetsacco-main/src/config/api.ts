/**
 * API Configuration
 * This file manages the backend API URL for different environments
 */

import axios from 'axios';
import { Capacitor } from '@capacitor/core';
import { getPlatformAdapter } from '@/utils/capacitorAxiosAdapter';
import { isMemberPortalPath } from '@/config/portal';

// Backend URL resolution
//  - Native app (APK): VITE_NATIVE_BACKEND_URL (can be overridden in-app via setBackendUrl)
//  - Web/PWA over HTTPS: same origin ("/api" is reverse-proxied to the backend). An http:// URL
//    can never be called from an https:// page (mixed content), so it is ignored there.
//  - Web over plain http / local dev: VITE_API_URL, falling back to the legacy intranet server
const LEGACY_SERVER_URL = 'http://10.39.60.15:9090';

const cleanUrl = (u?: string): string =>
  (u || '').trim().replace(/\/+$/, '').replace(/\/api$/, '');

const NATIVE_BACKEND_URL = cleanUrl(import.meta.env.VITE_NATIVE_BACKEND_URL as string | undefined);
const CONFIGURED_API_URL = cleanUrl(import.meta.env.VITE_API_URL as string | undefined);

const isLocalHost = (host: string): boolean =>
  host === 'localhost' || host === '127.0.0.1' || host === '::1';

export const getBackendUrl = (): string => {
  if (Capacitor.isNativePlatform()) {
    const stored = localStorage.getItem('backendUrl');
    return cleanUrl(stored || NATIVE_BACKEND_URL || CONFIGURED_API_URL) || LEGACY_SERVER_URL;
  }

  const { hostname, protocol, origin } = window.location;

  // Local development
  if (isLocalHost(hostname)) {
    return CONFIGURED_API_URL || 'http://localhost:9090';
  }

  // Deployed over HTTPS: the API is reverse-proxied on the same origin. Never call another host
  // (an old/insecure/unresolvable URL baked into a build would otherwise break every request).
  if (protocol === 'https:') {
    return origin;
  }

  // Deployed over plain http (intranet)
  return CONFIGURED_API_URL || LEGACY_SERVER_URL;
};

export const setBackendUrl = (url: string): void => {
  localStorage.setItem('backendUrl', url);
  api.defaults.baseURL = `${url}/api`;
};

export const getApiBaseUrl = (): string => {
  return `${getBackendUrl()}/api`;
};

// Create a dynamically evaluated string export
export const API_BASE_URL = getApiBaseUrl();

const api = axios.create({
  baseURL: getApiBaseUrl(),
  headers: {
    'Content-Type': 'application/json',
  },
  timeout: 30000,
  // On Android use CapacitorHttp to bypass WebView CORS; elsewhere use default
  adapter: getPlatformAdapter(),
});

const readSessionToken = (key: string): string | null => {
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    return typeof parsed?.token === 'string' && parsed.token ? parsed.token : null;
  } catch (_) {
    return null;
  }
};

/**
 * Pick the bearer token for the current portal.
 * Staff and member logins can coexist in one browser (e.g. a staff user testing the member
 * portal); using the wrong one makes every member API call fail with 400/403. So:
 *  - /member/* routes  -> member session first
 *  - everything else   -> staff session first
 */
export const getAuthToken = (): string | null => {
  const isMemberContext = isMemberPortalPath();

  if (isMemberContext) {
    return readSessionToken('member_session') || localStorage.getItem('token') || readSessionToken('session');
  }

  return readSessionToken('session') || readSessionToken('member_session') || localStorage.getItem('token');
};

// Update the axios instance baseURL dynamically in case the module loaded
// before Capacitor/window was fully ready
api.defaults.baseURL = getApiBaseUrl();

/** Seconds since 1970 when this JWT stops working, or null if it cannot be read. */
const tokenExpiry = (token: string): number | null => {
  try {
    const payload = JSON.parse(atob(token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
    return typeof payload.exp === 'number' ? payload.exp : null;
  } catch (_) {
    return null;
  }
};

/**
 * Logins last 12 hours (set on the server). When the token for this portal has run out, clear it
 * and send the person to the right login page, even if the tab was left open and idle.
 */
export const logoutIfExpired = (): boolean => {
  const token = getAuthToken();
  if (!token) return false;
  const exp = tokenExpiry(token);
  if (exp === null || Date.now() < exp * 1000) return false;
  const path = window.location.pathname;
  if (path === '/login' || path === '/member/login') return false;
  const member = isMemberPortalPath(path);
  localStorage.removeItem(member ? 'member_session' : 'session');
  localStorage.removeItem('token');
  window.location.href = member ? '/member/login?expired=1' : '/login?expired=1';
  return true;
};

if (typeof window !== 'undefined') {
  setInterval(logoutIfExpired, 60_000);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) logoutIfExpired(); });
}

api.interceptors.request.use((config) => {
  if (logoutIfExpired()) {
    return Promise.reject(new axios.Cancel('Session expired'));
  }
  const token = getAuthToken();
  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

// Track if we're already redirecting to prevent multiple redirects
let isRedirecting = false;

// Response interceptor to handle session expiry
api.interceptors.response.use(
  (response) => {
    return response;
  },
  (error) => {
    
    // Check if error is 401 (Unauthorized) - 403 can be permission issue, not session expiry
    if (error.response && error.response.status === 401) {
      // Only redirect if user was actually logged in (has a token) and we're not already redirecting
      const hasToken = getAuthToken();
      
      if (hasToken && !isRedirecting) {
        // Get current path to determine portal type
        const currentPath = window.location.pathname;
        
        // Don't redirect if already on login page
        if (currentPath === '/login' || currentPath === '/member/login') {
          return Promise.reject(error);
        }
        
        const isMemberPortal = isMemberPortalPath(currentPath);
        // Every page outside the member portal is a staff page
        const isStaffPortal = !isMemberPortal;

        // Only redirect on truly protected routes, and only for session expiry
        // Check if the error message indicates session expiry (not just authorization failure)
        const isSessionExpiry = error.response.data?.message?.toLowerCase().includes('token') ||
                               error.response.data?.message?.toLowerCase().includes('session') ||
                               error.response.data?.message?.toLowerCase().includes('expired') ||
                               error.response.data?.message?.toLowerCase().includes('invalid token');
        
        if ((isMemberPortal || isStaffPortal) && isSessionExpiry) {
          isRedirecting = true;
          
          // Clear the appropriate session key
          const sessionKey = isMemberPortal ? 'member_session' : 'session';
          localStorage.removeItem(sessionKey);
          localStorage.removeItem('token'); // Legacy cleanup

          // Redirect to appropriate login page
          if (isMemberPortal) {
            window.location.href = '/member/login';
          } else if (isStaffPortal) {
            window.location.href = '/login';
          }
          
          // Reset flag after redirect
          setTimeout(() => {
            isRedirecting = false;
          }, 1000);
          
          // Log the session expiry
          console.warn('Session expired. Redirecting to login page.');
        }
      }
    }
    
    return Promise.reject(error);
  }
);

export default api;

export const getApiUrl = (endpoint: string): string => {
  return `${getApiBaseUrl()}${endpoint}`;
};

export const API_ENDPOINTS = {
  LOGIN: '/auth/login',
  LOGOUT: '/auth/logout',
  REFRESH_TOKEN: '/auth/refresh-token',
  MEMBER_DASHBOARD: '/member/dashboard',
  MEMBER_PROFILE: '/member/profile',
  MEMBER_LOANS: '/member/loans',
  MEMBER_ACCOUNTS: '/member/accounts',
  MEMBER_TRANSACTIONS: '/member/transactions',
  REQUEST_LOAN_REPAYMENT: '/member/request-loan-repayment',
  LOAN_REPAYMENT_REQUESTS: '/member/loan-repayment-requests',
  LOAN_REPAYMENT_REJECTION_DETAILS: '/member/loan-repayment-requests/{requestId}/rejection-details',
  LOAN_REPAYMENT_RESUBMIT: '/member/loan-repayment-requests/{requestId}/resubmit',
  NOTIFICATIONS: '/member/notifications',
  NOTIFICATIONS_UNREAD: '/member/notifications/unread',
  NOTIFICATIONS_UNREAD_COUNT: '/member/notifications/unread-count',
};