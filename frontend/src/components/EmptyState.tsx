import type { ReactNode } from 'react';

interface EmptyStateProps {
  icon?: ReactNode;
  description: string;
}

export default function EmptyState({ icon, description }: EmptyStateProps) {
  return (
    <div
      style={{
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        padding: '40px 20px',
        color: '#bbb',
      }}
    >
      {icon && <div style={{ fontSize: 48, marginBottom: 12, opacity: 0.6 }}>{icon}</div>}
      <span style={{ fontSize: 14, color: '#999' }}>{description}</span>
    </div>
  );
}
