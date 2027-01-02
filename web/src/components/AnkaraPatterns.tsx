import React from 'react';

/**
 * Soko Royal — Kitenge Lotus & Beaded Vine
 * Hand-drawn royal purple ground filled with layered orange petal rosettes,
 * veined green leaves, swirling cream vines, and beaded rings.
 * Zero gradients, zero safari clichés.
 */

const KitengeSokoDefs: React.FC<{ patternId: string; scale?: number }> = ({
  patternId,
  scale = 1,
}) => (
  <pattern
    id={patternId}
    width={240}
    height={160}
    patternUnits="userSpaceOnUse"
    patternTransform={`scale(${scale})`}
  >
    {/* Deep Royal Purple base */}
    <rect width={240} height={160} fill="var(--color-lead)" />

    {/* Layered plum-shadow botanical swirls */}
    <circle cx="48" cy="40" r="44" fill="var(--color-pattern-plum)" />
    <circle cx="196" cy="122" r="46" fill="var(--color-pattern-plum)" />

    {/* Stippled warm ivory batik dots */}
    <g fill="var(--color-canvas)" opacity="0.65">
      <circle cx="14" cy="16" r="1.4" />
      <circle cx="25" cy="24" r="1.1" />
      <circle cx="116" cy="22" r="1.4" />
      <circle cx="128" cy="14" r="1.1" />
      <circle cx="182" cy="18" r="1.4" />
      <circle cx="196" cy="26" r="1.1" />
      <circle cx="28" cy="138" r="1.5" />
      <circle cx="40" cy="146" r="1.1" />
      <circle cx="148" cy="140" r="1.4" />
      <circle cx="160" cy="148" r="1.1" />
    </g>

    {/* Flowing Kitenge Cream & Orange Vine */}
    <path
      d="M-8 122 C44 82 92 78 136 106 C178 134 212 108 248 80"
      fill="none"
      stroke="var(--color-canvas)"
      strokeWidth="2.4"
    />
    <path
      d="M-8 42 C36 68 88 64 134 36 C174 12 216 28 248 56"
      fill="none"
      stroke="var(--color-pattern-orange)"
      strokeWidth="2"
    />

    {/* Lotus Petal Medallion #1 (Upper Left) */}
    <g transform="translate(52, 54)">
      {Array.from({ length: 8 }).map((_, i) => (
        <g key={i} transform={`rotate(${i * 45})`}>
          <path
            d="M0 -8 C10 -18 10 -32 0 -40 C-10 -32 -10 -18 0 -8 Z"
            fill={i % 2 === 0 ? 'var(--color-pattern-orange)' : 'var(--color-pattern-gold)'}
            stroke="var(--color-ink)"
            strokeWidth="1.3"
          />
          <line x1="0" y1="-12" x2="0" y2="-32" stroke="var(--color-canvas)" strokeWidth="1" />
        </g>
      ))}
      <circle cx="0" cy="0" r="14" fill="var(--color-accent-alt)" stroke="var(--color-canvas)" strokeWidth="1.6" />
      <circle cx="0" cy="0" r="6" fill="var(--color-pattern-gold)" stroke="var(--color-ink)" strokeWidth="1.1" />
    </g>

    {/* Lotus Petal Medallion #2 (Lower Right) */}
    <g transform="translate(194, 114)">
      {Array.from({ length: 8 }).map((_, i) => (
        <g key={i} transform={`rotate(${i * 45 + 22.5})`}>
          <path
            d="M0 -8 C9 -16 9 -28 0 -36 C-9 -28 -9 -16 0 -8 Z"
            fill={i % 2 === 0 ? 'var(--color-accent-alt)' : 'var(--color-pattern-orange)'}
            stroke="var(--color-canvas)"
            strokeWidth="1.2"
          />
        </g>
      ))}
      <circle cx="0" cy="0" r="12" fill="var(--color-pattern-gold)" stroke="var(--color-ink)" strokeWidth="1.4" />
      <circle cx="0" cy="0" r="5" fill="var(--color-lead)" />
    </g>

    {/* Veined Emerald Botanical Frond #1 */}
    <g transform="translate(132, 66) rotate(-28)">
      <path
        d="M-38 0 C-20 -18 18 -18 40 0 C18 18 -20 18 -38 0 Z"
        fill="var(--color-accent-alt)"
        stroke="var(--color-canvas)"
        strokeWidth="1.5"
      />
      <line x1="-34" y1="0" x2="36" y2="0" stroke="var(--color-pattern-gold)" strokeWidth="1.2" />
      <g stroke="var(--color-canvas)" strokeWidth="0.95">
        <line x1="-20" y1="0" x2="-9" y2="-10" />
        <line x1="-20" y1="0" x2="-9" y2="10" />
        <line x1="-3" y1="0" x2="8" y2="-11" />
        <line x1="-3" y1="0" x2="8" y2="11" />
        <line x1="12" y1="0" x2="22" y2="-9" />
        <line x1="12" y1="0" x2="22" y2="9" />
      </g>
    </g>

    {/* Veined Warm Orange Leaf (Lower Left) */}
    <g transform="translate(88, 128) rotate(22)">
      <path
        d="M-32 0 C-16 -14 14 -14 34 0 C14 14 -16 14 -32 0 Z"
        fill="var(--color-pattern-orange)"
        stroke="var(--color-ink)"
        strokeWidth="1.4"
      />
      <line x1="-30" y1="0" x2="30" y2="0" stroke="var(--color-canvas)" strokeWidth="1" />
      <g stroke="var(--color-ink)" strokeWidth="1">
        <line x1="-14" y1="0" x2="-5" y2="-8" />
        <line x1="-14" y1="0" x2="-5" y2="8" />
        <line x1="2" y1="0" x2="11" y2="-8" />
        <line x1="2" y1="0" x2="11" y2="8" />
      </g>
    </g>

    {/* Beaded Ngoma Ring */}
    <g transform="translate(198, 36)">
      <circle cx="0" cy="0" r="16" fill="none" stroke="var(--color-canvas)" strokeWidth="2.2" strokeDasharray="3 4" />
      <circle cx="0" cy="0" r="9" fill="var(--color-pattern-gold)" stroke="var(--color-ink)" strokeWidth="1.2" />
      <circle cx="0" cy="0" r="3.5" fill="var(--color-accent-alt)" />
    </g>
  </pattern>
);

interface AnkaraBandProps {
  className?: string;
  height?: number;
  variant?: 'bold' | 'edge';
  ariaLabel?: string;
}

export const AnkaraBand: React.FC<AnkaraBandProps> = ({
  className = '',
  height = 84,
  variant = 'bold',
  ariaLabel = 'Wax-print decorative textile band',
}) => {
  const uniqueId = React.useId().replace(/:/g, '');
  const patternId = `wax-soko-${variant}-${uniqueId}`;
  const patternScale = variant === 'edge' ? 0.52 : 0.88;

  return (
    <div
      className={`w-full overflow-hidden shrink-0 ${className}`}
      style={{ height }}
      role="img"
      aria-label={ariaLabel}
    >
      <svg className="w-full h-full block" preserveAspectRatio="xMidYMid slice">
        <defs>
          <KitengeSokoDefs patternId={patternId} scale={patternScale} />
        </defs>
        <rect width="100%" height="100%" fill={`url(#${patternId})`} />
      </svg>
    </div>
  );
};

interface AnkaraFrameProps {
  children: React.ReactNode;
  thickness?: number;
  radius?: string;
  innerRadius?: string;
  innerBg?: string;
  borderColor?: string;
  className?: string;
}

/**
 * Wraps plain white/sand surfaces (event card, ticket stub, cards)
 * in a lush, thin wax-print border frame — keeping all text, forms,
 * tables, and QR codes on calm plain surfaces.
 */
export const AnkaraFrame: React.FC<AnkaraFrameProps> = ({
  children,
  thickness = 6,
  radius = 'var(--radius-card)',
  innerRadius = '10px',
  innerBg = 'var(--color-surface)',
  borderColor = 'var(--color-ink)',
  className = '',
}) => {
  const uniqueId = React.useId().replace(/:/g, '');
  const patternId = `frame-soko-${uniqueId}`;

  return (
    <div
      className={`relative overflow-hidden ${className}`}
      style={{
        padding: thickness,
        borderRadius: radius,
        border: `1.5px solid ${borderColor}`,
      }}
    >
      <svg
        className="absolute inset-0 w-full h-full pointer-events-none"
        aria-hidden="true"
      >
        <defs>
          <KitengeSokoDefs patternId={patternId} scale={0.44} />
        </defs>
        <rect width="100%" height="100%" fill={`url(#${patternId})`} />
      </svg>
      <div
        className="relative z-10 h-full"
        style={{
          backgroundColor: innerBg,
          borderRadius: innerRadius,
          border: `1px solid color-mix(in srgb, ${borderColor} 18%, transparent)`,
        }}
      >
        {children}
      </div>
    </div>
  );
};