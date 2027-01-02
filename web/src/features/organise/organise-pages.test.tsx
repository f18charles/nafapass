import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { clearSessionToken, setSessionToken } from '../../api/auth';
import { mockRequest, resetMocks } from '../../api/mocks';
import { ApplyPage } from './ApplyPage';
import { BookingsPage } from './BookingsPage';
import { SettingsPage } from './SettingsPage';
import { TeamPage } from './TeamPage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    getOrganiserApplication: vi.fn(),
    createOrganisation: vi.fn(),
    getEvent: vi.fn(),
    listEventBookings: vi.fn(),
    listOrgMembers: vi.fn(),
    addOrgMember: vi.fn(),
    removeOrgMember: vi.fn(),
    getOrganisationSettings: vi.fn(),
    updateOrganisationSettings: vi.fn(),
  };
});

function renderAt(ui: ReactNode, path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/organise/apply" element={ui} />
          <Route path="/organise/events/:id/bookings" element={ui} />
          <Route path="/organise/team" element={ui} />
          <Route path="/organise/settings" element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

async function signInOwner() {
  const res = await mockRequest({
    method: 'POST',
    path: '/api/v1/identity/sign-in',
    body: { email: 'owner@nafapass.test', password: 'secret' },
  });
  setSessionToken(res.body.session_token);
}

describe('organiser pages', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    resetMocks();
    clearSessionToken();
  });

  it('applies to organise with an organisation name', async () => {
    vi.mocked(client.getOrganiserApplication).mockResolvedValue({ status: 'none' });
    vi.mocked(client.createOrganisation).mockResolvedValue({
      org_id: 'org-1',
      name: 'New Org',
      status: 'pending',
    });
    renderAt(<ApplyPage />, '/organise/apply');
    fireEvent.change(await screen.findByLabelText('Organisation name'), {
      target: { value: 'New Org' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    await waitFor(() => expect(client.createOrganisation).toHaveBeenCalledWith('New Org'));
  });

  it('searches and lists event bookings', async () => {
    vi.mocked(client.getEvent).mockResolvedValue({ id: 'event-1', name: 'Nairobi Live' } as never);
    vi.mocked(client.listEventBookings).mockResolvedValue([
      {
        order_id: 'order-1',
        event_id: 'event-1',
        buyer_name: 'Wanjiku Kamau',
        buyer_phone: '0712345678',
        status: 'paid',
        total_cents: 100000,
        currency_code: 'KES',
      },
    ]);
    renderAt(<BookingsPage />, '/organise/events/event-1/bookings');
    expect((await screen.findAllByText('Wanjiku Kamau')).length).toBeGreaterThan(0);
    fireEvent.change(screen.getByLabelText('Search bookings'), {
      target: { value: 'Wanjiku' },
    });
    fireEvent.submit(screen.getByRole('search'));
    await waitFor(() => expect(client.listEventBookings).toHaveBeenCalledWith('event-1', 'Wanjiku'));
  });

  it('lists team members and their events', async () => {
    await signInOwner();
    vi.mocked(client.listOrgMembers).mockResolvedValue([
      {
        user_id: 'manager-1',
        name: 'Amina Hassan',
        email: 'manager@nafapass.test',
        role: 'organiser',
        events: [{ id: 'event-1', name: 'Nairobi Live' }],
      },
    ]);
    renderAt(<TeamPage />, '/organise/team');
    expect((await screen.findAllByText('Amina Hassan')).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Nairobi Live/).length).toBeGreaterThan(0);
  });

  it('saves organisation settings', async () => {
    await signInOwner();
    vi.mocked(client.getOrganisationSettings).mockResolvedValue({
      org_id: 'org-1',
      name: 'Kwetu Sound Collective',
      status: 'approved',
    });
    vi.mocked(client.updateOrganisationSettings).mockResolvedValue({
      org_id: 'org-1',
      name: 'Kwetu Collective',
      status: 'approved',
    });
    renderAt(<SettingsPage />, '/organise/settings');
    const input = await screen.findByLabelText('Organisation name');
    fireEvent.change(input, { target: { value: 'Kwetu Collective' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() =>
      expect(client.updateOrganisationSettings).toHaveBeenCalledWith(
        '55555555-5555-4555-8555-555555555556',
        { name: 'Kwetu Collective' },
      ),
    );
  });
});
