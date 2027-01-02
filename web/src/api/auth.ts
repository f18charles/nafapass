import { useSyncExternalStore } from 'react';
import { readSession, removeSession, writeSession } from '../lib/storage';

const SESSION_KEY = 'session-token';
const GUEST_KEY = 'guest-token';

const listeners = new Set<() => void>();

function emit() {
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function getSessionToken(): string | null {
  return readSession<string>(SESSION_KEY);
}

export function setSessionToken(token: string): void {
  writeSession(SESSION_KEY, token);
  emit();
}

export function clearSessionToken(): void {
  removeSession(SESSION_KEY);
  emit();
}

export function getGuestToken(): string | null {
  return readSession<string>(GUEST_KEY);
}

export function setGuestToken(token: string): void {
  writeSession(GUEST_KEY, token);
  emit();
}

export function clearGuestToken(): void {
  removeSession(GUEST_KEY);
  emit();
}

export type OrgRole = 'owner' | 'organiser' | 'staff';
export type AppRole = 'customer' | 'organiser' | 'event_manager' | 'gate' | 'admin';

interface SessionClaims {
  sub?: string;
  kind?: string;
  org_id?: string;
  role?: OrgRole;
  admin?: boolean;
  email?: string;
  phone?: string;
  exp?: number;
}

function decodeSessionClaims(token: string | null): SessionClaims | null {
  if (!token) return null;
  try {
    const payload = token.split('.')[1];
    if (!payload) return null;
    const normalized = payload.replace(/-/g, '+').replace(/_/g, '/');
    const padded = normalized + '='.repeat((4 - (normalized.length % 4)) % 4);
    const decoded = JSON.parse(atob(padded)) as SessionClaims;
    return typeof decoded === 'object' && decoded !== null ? decoded : null;
  } catch {
    return null;
  }
}

export function getSessionOrgId(): string | null {
  const claims = decodeSessionClaims(getSessionToken());
  return typeof claims?.org_id === 'string' ? claims.org_id : null;
}

export function getSessionUserId(): string | null {
  const claims = decodeSessionClaims(getSessionToken());
  return typeof claims?.sub === 'string' ? claims.sub : null;
}

export function getSessionEmail(): string | null {
  const claims = decodeSessionClaims(getSessionToken());
  return typeof claims?.email === 'string' ? claims.email : null;
}

export function getSessionRole(): AppRole | null {
  const token = getSessionToken();
  if (!token) return null;
  const claims = decodeSessionClaims(token);
  if (!claims) return null;
  if (claims.admin === true) return 'admin';
  switch (claims.role) {
    case 'owner':
      return 'organiser';
    case 'organiser':
      return 'event_manager';
    case 'staff':
      return 'gate';
    default:
      return 'customer';
  }
}

export function getRoleHome(role: AppRole | null): string {
  switch (role) {
    case 'organiser':
    case 'event_manager':
      return '/organise';
    case 'gate':
      return '/gate';
    case 'admin':
      return '/admin';
    case 'customer':
      return '/account/orders';
    default:
      return '/';
  }
}

export function useSessionToken(): string | null {
  return useSyncExternalStore(subscribe, getSessionToken, () => null);
}

export function useGuestToken(): string | null {
  return useSyncExternalStore(subscribe, getGuestToken, () => null);
}

export function useSessionRole(): AppRole | null {
  return useSyncExternalStore(
    subscribe,
    () => getSessionRole(),
    () => null,
  );
}
