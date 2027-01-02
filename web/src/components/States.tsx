import type { ReactNode } from 'react';
import { Link } from 'react-router';
import { Button } from './Button';

export function Loading({ label = 'Loading…' }: { label?: string }) {
  return (
    <div role="status" className="flex items-center gap-3 p-6 text-base text-ink-muted">
      <span
        aria-hidden="true"
        className="h-5 w-5 animate-spin rounded-full border-2 border-lead border-t-transparent"
      />
      <span>{label}</span>
    </div>
  );
}

export function Empty({
  title,
  body,
  action,
}: {
  title: string;
  body?: string;
  action?: { label: string; to: string };
}) {
  return (
    <div className="rounded-card border border-line bg-surface p-6">
      <h2 className="font-display text-xl font-bold text-ink">{title}</h2>
      {body ? <p className="mt-2 text-base text-ink-muted">{body}</p> : null}
      {action ? (
        <Link to={action.to} className="mt-4 inline-block font-bold text-lead">
          {action.label}
        </Link>
      ) : null}
    </div>
  );
}

export function ErrorState({
  title = 'Something went wrong',
  message,
  onRetry,
}: {
  title?: string;
  message: string;
  onRetry?: () => void;
}) {
  return (
    <div role="alert" className="rounded-card border-2 border-danger bg-surface p-5">
      <h2 className="font-display text-xl font-bold text-danger">{title}</h2>
      <p className="mt-2 text-base text-ink">{message}</p>
      {onRetry ? (
        <Button variant="secondary" onClick={onRetry} className="mt-4">
          Try again
        </Button>
      ) : null}
    </div>
  );
}

export function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="space-y-3">
      <h2 className="font-display text-xl font-bold text-ink">{title}</h2>
      {children}
    </section>
  );
}

export function PageTitle({ children }: { children: ReactNode }) {
  return (
    <h1 className="font-display text-3xl font-extrabold text-ink">{children}</h1>
  );
}