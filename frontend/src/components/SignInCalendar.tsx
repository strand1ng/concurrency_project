import { useState, useEffect, useCallback } from 'react';
import { Button, Card, Toast } from 'antd-mobile';
import { CheckCircleFilled } from '@ant-design/icons';
import { sign, signCount } from '../api/user';

export default function SignInCalendar() {
  const [consecutiveDays, setConsecutiveDays] = useState(0);
  const [loading, setLoading] = useState(false);
  const [signing, setSigning] = useState(false);

  const fetchSignCount = useCallback(async () => {
    setLoading(true);
    try {
      const result = await signCount();
      if (result.success && result.data != null) {
        setConsecutiveDays(result.data);
      }
    } catch {
      // Silently fail — server might not support sign-in
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchSignCount();
  }, [fetchSignCount]);

  const handleSign = async () => {
    if (signing) return;
    setSigning(true);
    try {
      const result = await sign();
      if (result.success) {
        Toast.show({ content: '签到成功！' });
        await fetchSignCount();
      } else {
        Toast.show({ content: result.errorMsg || '签到失败' });
      }
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : '签到失败，请重试';
      Toast.show({ content: message });
    } finally {
      setSigning(false);
    }
  };

  return (
    <Card
      style={{
        margin: '8px 12px',
        borderRadius: 12,
      }}
      bodyStyle={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        padding: '16px 18px',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
        <CheckCircleFilled style={{ fontSize: 36, color: '#ffba00' }} />
        <div>
          <div style={{ fontSize: 13, color: '#999' }}>连续签到</div>
          <div style={{ fontSize: 28, fontWeight: 700, color: '#ff9500', lineHeight: 1.2 }}>
            {loading ? '--' : consecutiveDays}
            <span style={{ fontSize: 14, fontWeight: 400, color: '#999' }}> 天</span>
          </div>
        </div>
      </div>
      <Button
        color="warning"
        size="small"
        loading={signing}
        onClick={handleSign}
        style={{ borderRadius: 20, fontSize: 14, padding: '4px 18px' }}
      >
        签到
      </Button>
    </Card>
  );
}
