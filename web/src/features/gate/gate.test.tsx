import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';

import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { GateScanPage } from './GateScanPage';

vi.mock('@zxing/browser', () => ({
  BrowserQRCodeReader: class {
    decodeFromVideoDevice() {
      return Promise.resolve({ stop: vi.fn() });
    }
  },
}));

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    checkInTicket: vi.fn(),
    getGateDashboard: vi.fn(),
    listGateEvents: vi.fn(),
  };
});

const event = {
  event_id: 'event-1',
  name: 'Nairobi Live',
  venue_name: 'Main Hall',
  starts_at: '2027-02-01T18:00:00Z',
  status: 'published' as const,
};

function renderGate() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/gate/event-1']}>
        <Routes>
          <Route path="/gate/:eventId" element={<GateScanPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('gate scan', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(client.listGateEvents).mockResolvedValue([event]);
    vi.mocked(client.getGateDashboard).mockResolvedValue({
      admitted_count: 3,
      denied_count: 0,
    });
  });

  async function scanWithCode(code: string) {
    fireEvent.change(await screen.findByLabelText('Ticket code'), { target: { value: code } });
    fireEvent.click(screen.getByRole('button', { name: 'Check ticket' }));
  }

  it('shows admitted then resets to scan next', async () => {
    vi.mocked(client.checkInTicket).mockResolvedValue({ status: 'admitted' });
    renderGate();
    await scanWithCode('ABCDEFGH2345');
    await waitFor(() => expect(client.checkInTicket).toHaveBeenCalledTimes(1));
    expect(await screen.findByText('Admitted')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Scan next ticket' }));
    expect(await screen.findByLabelText('Ticket code')).toBeInTheDocument();
  });

  it('shows already used, not valid, and void as words', async () => {
    vi.mocked(client.checkInTicket).mockResolvedValueOnce({
      status: 'already_used',
      scanned_at: '2027-02-01T18:10:00Z',
    });
    renderGate();
    await scanWithCode('ABCDEFGH2345');
    expect(await screen.findByText('Already used')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Scan next ticket' }));
    vi.mocked(client.checkInTicket).mockResolvedValueOnce({ status: 'invalid' });
    await scanWithCode('NOTACODE');
    expect(await screen.findByText('Not valid')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Scan next ticket' }));
    vi.mocked(client.checkInTicket).mockResolvedValueOnce({ status: 'void' });
    await scanWithCode('VOIDCODE');
    expect(await screen.findByText('Not valid')).toBeInTheDocument();
  });

  it('shows could not check and never admitted on a failed request', async () => {
    vi.mocked(client.checkInTicket).mockRejectedValue(
      new client.ApiError(0, 'network_error', 'offline'),
    );
    renderGate();
    await scanWithCode('ABCDEFGH2345');
    expect(await screen.findByText('Could not check')).toBeInTheDocument();
    expect(screen.queryByText('Admitted')).not.toBeInTheDocument();
  });

  it('reuses the idempotency key when retrying the same code after could not check', async () => {
    vi.mocked(client.checkInTicket)
      .mockRejectedValueOnce(new client.ApiError(0, 'network_error', 'offline'))
      .mockResolvedValueOnce({ status: 'admitted' });
    renderGate();
    await scanWithCode('ABCDEFGH2345');
    expect(await screen.findByText('Could not check')).toBeInTheDocument();
    const [, firstKey] = vi.mocked(client.checkInTicket).mock.calls[0];

    fireEvent.click(screen.getByRole('button', { name: 'Scan next ticket' }));
    await scanWithCode(' abcd efgh 2345 ');
    await waitFor(() => expect(client.checkInTicket).toHaveBeenCalledTimes(2));
    const [, secondKey] = vi.mocked(client.checkInTicket).mock.calls[1];
    expect(secondKey).toBe(firstKey);
    expect(await screen.findByText('Admitted')).toBeInTheDocument();
  });
});
