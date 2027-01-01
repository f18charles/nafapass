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

export function useSessionToken(): string | null {
  return useSyncExternalStore(subscribe, getSessionToken, () => null);
}

export function useGuestToken(): string | null {
  return useSyncExternalStore(subscribe, getGuestToken, () => null);
}
