import { Link } from 'react-router';
import { PageTitle } from '../../components/States';

export function NotFoundPage() {
  return (
    <div className="space-y-4">
      <PageTitle>Not found</PageTitle>
      <div className="rounded-card border border-line bg-surface p-6">
        <h2 className="font-display text-xl font-bold text-ink">
          This page does not exist
        </h2>
        <p className="mt-2 text-base text-ink-muted">
          Check the address, or go back to the events list.
        </p>
        <Link to="/" className="mt-4 inline-block font-bold">
          Browse events
        </Link>
      </div>
    </div>
  );
}
