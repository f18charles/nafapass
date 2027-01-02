import type { ReactNode } from 'react';
import { Link, NavLink, useNavigate } from 'react-router';
import { clearSessionToken, getRoleHome, useSessionRole, useSessionToken } from '../api/auth';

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

function roleLinks(role: ReturnType<typeof useSessionRole>) {
  switch (role) {
    case 'organiser':
    case 'event_manager':
      return [{ to: '/organise', label: 'Organise' }];
    case 'gate':
      return [{ to: '/gate', label: 'Gate' }];
    case 'admin':
      return [{ to: '/admin', label: 'Admin' }];
    case 'customer':
      return [
        { to: '/', label: 'Events', end: true },
        { to: '/find-ticket', label: 'Find my ticket' },
        { to: '/account/orders', label: 'My orders' },
      ];
    default:
      return [
        { to: '/', label: 'Events', end: true },
        { to: '/find-ticket', label: 'Find my ticket' },
      ];
  }
}

export function PublicLayout({ children }: { children: ReactNode }) {
  const session = useSessionToken();
  const role = useSessionRole();
  const navigate = useNavigate();
  return (
    <div className="min-h-screen bg-canvas text-ink">
      <header className="border-b-4 border-ink bg-surface no-print">
        <div className="mx-auto flex max-w-3xl flex-wrap items-center justify-between gap-2 px-4 py-3">
          <Link to="/" className="font-display text-2xl font-extrabold text-ink no-underline">
            NafaPass
          </Link>
          <nav aria-label="Main" className="flex flex-wrap items-center gap-1">
            {roleLinks(role).map((link) => (
              <NavItem key={link.to} to={link.to} end={link.end ?? false}>
                {link.label}
              </NavItem>
            ))}
            {session ? (
              <>
                <NavItem to="/account">Profile</NavItem>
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
              </>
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
  const role = useSessionRole();
  const navigate = useNavigate();
  return (
    <div className="min-h-screen bg-canvas text-ink">
      <header className="border-b-4 border-ink bg-surface no-print">
        <div className="mx-auto flex max-w-3xl items-center justify-between gap-2 px-4 py-3">
          <div className="flex items-center gap-3">
            {backTo ? (
              <Link to={backTo} className="min-h-11 inline-flex items-center font-bold no-underline">
                {backLabel}
              </Link>
            ) : null}
            <Link to={getRoleHome(role)} className="font-display text-xl font-extrabold text-ink no-underline">
              {title}
            </Link>
          </div>
          <div className="flex items-center gap-2">
            <Link to="/account" className="text-sm font-bold no-underline">
              Profile
            </Link>
            <Link to={getRoleHome(role)} className="text-sm font-bold no-underline">
              Home
            </Link>
            <button
              type="button"
              onClick={() => {
                clearSessionToken();
                navigate('/sign-in', { replace: true });
              }}
              className="min-h-11 px-2 text-sm font-bold text-ink"
            >
              Sign out
            </button>
          </div>
        </div>
      </header>
      <main className="mx-auto max-w-3xl px-4 py-5">{children}</main>
    </div>
  );
}
