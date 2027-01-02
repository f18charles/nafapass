import { describe, expect, it, beforeEach } from 'vitest';
import { MockHttpError, mockRequest, resetMocks } from './mocks';

function tokenClaims(token: string) {
  const payload = token.split('.')[1];
  const normalized = payload.replace(/-/g, '+').replace(/_/g, '/');
  const padded = normalized + '='.repeat((4 - (normalized.length % 4)) % 4);
  return JSON.parse(atob(padded));
}

describe('mock API', () => {
  beforeEach(() => resetMocks());

  it('returns published events', async () => {
    const res = await mockRequest({ method: 'GET', path: '/api/v1/events/events' });
    expect(res.status).toBe(200);
    expect(res.body.items).toHaveLength(1);
    expect(res.body.items[0].status).toBe('published');
  });

  it('serves public ticket types only for published events', async () => {
    const res = await mockRequest({
      method: 'GET',
      path: '/api/v1/events/events/11111111-1111-4111-8111-111111111111/ticket-types',
    });
    expect(res.status).toBe(200);
    expect(res.body.items[0].remaining).toBe(40);
  });

  it('issues mock session tokens with role and org claims', async () => {
    const owner = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'owner@nafapass.test', password: 'secret' },
    });
    const ownerClaims = tokenClaims(owner.body.session_token);
    expect(ownerClaims.role).toBe('owner');
    expect(ownerClaims.org_id).toBe('55555555-5555-4555-8555-555555555556');

    const manager = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'manager@nafapass.test', password: 'secret' },
    });
    expect(tokenClaims(manager.body.session_token).role).toBe('organiser');

    const gate = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'gate@nafapass.test', password: 'secret' },
    });
    expect(tokenClaims(gate.body.session_token).role).toBe('staff');

    const admin = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'admin@nafapass.test', password: 'secret' },
    });
    expect(tokenClaims(admin.body.session_token).admin).toBe(true);

    const buyer = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'buyer@nafapass.test', password: 'secret' },
    });
    const buyerClaims = tokenClaims(buyer.body.session_token);
    expect(buyerClaims.role).toBeUndefined();
    expect(buyerClaims.admin).toBeUndefined();
  });

  it('keeps admin routes restricted to admin sessions', async () => {
    const owner = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'owner@nafapass.test', password: 'secret' },
    });
    await expect(
      mockRequest({
        method: 'GET',
        path: '/api/v1/identity/admin/organisers',
        token: owner.body.session_token,
      }),
    ).rejects.toMatchObject({ status: 403 } satisfies Partial<MockHttpError>);

    const admin = await mockRequest({
      method: 'POST',
      path: '/api/v1/identity/sign-in',
      body: { email: 'admin@nafapass.test', password: 'secret' },
    });
    const res = await mockRequest({
      method: 'GET',
      path: '/api/v1/identity/admin/organisers',
      token: admin.body.session_token,
    });
    expect(res.status).toBe(200);
    expect(res.body.items).toHaveLength(1);
    expect(res.body.items[0].status).toBe('pending');
  });
});
