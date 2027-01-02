import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError, getOrganisationSettings, updateOrganisationSettings } from '../../api/client';
import { getSessionOrgId } from '../../api/auth';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';

export function SettingsPage() {
  const orgId = getSessionOrgId();
  const queryClient = useQueryClient();
  const settings = useQuery({
    queryKey: ['org-settings', orgId],
    queryFn: () => getOrganisationSettings(orgId!),
    enabled: Boolean(orgId),
  });
  const [nameDraft, setNameDraft] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const name = nameDraft ?? settings.data?.name ?? '';

  async function save() {
    if (!orgId) return;
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await updateOrganisationSettings(orgId, { name: name.trim() });
      setNameDraft(null);
      setMessage('Organisation details saved.');
      await queryClient.invalidateQueries({ queryKey: ['org-settings', orgId] });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not save organisation details.');
    } finally {
      setBusy(false);
    }
  }

  if (!orgId) {
    return (
      <div className="space-y-4">
        <PageTitle>Settings</PageTitle>
        <Empty title="No organisation" body="Your session has no organisation selected." />
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>Organisation settings</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-card border-2 border-success bg-surface p-4 font-bold text-success">
          {message}
        </p>
      ) : null}
      {settings.isLoading ? <Loading label="Loading settings…" /> : null}
      {settings.isError ? (
        <ErrorState
          title="Could not load settings"
          message={settings.error instanceof Error ? settings.error.message : 'Try again.'}
          onRetry={() => void settings.refetch()}
        />
      ) : null}
      {settings.isSuccess ? (
        <div className="space-y-4">
          <dl className="space-y-2 rounded-card border border-line bg-surface p-4">
            <div>
              <dt className="text-sm font-bold text-ink-muted">Organisation ID</dt>
              <dd className="font-mono text-sm">{settings.data.org_id}</dd>
            </div>
            <div>
              <dt className="text-sm font-bold text-ink-muted">Status</dt>
              <dd className="text-base font-bold">{settings.data.status}</dd>
            </div>
          </dl>
          <form
            className="space-y-4"
            onSubmit={(event) => {
              event.preventDefault();
              void save();
            }}
          >
            <TextField
              label="Organisation name"
              value={name}
              onChange={(event) => setNameDraft(event.target.value)}
            />
            <Button type="submit" fullWidth loading={busy}>
              Save changes
            </Button>
          </form>
        </div>
      ) : null}
    </div>
  );
}
