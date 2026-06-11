import { useState, useEffect, useRef } from 'react';

interface CountdownTimerProps {
  beginTime: string;
  endTime: string;
}

function computeDisplay(beginTime: string, endTime: string): string {
  const now = Date.now();
  const begin = new Date(beginTime).getTime();
  const end = new Date(endTime).getTime();

  if (now < begin) {
    const left = Math.max(0, Math.floor((begin - now) / 1000));
    const h = Math.floor(left / 3600);
    const m = Math.floor((left % 3600) / 60);
    const s = left % 60;
    return `距开始 ${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }

  if (now < end) {
    const left = Math.max(0, Math.floor((end - now) / 1000));
    const h = Math.floor(left / 3600);
    const m = Math.floor((left % 3600) / 60);
    const s = left % 60;
    return `距结束 ${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }

  return '已结束';
}

export default function CountdownTimer({ beginTime, endTime }: CountdownTimerProps) {
  const [display, setDisplay] = useState(() => computeDisplay(beginTime, endTime));
  const intervalRef = useRef<ReturnType<typeof setInterval> | null>(null);

  useEffect(() => {
    setDisplay(computeDisplay(beginTime, endTime));
    intervalRef.current = setInterval(() => {
      setDisplay(computeDisplay(beginTime, endTime));
    }, 1000);
    return () => {
      if (intervalRef.current) clearInterval(intervalRef.current);
    };
  }, [beginTime, endTime]);

  const isEnded = display === '已结束';

  return (
    <span
      style={{
        fontFamily: 'monospace',
        fontSize: 14,
        fontWeight: 600,
        color: isEnded ? '#999' : '#ff4757',
      }}
    >
      {display}
    </span>
  );
}
