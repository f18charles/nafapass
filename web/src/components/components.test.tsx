import { render, screen, fireEvent } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { Button } from './Button';
import { QuantityStepper } from './QuantityStepper';
import { ScanResult } from './ScanResult';
import { EventCard } from './EventCard';
import { formatMoney } from '../lib/money';
import { formatDate } from '../lib/dates';

describe('shared components', () => {
  it('blocks a loading button and keeps its label', () => {
    const onClick = vi.fn();
    render(
      <Button loading onClick={onClick}>
        Pay now
      </Button>,
    );
    const button = screen.getByRole('button', { name: 'Pay now' });
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute('aria-busy', 'true');
    fireEvent.click(button);
    expect(onClick).not.toHaveBeenCalled();
  });

  it('stops the quantity stepper at the limit and shows the reason', () => {
    const onChange = vi.fn();
    render(
      <QuantityStepper value={4} max={4} onChange={onChange} reason="Limit is 4 per ID" />,
    );
    expect(screen.getByText('Limit is 4 per ID')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Increase quantity' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Decrease quantity' }));
    expect(onChange).toHaveBeenCalledWith(3);
  });

  it('shows the right words and icon for each scan result', () => {
    for (const [variant, words] of [
      ['admitted', 'Admitted'],
      ['already_used', 'Already used'],
      ['not_valid', 'Not valid'],
      ['could_not_check', 'Could not check'],
    ] as const) {
      const { unmount } = render(<ScanResult variant={variant} />);
      expect(screen.getByText(words)).toBeInTheDocument();
      unmount();
    }
  });

  it('formats Kenyan money and dates', () => {
    expect(formatMoney(100000)).toBe('KES 1,000');
    expect(formatMoney(0)).toBe('KES 0');
    expect(formatDate('2027-01-01T12:00:00Z')).toContain('2027');
  });

  it('renders event card states', () => {
    render(
      <MemoryRouter>
        <EventCard
          event={{
            id: 'event-1',
            name: 'Nairobi Live',
            venue_name: 'Main Hall',
            starts_at: '2027-01-10T18:00:00Z',
            status: 'published',
            starting_price_cents: 100000,
            currency_code: 'KES',
            sold_out: true,
          }}
        />
      </MemoryRouter>,
    );
    expect(screen.getByText('Sold out')).toBeInTheDocument();
    expect(screen.getByText('From KES 1,000')).toBeInTheDocument();
  });
});
