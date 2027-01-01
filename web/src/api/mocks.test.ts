import { describe, expect, it, beforeEach } from 'vitest';
import { mockRequest, resetMocks } from './mocks';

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
});
