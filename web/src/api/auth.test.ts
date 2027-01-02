import { beforeEach, describe, expect, it } from 'vitest';
import { mockRequest, resetMocks } from './mocks';
import {
  clearSessionToken,
  getRoleHome,
  getSessionEmail,
  getSessionRole,
  getSessionUserId,
  setSessionToken,
} from './auth';

async function signInAs(email: string) {
  const res = await mockRequest({
    method: 'POST',
    path: '/api/v1/identity/sign-in',
    body: { email, password: 'secret' },
  });
  setSessionToken(res.body.session_token);
}

describe('session roles', () => {
  beforeEach(() => {
    resetMocks();
    clearSessionToken();
  });

  it('maps mock identity roles to app roles', async () => {
    await signInAs('buyer@nafapass.test');
    expect(getSessionRole()).toBe('customer');
    expect(getSessionEmail()).toBe('buyer@nafapass.test');
    expect(getSessionUserId()).toBeTruthy();

    await signInAs('owner@nafapass.test');
    expect(getSessionRole()).toBe('organiser');

    await signInAs('manager@nafapass.test');
    expect(getSessionRole()).toBe('event_manager');

    await signInAs('gate@nafapass.test');
    expect(getSessionRole()).toBe('gate');

    await signInAs('admin@nafapass.test');
    expect(getSessionRole()).toBe('admin');
  });

  it('returns null role when signed out', () => {
    clearSessionToken();
    expect(getSessionRole()).toBeNull();
  });

  it('routes each role to its home page', () => {
    expect(getRoleHome('customer')).toBe('/account/orders');
    expect(getRoleHome('organiser')).toBe('/organise');
    expect(getRoleHome('event_manager')).toBe('/organise');
    expect(getRoleHome('gate')).toBe('/gate');
    expect(getRoleHome('admin')).toBe('/admin');
    expect(getRoleHome(null)).toBe('/');
  });
});
