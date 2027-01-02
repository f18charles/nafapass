import type { ReactNode } from 'react';
import { Link, NavLink, useNavigate } from 'react-router';
import { clearSessionToken, useSessionToken } from '../api/auth';

function NavItem({ to, children, end = false }: { to: string; children: ReactNode; end?: boolean }) {
  return (
    <NavLink
      to={to}
      end={end}
      className={({ isActive }) =>
        `inline-flex min-h-11 items-center px-2 text-sm font-bold no-underline ${
          isActive ? 'text-lead' : 'text-ink'
        }`
      }
    >
      {children}
    </NavLink>
  );
}

export function PublicLayout({ children }: { children: ReactNode }) {
  const session = useSessionToken();
  const navigate = useNavigate();
  return (
    <div className="min-h-screen bg-canvas text-ink">
      <header className="border-b-4 border-ink bg-white no-print">
        <div className="mx-auto flex max-w-3xl flex-wrap items-center justify-between gap-2 px-4 py-3">
          <Link to="/" className="font-display text-2xl font-extrabold text-ink no-underline">
            NafaPass
          </Link>
          <nav aria-label="Main" className="flex flex-wrap items-center gap-1">
            <NavItem to="/" end>
              Events
            </NavItem>
            <NavItem to="/account/orders">Orders</NavItem>
            <NavItem to="/organise">Organise</NavItem>
            <NavItem to="/gate">Gate</NavItem>
            <NavItem to="/admin/organisers">Admin</NavItem>
            {session ? (
              <button
                type="button"
                onClick={() => {
                  clearSessionToken();
                  navigate('/');
                }}
                className="min-h-11 px-2 text-sm font-bold text-ink"
              >
                Sign out
              </button>
            ) : (
              <NavItem to="/sign-in">Sign in</NavItem>
            )}
          </nav>
        </div>
      </header>
      <main className="mx-auto max-w-3xl px-4 py-5">{children}</main>
    </div>
  );
}

export function RoleLayout({
  title,
  children,
  backTo,
  backLabel = 'Back',
}: {
  title: string;
  children: ReactNode;
  backTo?: string;
  backLabel?: string;
}) {
  return (
    <div className="min-h-screen bg-canvas text-ink">
      <header className="border-b-4 border-ink bg-white no-print">
        <div className="mx-auto flex max-w-3xl items-center justify-between gap-2 px-4 py-3">
          <div className="flex items-center gap-3">
            {backTo ? (
              <Link to={backTo} className="min-h-11 inline-flex items-center font-bold no-underline">
                {backLabel}
              </Link>
            ) : null}
            <Link to="/" className="font-display text-xl font-extrabold text-ink no-underline">
              {title}
            </Link>
          </div>
          <Link to="/" className="text-sm font-bold no-underline">
            Home
          </Link>
        </div>
      </header>
      <main className="mx-auto max-w-3xl px-4 py-5">{children}</main>
    </div>
  );
}
