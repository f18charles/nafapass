import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { getAdminOverview } from '../../api/client';
import { ErrorState, Loading, PageTitle, Section } from '../../components/States';

export function AdminOverviewPage() {
  const overview = useQuery({ queryKey: ['admin-overview'], queryFn: getAdminOverview });

  return (
    <div className="space-y-5">
      <PageTitle>Admin overview</PageTitle>
      {overview.isLoading ? <Loading label="Loading overview…" /> : null}
      {overview.isError ? (
        <ErrorState
          title="Could not load admin overview"
          message={overview.error instanceof Error ? overview.error.message : 'Try again.'}
          onRetry={() => void overview.refetch()}
        />
      ) : null}
      {overview.isSuccess ? (
        <>
          <section className="grid grid-cols-2 gap-3 sm:grid-cols-3">
            <Stat label="Pending organisers" value={overview.data.organisers_pending} />
            <Stat label="Refunds needing attention" value={overview.data.refunds_failed} />
            <Stat label="Pending payouts" value={overview.data.payouts_pending} />
            <Stat label="Users" value={overview.data.users} />
            <Stat label="Events" value={overview.data.events} />
          </section>

          <Section title="Items needing action">
            {overview.data.actions.length === 0 ? (
              <p className="text-base text-ink-muted">Nothing needs action.</p>
            ) : (
              <ul className="space-y-2">
                {overview.data.actions.map((action) => (
                  <li key={action.id} className="rounded-card border border-line bg-surface p-4">
                    <p className="font-bold">{action.title}</p>
                    <Link to={action.to} className="mt-2 inline-block font-bold">
                      {action.cta}
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </Section>

          <Section title="Admin queues">
            <ul className="space-y-2 text-base">
              <li>
                <Link to="/admin/organisers" className="font-bold">
                  Organiser approvals
                </Link>
              </li>
              <li>
                <Link to="/admin/refunds" className="font-bold">
                  Refunds
                </Link>
              </li>
              <li>
                <Link to="/admin/payouts" className="font-bold">
                  Payouts
                </Link>
              </li>
              <li>
                <Link to="/admin/users" className="font-bold">
                  Users and events
                </Link>
              </li>
            </ul>
          </Section>
        </>
      ) : null}
    </div>
  );
}

function Stat({ label, value }: { label: string; value: number }) {
  return (
    <div className="rounded-card border border-line bg-surface p-3">
      <p className="text-sm text-ink-muted">{label}</p>
      <p className="font-display text-xl font-bold">{value}</p>
    </div>
  );
}
