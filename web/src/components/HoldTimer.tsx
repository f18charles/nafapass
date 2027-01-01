import { useEffect, useRef, useState } from 'react';
import { Icon } from './icons';

interface HoldTimerProps {
  expiresAt: string;
  onExpire?: () => void;
  paused?: boolean;
}

export function HoldTimer({ expiresAt, onExpire, paused = false }: HoldTimerProps) {
  const [remaining, setRemaining] = useState(() =>
    Math.max(0, Math.ceil((new Date(expiresAt).getTime() - Date.now()) / 1000)),
  );
  const expiredCalled = useRef(false);
  const total = 600;

  useEffect(() => {
    const tick = () => {
      const next = Math.max(0, Math.ceil((new Date(expiresAt).getTime() - Date.now()) / 1000));
      setRemaining(next);
      if (next === 0 && !paused && !expiredCalled.current) {
        expiredCalled.current = true;
        onExpire?.();
      }
    };
    const timer = window.setInterval(tick, 1000);
    return () => window.clearInterval(timer);
  }, [expiresAt, onExpire, paused]);

  useEffect(() => {
    if (remaining === 0 && !paused && !expiredCalled.current) {
      expiredCalled.current = true;
      onExpire?.();
    }
  }, [remaining, paused, onExpire]);

  const minutes = Math.floor(remaining / 60);
  const seconds = remaining % 60;
  const percent = Math.min(100, Math.round((remaining / total) * 100));

  return (
    <div
      className="rounded-lg border-2 border-ink bg-white p-3"
      role="timer"
      aria-label={`Time left to pay: ${minutes} minutes ${seconds} seconds`}
    >
      <div className="flex items-center gap-2 font-bold text-ink">
        <Icon name="clock" className="h-5 w-5" />
        <span>
          {remaining === 0
            ? 'Hold expired'
            : `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')} left`}
        </span>
      </div>
      <div className="mt-2 h-3 w-full overflow-hidden rounded bg-line">
        <div className="h-full bg-marigold" style={{ width: `${percent}%` }} />
      </div>
    </div>
  );
}
