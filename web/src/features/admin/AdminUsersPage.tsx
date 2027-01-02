import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { searchAdminDirectory } from '../../api/client';
import { DataTable } from '../../components/DataTable';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { formatDate } from '../../lib/dates';

export function AdminUsersPage() {
  const [search, setSearch] = useState('');
  const [applied, setApplied] = useState('');
  const directory = useQuery({
    queryKey: ['admin-directory', applied],
    queryFn: () => searchAdminDirectory(applied || undefined),
  });

  return (
    <div className="space-y-5">
      <PageTitle>Users and events</PageTitle>
      <form
        role="search"
        className="space-y-3"
        onSubmit={(event) => {
          event.preventDefault();
          setApplied(search.trim());
        }}
      >
        <TextField
          label="Search users and events"
          type="search"
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          placeholder="Name, email, event or venue"
        />
      </form>
      {directory.isLoading ? <Loading label="Loading directory…" /> : null}
      {directory.isError ? (
        <ErrorState
          title="Could not load directory"
          message={directory.error instanceof Error ? directory.error.message : 'Try again.'}
          onRetry={() => void directory.refetch()}
        />
      ) : null}
      {directory.isSuccess ? (
        <>
          <Section title="Users">
            <DataTable
              rows={directory.data.users}
              rowKey={(user) => user.user_id}
              empty={<Empty title="No users found" body="Try a different search." />}
              columns={[
                {
                  header: 'User',
                  cell: (user) => (
                    <div>
                      <p className="font-bold">{user.name}</p>
                      <p className="text-sm text-ink-muted">{user.email}</p>
                    </div>
                  ),
                },
                { header: 'Role', cell: (user) => user.role },
                {
                  header: 'Organisation',
                  cell: (user) => user.org_name || '—',
                },
                {
                  header: 'Admin',
                  cell: (user) => (user.is_admin ? 'Yes' : 'No'),
                },
              ]}
            />
          </Section>

          <Section title="Events">
            <DataTable
              rows={directory.data.events}
              rowKey={(event) => event.id || ''}
              empty={<Empty title="No events found" body="Try a different search." />}
              columns={[
                {
                  header: 'Event',
                  cell: (event) => (
                    <div>
                      <p className="font-bold">{event.name || 'Untitled event'}</p>
                      <p className="text-sm text-ink-muted">{event.venue_name}</p>
                    </div>
                  ),
                },
                { header: 'Status', cell: (event) => event.status },
                {
                  header: 'Starts',
                  cell: (event) => (event.starts_at ? formatDate(event.starts_at) : '—'),
                },
                {
                  header: 'View',
                  cell: (event) =>
                    event.status === 'published' ? (
                      <Link to={`/events/${event.id}`} className="font-bold">
                        View event
                      </Link>
                    ) : (
                      <span className="text-ink-muted">Not public</span>
                    ),
                },
              ]}
            />
          </Section>
        </>
      ) : null}
    </div>
  );
}
