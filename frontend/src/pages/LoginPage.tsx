import { useState, useEffect, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import { Button, Form, Input, Toast, Card } from 'antd-mobile';
import { sendCode, login } from '../api/user';
import { useAuthStore } from '../stores/authStore';

function LoginPage() {
  const navigate = useNavigate();
  const token = useAuthStore((s) => s.token);
  const setToken = useAuthStore((s) => s.setToken);
  const fetchMe = useAuthStore((s) => s.fetchMe);

  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const [countdown, setCountdown] = useState(0);
  const [sending, setSending] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  useEffect(() => {
    if (token) {
      navigate('/', { replace: true });
    }
  }, [token, navigate]);

  useEffect(() => {
    return () => {
      if (timerRef.current) clearInterval(timerRef.current);
    };
  }, []);

  const isPhoneValid = /^1[3-9]\d{9}$/.test(phone);

  const handleSendCode = async () => {
    if (!isPhoneValid) {
      Toast.show({ content: '请输入正确的手机号' });
      return;
    }
    if (countdown > 0) return;

    setSending(true);
    try {
      const res = await sendCode(phone);
      if (res.success) {
        Toast.show({ content: '验证码已发送' });
        setCountdown(60);
        timerRef.current = setInterval(() => {
          setCountdown((prev) => {
            if (prev <= 1) {
              if (timerRef.current) clearInterval(timerRef.current);
              return 0;
            }
            return prev - 1;
          });
        }, 1000);
      } else {
        Toast.show({ content: res.errorMsg || '发送失败' });
      }
    } catch (e: unknown) {
      const msg = e instanceof Error ? e.message : '发送失败';
      Toast.show({ content: msg });
    } finally {
      setSending(false);
    }
  };

  const handleLogin = async () => {
    if (!isPhoneValid) {
      Toast.show({ content: '请输入正确的手机号' });
      return;
    }
    if (!code.trim()) {
      Toast.show({ content: '请输入验证码' });
      return;
    }

    setSubmitting(true);
    try {
      const res = await login(phone, code.trim());
      if (res.success && res.data) {
        setToken(res.data);
        await fetchMe();
        navigate('/', { replace: true });
      } else {
        Toast.show({ content: res.errorMsg || '登录失败' });
      }
    } catch (e: unknown) {
      const msg = e instanceof Error ? e.message : '登录失败';
      Toast.show({ content: msg });
    } finally {
      setSubmitting(false);
    }
  };

  if (token) return null;

  return (
    <div
      style={{
        minHeight: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        background: 'linear-gradient(135deg, #667eea 0%, #764ba2 100%)',
        padding: 16,
      }}
    >
      <Card
        style={{
          width: '100%',
          maxWidth: 380,
          borderRadius: 16,
          overflow: 'hidden',
        }}
      >
        <div style={{ padding: '24px 16px 8px', textAlign: 'center' }}>
          <h1 style={{ margin: 0, fontSize: 28, color: '#333' }}>
            大众点评
          </h1>
          <p style={{ margin: '8px 0 0', color: '#999', fontSize: 14 }}>
            手机号登录
          </p>
        </div>

        <div style={{ padding: '16px 16px 24px' }}>
          <Form layout="vertical">
            <Form.Item label="手机号">
              <Input
                placeholder="请输入11位手机号"
                value={phone}
                onChange={(val) => setPhone(val.replace(/\D/g, '').slice(0, 11))}
                maxLength={11}
                type="tel"
                clearable
              />
            </Form.Item>

            <Form.Item label="验证码">
              <div style={{ display: 'flex', gap: 12 }}>
                <Input
                  placeholder="请输入验证码"
                  value={code}
                  onChange={(val) => setCode(val.replace(/\D/g, '').slice(0, 6))}
                  maxLength={6}
                  style={{ flex: 1 }}
                  clearable
                />
                <Button
                  color="primary"
                  fill="outline"
                  size="middle"
                  loading={sending}
                  disabled={!isPhoneValid || countdown > 0}
                  onClick={handleSendCode}
                  style={{ whiteSpace: 'nowrap', flexShrink: 0 }}
                >
                  {countdown > 0 ? `${countdown}s` : '发送验证码'}
                </Button>
              </div>
            </Form.Item>
          </Form>

          <Button
            block
            color="primary"
            size="large"
            loading={submitting}
            onClick={handleLogin}
            style={{ marginTop: 12, borderRadius: 8, height: 44 }}
          >
            登录
          </Button>
        </div>
      </Card>
    </div>
  );
}

export default LoginPage;
