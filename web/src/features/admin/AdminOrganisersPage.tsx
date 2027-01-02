import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError, adminDecideOrganiser, adminListOrganisers } from '../../api/client';
import type { Organisation } from '../../api/types';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDate } from '../../lib/dates';

type Decision = 'approve' | 'reject';

export function AdminOrganisersPage() {
  const queryClient = useQueryClient();
  const organisations = useQuery({
    queryKey: ['admin-organisers'],
    queryFn: () => adminListOrganisers('pending'),
  });
  const [pending, setPending] = useState<{ org: Organisation; decision: Decision } | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  async function decide() {
    if (!pending || !pending.org.org_id) return;
    if (pending.decision === 'reject' && !reason.trim()) return;
    setBusy(true);
    setError(null);
    try {
      if (pending.decision === 'reject') {
        await adminDecideOrganiser(pending.org.org_id, 'reject', reason.trim());
      } else {
        await adminDecideOrganiser(pending.org.org_id, 'approve');
      }
      setMessage(
        pending.decision === 'approve'
          ? `${pending.org.name} approved.`
          : `${pending.org.name} rejected.`,
      );
      setPending(null);
      setReason('');
      await queryClient.invalidateQueries({ queryKey: ['admin-organisers'] });
    } catch (err) {
      setPending(null);
      setError(err instanceof ApiError ? err.message : 'Could not record the decision.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Organiser approvals</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}
      {organisations.isLoading ? <Loading label="Loading organisers…" /> : null}
      {organisations.isError ? (
        <ErrorState
          title="Could not load organisers"
          message={organisations.error instanceof Error ? organisations.error.message : 'Try again.'}
          onRetry={() => void organisations.refetch()}
        />
      ) : null}
      {organisations.isSuccess && organisations.data.length === 0 ? (
        <Empty title="No pending organisers" body="New organiser applications appear here." />
      ) : null}
      {organisations.isSuccess && organisations.data.length > 0 ? (
        <ul className="space-y-3">
          {organisations.data.map((org) => (
            <li key={org.org_id} className="rounded-xl border border-line bg-white p-4">
              <p className="font-display text-xl font-bold">{org.name}</p>
              <p className="text-sm text-ink-muted">
                Applied {org.created_at ? formatDate(org.created_at) : 'recently'}
              </p>
              <div className="mt-3 flex flex-wrap gap-2">
                <Button
                  onClick={() => {
                    setReason('');
                    setPending({ org, decision: 'approve' });
                  }}
                >
                  Approve
                </Button>
                <Button
                  variant="danger"
                  onClick={() => {
                    setReason('');
                    setPending({ org, decision: 'reject' });
                  }}
                >
                  Reject
                </Button>
              </div>
            </li>
          ))}
        </ul>
      ) : null}
      <ConfirmDialog
        open={Boolean(pending)}
        title={pending?.decision === 'approve' ? 'Approve this organiser?' : 'Reject this organiser?'}
        effect={
          pending?.decision === 'approve'
            ? `${pending?.org.name || 'This organiser'} can publish events once deposits are cleared.`
            : `${pending?.org.name || 'This organiser'} cannot publish events.`
        }
        confirmLabel={pending?.decision === 'approve' ? 'Approve' : 'Reject'}
        danger={pending?.decision === 'reject'}
        loading={busy}
        confirmDisabled={pending?.decision === 'reject' && !reason.trim()}
        onConfirm={() => void decide()}
        onCancel={() => {
          setPending(null);
          setReason('');
        }}
      >
        {pending?.decision === 'reject' ? (
          <TextField
            label="Reason for rejection"
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            help="The organiser sees this reason."
          />
        ) : null}
      </ConfirmDialog>
    </div>
  );
}
