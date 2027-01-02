import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { AdminOrganisersPage } from './AdminOrganisersPage';
import { AdminOverviewPage } from './AdminOverviewPage';
import { AdminPayoutsPage } from './AdminPayoutsPage';
import { AdminRefundsPage } from './AdminRefundsPage';
import { AdminUsersPage } from './AdminUsersPage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    adminListOrganisers: vi.fn(),
    adminDecideOrganiser: vi.fn(),
    adminListRefunds: vi.fn(),
    adminRetryRefund: vi.fn(),
    listPayouts: vi.fn(),
    approvePayout: vi.fn(),
    getAdminOverview: vi.fn(),
    searchAdminDirectory: vi.fn(),
  };
});

function renderAdmin(ui: ReactNode, path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/admin" element={ui} />
          <Route path="/admin/users" element={ui} />
          <Route path="/admin/organisers" element={ui} />
          <Route path="/admin/refunds" element={ui} />
          <Route path="/admin/payouts" element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('admin queues', () => {
  beforeEach(() => vi.resetAllMocks());

  it('approves a pending organiser after confirmation', async () => {
    vi.mocked(client.adminListOrganisers).mockResolvedValue([
      { org_id: 'org-1', name: 'Nairobi Events', status: 'pending' },
    ]);
    vi.mocked(client.adminDecideOrganiser).mockResolvedValue(undefined);
    renderAdmin(<AdminOrganisersPage />, '/admin/organisers');
    fireEvent.click(await screen.findByRole('button', { name: 'Approve' }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    const dialog = screen.getByRole('dialog');
    const confirm = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Approve',
    )!;
    fireEvent.click(confirm);
    await waitFor(() =>
      expect(client.adminDecideOrganiser).toHaveBeenCalledWith('org-1', 'approve'),
    );
  });

  it('retries a failed refund', async () => {
    vi.mocked(client.adminListRefunds).mockResolvedValue([
      {
        id: 'refund-1',
        order_id: 'order-1',
        status: 'failed',
        amount_cents: 100000,
        created_at: '2027-01-01T10:00:00Z',
      },
    ]);
    vi.mocked(client.adminRetryRefund).mockResolvedValue({
      id: 'refund-1',
      order_id: 'order-1',
      status: 'pending',
      amount_cents: 100000,
      created_at: '2027-01-01T10:00:00Z',
    });
    renderAdmin(<AdminRefundsPage />, '/admin/refunds');
    fireEvent.click((await screen.findAllByRole('button', { name: 'Retry refund' }))[0]);
    const dialog = await screen.findByRole('dialog');
    const confirm = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Retry refund',
    )!;
    fireEvent.click(confirm);
    await waitFor(() => expect(client.adminRetryRefund).toHaveBeenCalled());
  });

  it('requires a reason to reject an organiser', async () => {
    vi.mocked(client.adminListOrganisers).mockResolvedValue([
      { org_id: 'org-1', name: 'Nairobi Events', status: 'pending' },
    ]);
    vi.mocked(client.adminDecideOrganiser).mockResolvedValue(undefined);
    renderAdmin(<AdminOrganisersPage />, '/admin/organisers');
    fireEvent.click(await screen.findByRole('button', { name: 'Reject' }));
    const dialog = await screen.findByRole('dialog');
    const confirm = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Reject',
    )!;
    expect(confirm).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Reason for rejection'), {
      target: { value: 'Missing documents' },
    });
    expect(confirm).toBeEnabled();
    fireEvent.click(confirm);
    await waitFor(() =>
      expect(client.adminDecideOrganiser).toHaveBeenCalledWith(
        'org-1',
        'reject',
        'Missing documents',
      ),
    );
  });

  it('shows admin overview totals and action links', async () => {
    vi.mocked(client.getAdminOverview).mockResolvedValue({
      organisers_pending: 2,
      refunds_failed: 1,
      payouts_pending: 3,
      users: 5,
      events: 4,
      actions: [
        {
          id: 'organisers',
          title: '2 organisers awaiting approval',
          to: '/admin/organisers',
          cta: 'Review approvals',
        },
      ],
    });
    renderAdmin(<AdminOverviewPage />, '/admin');
    expect(await screen.findByText('2 organisers awaiting approval')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Review approvals' })).toHaveAttribute(
      'href',
      '/admin/organisers',
    );
    expect(screen.getByText('Pending payouts')).toBeInTheDocument();
  });

  it('searches users and events in admin directory', async () => {
    vi.mocked(client.searchAdminDirectory).mockResolvedValue({
      users: [
        {
          user_id: 'user-1',
          name: 'Wanjiku Kamau',
          email: 'buyer@nafapass.test',
          role: 'customer',
          is_admin: false,
        },
      ],
      events: [
        {
          id: 'event-1',
          name: 'Nairobi Live',
          venue_name: 'Main Hall',
          status: 'published',
          starts_at: '2027-02-01T18:00:00Z',
        },
      ],
    });
    renderAdmin(<AdminUsersPage />, '/admin/users');
    expect((await screen.findAllByText('Wanjiku Kamau')).length).toBeGreaterThan(0);
    expect(screen.getAllByText('Nairobi Live').length).toBeGreaterThan(0);
    fireEvent.change(screen.getByLabelText('Search users and events'), {
      target: { value: 'Nairobi' },
    });
    fireEvent.submit(screen.getByRole('search'));
    await waitFor(() => expect(client.searchAdminDirectory).toHaveBeenCalledWith('Nairobi'));
  });

  it('approves a pending payout', async () => {
    vi.mocked(client.listPayouts).mockResolvedValue([
      {
        id: 'payout-1',
        event_id: 'event-1',
        org_id: 'org-1',
        gross_cents: 500000,
        refunds_cents: 0,
        fee_cents: 50000,
        deposit_cents: 200000,
        net_cents: 650000,
        currency_code: 'KES',
        status: 'pending_approval',
        created_at: '2027-01-01T10:00:00Z',
      },
    ]);
    vi.mocked(client.approvePayout).mockResolvedValue({
      id: 'payout-1',
      event_id: 'event-1',
      org_id: 'org-1',
      gross_cents: 500000,
      refunds_cents: 0,
      fee_cents: 50000,
      deposit_cents: 200000,
      net_cents: 650000,
      currency_code: 'KES',
      status: 'approved',
      created_at: '2027-01-01T10:00:00Z',
    });
    renderAdmin(<AdminPayoutsPage />, '/admin/payouts');
    fireEvent.click((await screen.findAllByRole('button', { name: 'Approve payout' }))[0]);
    const dialog = await screen.findByRole('dialog');
    const confirm = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Approve payout',
    )!;
    fireEvent.click(confirm);
    await waitFor(() => expect(client.approvePayout).toHaveBeenCalled());
  });
});
