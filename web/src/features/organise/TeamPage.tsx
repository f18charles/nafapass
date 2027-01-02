import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { ApiError, addOrgMember, listOrgMembers, removeOrgMember } from '../../api/client';
import { getSessionOrgId } from '../../api/auth';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { isUuid } from '../../lib/validation';

const roleWords: Record<string, string> = {
  owner: 'Owner',
  organiser: 'Event manager',
  organiser_org: 'Event manager',
  staff: 'Gate staff',
};

export function TeamPage() {
  const orgId = getSessionOrgId();
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [toRemove, setToRemove] = useState<{ user_id: string; name: string } | null>(null);
  const members = useQuery({
    queryKey: ['org-members', orgId],
    queryFn: () => listOrgMembers(orgId!),
    enabled: Boolean(orgId),
  });
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<{ userId: string }>({ defaultValues: { userId: '' } });

  async function add(values: { userId: string }) {
    if (!orgId) return;
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await addOrgMember(orgId, values.userId.trim(), 'organiser');
      reset();
      setMessage('Event manager added.');
      await queryClient.invalidateQueries({ queryKey: ['org-members', orgId] });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not add the manager.');
    } finally {
      setBusy(false);
    }
  }

  async function removeSelected() {
    if (!orgId || !toRemove) return;
    setBusy(true);
    setError(null);
    try {
      await removeOrgMember(orgId, toRemove.user_id);
      setToRemove(null);
      setMessage('Member removed.');
      await queryClient.invalidateQueries({ queryKey: ['org-members', orgId] });
    } catch (err) {
      setToRemove(null);
      setError(err instanceof ApiError ? err.message : 'Could not remove the member.');
    } finally {
      setBusy(false);
    }
  }

  if (!orgId) {
    return (
      <div className="space-y-4">
        <PageTitle>Team</PageTitle>
        <Empty title="No organisation" body="Your session has no organisation selected." />
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>Team</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-card border-2 border-success bg-surface p-4 font-bold text-success">
          {message}
        </p>
      ) : null}

      <Section title="Event managers">
        <form
          className="space-y-3"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(add)(event);
          }}
        >
          <TextField
            label="User ID"
            placeholder="00000000-0000-4000-8000-000000000000"
            help="The user must already have a NafaPass account."
            error={errors.userId?.message}
            {...register('userId', {
              required: 'Enter a user ID',
              validate: (value) => isUuid(value) || 'Enter a valid user ID',
            })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Add event manager
          </Button>
        </form>
      </Section>

      <Section title="Members and their events">
        {members.isLoading ? <Loading label="Loading team…" /> : null}
        {members.isError ? (
          <ErrorState
            title="Could not load team"
            message={members.error instanceof Error ? members.error.message : 'Try again.'}
            onRetry={() => void members.refetch()}
          />
        ) : null}
        {members.isSuccess && members.data.length === 0 ? (
          <Empty title="No team members" body="Event managers appear here." />
        ) : null}
        {members.isSuccess && members.data.length > 0 ? (
          <ul className="space-y-2">
            {members.data.map((member) => (
              <li key={member.user_id} className="rounded-card border border-line bg-surface p-3">
                <div className="flex flex-wrap items-start justify-between gap-3">
                  <div>
                    <p className="font-bold">{member.name}</p>
                    <p className="text-sm text-ink-muted">{member.email}</p>
                    <p className="text-sm text-ink-muted">
                      Role: {roleWords[member.role] || member.role}
                    </p>
                    <p className="mt-1 text-sm">
                      Events:{' '}
                      {member.events.length === 0
                        ? 'None assigned'
                        : member.events.map((event) => event.name).join(', ')}
                    </p>
                  </div>
                  {member.role !== 'owner' ? (
                    <Button
                      variant="secondary"
                      onClick={() => setToRemove({ user_id: member.user_id, name: member.name })}
                    >
                      Remove
                    </Button>
                  ) : null}
                </div>
              </li>
            ))}
          </ul>
        ) : null}
      </Section>

      <ConfirmDialog
        open={Boolean(toRemove)}
        title="Remove team member?"
        effect={`${toRemove?.name || 'This member'} loses access to this organisation.`}
        confirmLabel="Remove"
        danger
        loading={busy}
        onConfirm={() => void removeSelected()}
        onCancel={() => setToRemove(null)}
      />
    </div>
  );
}
