import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { NavBar, Button, Input, TextArea, Toast } from 'antd-mobile';
import { useAuthStore } from '../stores/authStore';
import { saveBlog } from '../api/blog';
import ImageUploadGrid from '../components/ImageUploadGrid';

export default function PublishPage() {
  const navigate = useNavigate();
  const token = useAuthStore((s) => s.token);

  const [shopId, setShopId] = useState('');
  const [title, setTitle] = useState('');
  const [content, setContent] = useState('');

  // ImageUploadGrid manages file selection; we track uploaded URLs here
  const [uploadedUrls, setUploadedUrls] = useState<string[]>([]);
  const [submitting, setSubmitting] = useState(false);

  // Redirect if not logged in (double-guard)
  if (!token) {
    navigate('/login', { replace: true });
    return null;
  }

  const handleSubmit = async () => {
    if (!title.trim()) {
      Toast.show({ icon: 'fail', content: '请输入标题' });
      return;
    }
    if (!content.trim()) {
      Toast.show({ icon: 'fail', content: '请输入内容' });
      return;
    }

    setSubmitting(true);
    try {
      await saveBlog({
        title: title.trim(),
        content: content.trim(),
        images: uploadedUrls.join(','),
        shopId: Number(shopId) || 0,
      });
      Toast.show({ icon: 'success', content: '发布成功' });
      navigate('/');
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : '发布失败';
      Toast.show({ icon: 'fail', content: msg });
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5' }}>
      <NavBar onBack={() => navigate(-1)}>发布探店笔记</NavBar>

      <div style={{ padding: 16 }}>
        {/* Shop ID */}
        <div style={{ marginBottom: 16 }}>
          <div style={{ fontSize: 14, fontWeight: 500, color: '#333', marginBottom: 8 }}>
            关联商铺ID <span style={{ fontSize: 12, color: '#999' }}>(选填)</span>
          </div>
          <Input
            placeholder="输入商铺ID"
            value={shopId}
            onChange={setShopId}
            type="number"
            clearable
            style={{
              background: '#fff',
              borderRadius: 8,
              padding: '10px 12px',
              '--font-size': '14px',
            }}
          />
        </div>

        {/* Title */}
        <div style={{ marginBottom: 16 }}>
          <div style={{ fontSize: 14, fontWeight: 500, color: '#333', marginBottom: 8 }}>
            标题
          </div>
          <Input
            placeholder="给笔记起个标题"
            value={title}
            onChange={setTitle}
            maxLength={50}
            clearable
            style={{
              background: '#fff',
              borderRadius: 8,
              padding: '10px 12px',
              '--font-size': '14px',
            }}
          />
        </div>

        {/* Content */}
        <div style={{ marginBottom: 16 }}>
          <div style={{ fontSize: 14, fontWeight: 500, color: '#333', marginBottom: 8 }}>
            内容
          </div>
          <TextArea
            placeholder="分享你的探店体验..."
            value={content}
            onChange={setContent}
            rows={6}
            maxLength={2000}
            showCount
            style={{
              background: '#fff',
              borderRadius: 8,
              padding: '10px 12px',
              '--font-size': '14px',
              minHeight: 140,
            }}
          />
        </div>

        {/* Images */}
        <div style={{ marginBottom: 24 }}>
          <div style={{ fontSize: 14, fontWeight: 500, color: '#333', marginBottom: 8 }}>
            添加图片 <span style={{ fontSize: 12, color: '#999' }}>(最多9张)</span>
          </div>
          <ImageUploadGrid
            images={uploadedUrls}
            onChange={setUploadedUrls}
          />
        </div>

        {/* Submit */}
        <Button
          block
          color="primary"
          size="large"
          loading={submitting}
          disabled={submitting}
          onClick={handleSubmit}
          style={{ borderRadius: 8, height: 44, fontSize: 16 }}
        >
          发布
        </Button>
      </div>
    </div>
  );
}
