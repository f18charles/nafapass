import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError, approvePayout, listPayouts } from '../../api/client';
import type { Payout } from '../../api/types';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { DataTable } from '../../components/DataTable';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDate } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { newIdempotencyKey } from '../../lib/storage';

const statusWords: Record<string, string> = {
  pending_approval: 'Pending approval',
  approved: 'Approved',
  paid: 'Paid',
  cancelled: 'Cancelled',
};

export function AdminPayoutsPage() {
  const queryClient = useQueryClient();
  const payouts = useQuery({ queryKey: ['admin-payouts'], queryFn: () => listPayouts() });
  const [selected, setSelected] = useState<Payout | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  async function approve() {
    if (!selected?.id) return;
    setBusy(true);
    setError(null);
    try {
      await approvePayout(selected.id, newIdempotencyKey());
      setMessage('Payout approved.');
      setSelected(null);
      await queryClient.invalidateQueries({ queryKey: ['admin-payouts'] });
    } catch (err) {
      setSelected(null);
      setError(err instanceof ApiError ? err.message : 'Could not approve the payout.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Payouts</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}
      {payouts.isLoading ? <Loading label="Loading payouts…" /> : null}
      {payouts.isError ? (
        <ErrorState
          title="Could not load payouts"
          message={payouts.error instanceof Error ? payouts.error.message : 'Try again.'}
          onRetry={() => void payouts.refetch()}
        />
      ) : null}
      {payouts.isSuccess ? (
        <DataTable
          rows={payouts.data}
          rowKey={(payout) => payout.id || ''}
          empty={<Empty title="No payouts yet" />}
          columns={[
            { header: 'Event', cell: (payout) => payout.event_id || '—' },
            {
              header: 'Gross',
              cell: (payout) => formatMoney(payout.gross_cents ?? 0, payout.currency_code || 'KES'),
            },
            {
              header: 'Net payout',
              cell: (payout) => formatMoney(payout.net_cents ?? 0, payout.currency_code || 'KES'),
            },
            {
              header: 'Status',
              cell: (payout) => (
                <span className="font-bold">
                  {statusWords[payout.status || ''] || payout.status}
                </span>
              ),
            },
            { header: 'Created', cell: (payout) => formatDate(payout.created_at) },
            {
              header: 'Action',
              cell: (payout) =>
                payout.status === 'pending_approval' ? (
                  <Button onClick={() => setSelected(payout)}>Approve payout</Button>
                ) : (
                  <span className="text-ink-muted">No action</span>
                ),
            },
          ]}
        />
      ) : null}
      <ConfirmDialog
        open={Boolean(selected)}
        title="Approve this payout?"
        effect={`This queues a payout of ${formatMoney(
          selected?.net_cents ?? 0,
          selected?.currency_code || 'KES',
        )} to the organiser.`}
        confirmLabel="Approve payout"
        loading={busy}
        onConfirm={() => void approve()}
        onCancel={() => setSelected(null)}
      />
    </div>
  );
}
