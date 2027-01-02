import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link } from 'react-router';
import { ApiError, createOrganisation, getOrganiserApplication } from '../../api/client';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';

const statusWords: Record<string, string> = {
  pending: 'Pending review',
  approved: 'Approved',
  rejected: 'Rejected',
};

export function ApplyPage() {
  const queryClient = useQueryClient();
  const application = useQuery({
    queryKey: ['organiser-application'],
    queryFn: getOrganiserApplication,
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<{ name: string }>({ defaultValues: { name: '' } });

  async function apply(values: { name: string }) {
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await createOrganisation(values.name.trim());
      reset();
      setMessage('Application submitted. An admin will review it.');
      await queryClient.invalidateQueries({ queryKey: ['organiser-application'] });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not submit the application.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Apply to organise</PageTitle>
      {application.isLoading ? <Loading label="Loading application…" /> : null}
      {application.isError ? (
        <ErrorState
          title="Could not load application"
          message={application.error instanceof Error ? application.error.message : 'Try again.'}
          onRetry={() => void application.refetch()}
        />
      ) : null}
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-card border-2 border-success bg-surface p-4 font-bold text-success">
          {message}
        </p>
      ) : null}

      {application.isSuccess ? (
        <>
          {application.data.status !== 'none' && application.data.org ? (
            <section className="space-y-2 rounded-card border border-line bg-surface p-4">
              <h2 className="font-display text-xl font-bold">{application.data.org.name}</h2>
              <p className="text-base">
                Status: <strong>{statusWords[application.data.status] || application.data.status}</strong>
              </p>
              {application.data.status === 'approved' ? (
                <Link to="/organise" className="inline-block font-bold">
                  Go to your events
                </Link>
              ) : application.data.status === 'pending' ? (
                <p className="text-sm text-ink-muted">
                  You can create and prepare events after an admin approves the organisation.
                </p>
              ) : (
                <p className="text-sm text-ink-muted">
                  The application was rejected. Update the name and apply again below.
                </p>
              )}
            </section>
          ) : null}

          {application.data.status === 'none' || application.data.status === 'rejected' ? (
            <form
              className="space-y-4"
              onSubmit={(event) => {
                event.preventDefault();
                void handleSubmit(apply)(event);
              }}
            >
              <TextField
                label="Organisation name"
                error={errors.name?.message}
                {...register('name', { required: 'Enter an organisation name' })}
              />
              <Button type="submit" fullWidth loading={busy}>
                Apply
              </Button>
            </form>
          ) : null}
        </>
      ) : null}

      {application.isSuccess && application.data.status === 'none' ? (
        <Empty
          title="No application yet"
          body="Tell us the organisation name to request organiser access."
        />
      ) : null}

      <p className="text-sm text-ink-muted">
        <Link to="/">Back to events</Link>
      </p>
    </div>
  );
}
