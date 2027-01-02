import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError, adminListRefunds, adminRetryRefund } from '../../api/client';
import type { Refund } from '../../api/types';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { DataTable } from '../../components/DataTable';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { newIdempotencyKey } from '../../lib/storage';

const statusWords: Record<string, string> = {
  pending: 'Pending',
  completed: 'Completed',
  failed: 'Failed',
  needs_admin: 'Needs admin',
};

export function AdminRefundsPage() {
  const queryClient = useQueryClient();
  const refunds = useQuery({ queryKey: ['admin-refunds'], queryFn: () => adminListRefunds() });
  const [selected, setSelected] = useState<Refund | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  async function retry() {
    if (!selected?.id) return;
    setBusy(true);
    setError(null);
    try {
      await adminRetryRefund(selected.id, newIdempotencyKey());
      setMessage('Refund retry started.');
      setSelected(null);
      await queryClient.invalidateQueries({ queryKey: ['admin-refunds'] });
    } catch (err) {
      setSelected(null);
      setError(err instanceof ApiError ? err.message : 'Could not retry the refund.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Refunds</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}
      {refunds.isLoading ? <Loading label="Loading refunds…" /> : null}
      {refunds.isError ? (
        <ErrorState
          title="Could not load refunds"
          message={refunds.error instanceof Error ? refunds.error.message : 'Try again.'}
          onRetry={() => void refunds.refetch()}
        />
      ) : null}
      {refunds.isSuccess ? (
        <DataTable
          rows={refunds.data}
          rowKey={(refund) => refund.id || ''}
          empty={<Empty title="No refunds need attention" />}
          columns={[
            { header: 'Order', cell: (refund) => refund.order_id || '—' },
            {
              header: 'Status',
              cell: (refund) => (
                <span className="font-bold">{statusWords[refund.status || ''] || refund.status}</span>
              ),
            },
            {
              header: 'Amount',
              cell: (refund) => formatMoney(refund.amount_cents ?? 0),
            },
            {
              header: 'Created',
              cell: (refund) => formatDateTime(refund.created_at),
            },
            {
              header: 'Action',
              cell: (refund) =>
                refund.status === 'failed' || refund.status === 'needs_admin' ? (
                  <Button variant="secondary" onClick={() => setSelected(refund)}>
                    Retry refund
                  </Button>
                ) : (
                  <span className="text-ink-muted">No action</span>
                ),
            },
          ]}
        />
      ) : null}
      <ConfirmDialog
        open={Boolean(selected)}
        title="Retry this refund?"
        effect={`This sends a new refund request to the provider for ${formatMoney(
          selected?.amount_cents ?? 0,
        )}.`}
        confirmLabel="Retry refund"
        loading={busy}
        onConfirm={() => void retry()}
        onCancel={() => setSelected(null)}
      />
    </div>
  );
}
