import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { getProfile } from '../../api/client';
import { getRoleHome, useSessionRole } from '../../api/auth';
import { ErrorState, Loading, PageTitle } from '../../components/States';

const roleWords: Record<string, string> = {
  customer: 'Customer',
  owner: 'Organiser owner',
  organiser: 'Event manager',
  staff: 'Gate staff',
  admin: 'Platform admin',
};

export function ProfilePage() {
  const role = useSessionRole();
  const profile = useQuery({ queryKey: ['profile'], queryFn: getProfile });

  return (
    <div className="space-y-5">
      <PageTitle>Profile</PageTitle>
      {profile.isLoading ? <Loading label="Loading profile…" /> : null}
      {profile.isError ? (
        <ErrorState
          title="Could not load profile"
          message={profile.error instanceof Error ? profile.error.message : 'Try again.'}
          onRetry={() => void profile.refetch()}
        />
      ) : null}
      {profile.isSuccess ? (
        <dl className="space-y-3 rounded-card border border-line bg-surface p-4">
          <div>
            <dt className="text-sm font-bold text-ink-muted">Name</dt>
            <dd className="text-base">{profile.data.name}</dd>
          </div>
          <div>
            <dt className="text-sm font-bold text-ink-muted">Email</dt>
            <dd className="text-base">{profile.data.email}</dd>
          </div>
          <div>
            <dt className="text-sm font-bold text-ink-muted">Account role</dt>
            <dd className="text-base">
              {roleWords[profile.data.role] || profile.data.role}
            </dd>
          </div>
          {profile.data.org_name ? (
            <div>
              <dt className="text-sm font-bold text-ink-muted">Organisation</dt>
              <dd className="text-base">{profile.data.org_name}</dd>
            </div>
          ) : null}
          <div>
            <dt className="text-sm font-bold text-ink-muted">User ID</dt>
            <dd className="font-mono text-sm">{profile.data.user_id}</dd>
          </div>
        </dl>
      ) : null}
      <p className="text-sm text-ink-muted">
        <Link to={getRoleHome(role)}>Back to my home</Link>
      </p>
    </div>
  );
}
