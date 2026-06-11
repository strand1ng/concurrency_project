import { useState, useEffect, useRef, useCallback } from 'react';
import { Button, Toast } from 'antd-mobile';
import { ClockCircleOutlined } from '@ant-design/icons';
import type { Voucher } from '../types';
import { formatPrice } from '../utils/format';
import { seckillVoucherKafka } from '../api/voucherOrder';

function computeTimeLeft(beginTime: string, endTime: string): {
  status: 'before' | 'active' | 'ended';
  seconds: number;
} {
  const now = Date.now();
  const begin = new Date(beginTime).getTime();
  const end = new Date(endTime).getTime();

  if (now < begin) return { status: 'before', seconds: Math.floor((begin - now) / 1000) };
  if (now < end) return { status: 'active', seconds: Math.floor((end - now) / 1000) };
  return { status: 'ended', seconds: 0 };
}

function formatCountdown(totalSeconds: number): string {
  if (totalSeconds <= 0) return '00:00:00';
  const h = Math.floor(totalSeconds / 3600);
  const m = Math.floor((totalSeconds % 3600) / 60);
  const s = totalSeconds % 60;
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

export default function VoucherCard({ voucher }: { voucher: Voucher }) {
  const [loading, setLoading] = useState(false);
  const [timeLeft, setTimeLeft] = useState(() =>
    voucher.beginTime && voucher.endTime
      ? computeTimeLeft(voucher.beginTime, voucher.endTime)
      : { status: 'ended' as const, seconds: 0 }
  );
  const intervalRef = useRef<ReturnType<typeof setInterval> | null>(null);

  const hasTimeRange = !!voucher.beginTime && !!voucher.endTime;

  const tick = useCallback(() => {
    if (!voucher.beginTime || !voucher.endTime) return;
    setTimeLeft(computeTimeLeft(voucher.beginTime, voucher.endTime));
  }, [voucher.beginTime, voucher.endTime]);

  useEffect(() => {
    if (!hasTimeRange) return;
    tick();
    intervalRef.current = setInterval(tick, 1000);
    return () => {
      if (intervalRef.current) clearInterval(intervalRef.current);
    };
  }, [hasTimeRange, tick]);

  const handleSeckill = async () => {
    if (loading) return;
    if (timeLeft.status === 'ended') {
      Toast.show({ content: '该优惠券已过期' });
      return;
    }
    if (timeLeft.status === 'before') {
      Toast.show({ content: '活动尚未开始' });
      return;
    }
    // Check stock locally – server will also validate
    if (voucher.stock != null && voucher.stock <= 0) {
      Toast.show({ content: '已抢光' });
      return;
    }
    setLoading(true);
    try {
      const result = await seckillVoucherKafka(voucher.id);
      if (result.success) {
        Toast.show({ content: '抢购成功！订单ID: ' + result.data });
      } else {
        Toast.show({ content: result.errorMsg || '抢购失败' });
      }
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : '网络错误，请重试';
      Toast.show({ content: message });
    } finally {
      setLoading(false);
    }
  };

  const isActive = hasTimeRange && timeLeft.status === 'active';
  const isBefore = hasTimeRange && timeLeft.status === 'before';
  const isEnded = !hasTimeRange || timeLeft.status === 'ended';
  const isSoldOut = voucher.stock != null && voucher.stock <= 0;

  const buttonDisabled = loading || isEnded || isBefore || isSoldOut;

  let stockText = '';
  if (isEnded && voucher.stock != null && voucher.stock <= 0) {
    stockText = '已抢光';
  } else if (voucher.stock != null) {
    stockText = `剩余 ${voucher.stock}`;
  }

  return (
    <div
      style={{
        display: 'flex',
        alignItems: 'stretch',
        margin: '8px 12px',
        borderRadius: 12,
        overflow: 'hidden',
        backgroundColor: isActive ? '#fff' : '#f5f5f5',
        boxShadow: '0 1px 4px rgba(0,0,0,0.08)',
        opacity: isEnded ? 0.65 : 1,
      }}
    >
      {/* Left: price panel */}
      <div
        style={{
          width: 100,
          minWidth: 100,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          backgroundColor: isActive ? '#ff4757' : '#ccc',
          color: '#fff',
          padding: '12px 8px',
        }}
      >
        <div style={{ fontSize: 11, marginBottom: 2 }}>¥</div>
        <div style={{ fontSize: 28, fontWeight: 700, lineHeight: 1 }}>
          {formatPrice(voucher.payValue)}
        </div>
        <div style={{ fontSize: 11, marginTop: 4, textDecoration: 'line-through', opacity: 0.7 }}>
          ¥{formatPrice(voucher.actualValue)}
        </div>
      </div>

      {/* Right: info panel */}
      <div style={{ flex: 1, padding: '10px 12px', display: 'flex', flexDirection: 'column' }}>
        <div style={{ fontSize: 15, fontWeight: 600, color: '#222', marginBottom: 4 }}>
          {voucher.title}
        </div>
        <div style={{ fontSize: 12, color: '#888', marginBottom: 6 }}>
          {voucher.subTitle}
        </div>

        {/* Countdown + stock row */}
        {hasTimeRange && (
          <div
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 6,
              fontSize: 12,
              color: '#ff4757',
              marginBottom: 6,
            }}
          >
            <ClockCircleOutlined style={{ fontSize: 13 }} />
            <span style={{ fontWeight: 500 }}>
              {isBefore ? '距开始' : isActive ? '距结束' : '已结束'}
            </span>
            {(isBefore || isActive) && (
              <span style={{ fontFamily: 'monospace', fontWeight: 600 }}>
                {formatCountdown(timeLeft.seconds)}
              </span>
            )}
          </div>
        )}

        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
          }}
        >
          {stockText && (
            <span style={{ fontSize: 12, color: '#ff4757' }}>{stockText}</span>
          )}
          <Button
            size="small"
            color="danger"
            loading={loading}
            disabled={buttonDisabled}
            onClick={handleSeckill}
            style={{ fontSize: 13, borderRadius: 16, padding: '2px 14px' }}
          >
            {isEnded ? '已结束' : isBefore ? '即将开始' : isSoldOut ? '已抢光' : '抢购'}
          </Button>
        </div>
      </div>
    </div>
  );
}
