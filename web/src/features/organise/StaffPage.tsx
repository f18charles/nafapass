import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError, assignStaff, listEventStaff, removeStaff } from '../../api/client';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { isUuid } from '../../lib/validation';

export function StaffPage() {
  const { id = '' } = useParams();
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [toRemove, setToRemove] = useState<string | null>(null);
  const staff = useQuery({
    queryKey: ['event-staff', id],
    queryFn: () => listEventStaff(id),
    enabled: Boolean(id),
  });
  const { register, handleSubmit, reset, formState: { errors } } = useForm<{ userId: string }>({
    defaultValues: { userId: '' },
  });

  async function add(values: { userId: string }) {
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await assignStaff(id, values.userId.trim());
      reset();
      setMessage('Staff member assigned.');
      await queryClient.invalidateQueries({ queryKey: ['event-staff', id] });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not assign staff.');
    } finally {
      setBusy(false);
    }
  }

  async function removeSelected() {
    if (!toRemove) return;
    setBusy(true);
    setError(null);
    try {
      await removeStaff(id, toRemove);
      setToRemove(null);
      setMessage('Staff member removed.');
      await queryClient.invalidateQueries({ queryKey: ['event-staff', id] });
    } catch (err) {
      setToRemove(null);
      setError(err instanceof ApiError ? err.message : 'Could not remove staff.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Gate staff</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}

      <Section title="Assign staff">
        <form
          className="space-y-3"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(add)(event);
          }}
        >
          <TextField
            label="Staff user ID"
            placeholder="00000000-0000-4000-8000-000000000000"
            error={errors.userId?.message}
            help="The user must be a verified active member of your organisation."
            {...register('userId', {
              required: 'Enter a user ID',
              validate: (value) => isUuid(value) || 'Enter a valid user ID',
            })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Assign staff
          </Button>
        </form>
      </Section>

      <Section title="Assigned staff">
        {staff.isLoading ? <Loading label="Loading staff…" /> : null}
        {staff.isError ? (
          <ErrorState
            title="Could not load staff"
            message={staff.error instanceof Error ? staff.error.message : 'Try again.'}
            onRetry={() => void staff.refetch()}
          />
        ) : null}
        {staff.isSuccess && staff.data.length === 0 ? (
          <Empty title="No staff assigned" body="Assigned gate staff appear here." />
        ) : null}
        {staff.isSuccess && staff.data.length > 0 ? (
          <ul className="space-y-2">
            {staff.data.map((member) => (
              <li
                key={member.user_id}
                className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-line bg-white p-3"
              >
                <span className="font-mono text-sm">{member.user_id}</span>
                <Button variant="secondary" onClick={() => setToRemove(member.user_id)}>
                  Remove
                </Button>
              </li>
            ))}
          </ul>
        ) : null}
      </Section>

      <p className="text-sm text-ink-muted">
        <Link to={`/organise/events/${id}`}>Back to event dashboard</Link>
      </p>

      <ConfirmDialog
        open={Boolean(toRemove)}
        title="Remove gate staff?"
        effect="This person can no longer scan tickets for this event."
        confirmLabel="Remove"
        danger
        loading={busy}
        onConfirm={() => void removeSelected()}
        onCancel={() => setToRemove(null)}
      />
    </div>
  );
}
