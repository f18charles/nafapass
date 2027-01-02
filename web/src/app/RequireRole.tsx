import type { ReactNode } from 'react';
import { Link, Navigate, useLocation } from 'react-router';
import { getRoleHome, useSessionRole, useSessionToken, type AppRole } from '../api/auth';
import { PageTitle } from '../components/States';

export function RequireRole({ roles, children }: { roles: AppRole[]; children: ReactNode }) {
  const token = useSessionToken();
  const role = useSessionRole();
  const location = useLocation();

  if (!token || !role) {
    const returnTo = `${location.pathname}${location.search}`;
    return <Navigate to="/sign-in" replace state={{ returnTo }} />;
  }

  if (!roles.includes(role)) {
    return (
      <div className="space-y-4">
        <PageTitle>No access</PageTitle>
        <div className="rounded-card border border-line bg-surface p-6">
          <h2 className="font-display text-xl font-bold text-ink">
            You do not have access to this page
          </h2>
          <p className="mt-2 text-base text-ink-muted">
            Your account role cannot open this screen.
          </p>
          <Link to={getRoleHome(role)} className="mt-4 inline-block font-bold">
            Go to my home
          </Link>
        </div>
      </div>
    );
  }

  return <>{children}</>;
}
