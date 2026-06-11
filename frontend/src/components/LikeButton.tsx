import { useState } from 'react';
import { HeartFilled, HeartOutlined } from '@ant-design/icons';
import { Toast } from 'antd-mobile';
import { likeBlog } from '../api/blog';

interface LikeButtonProps {
  blogId: number;
  liked: boolean;
  count: number;
  onChange: () => void;
}

export default function LikeButton({ blogId, liked, count, onChange }: LikeButtonProps) {
  const [animating, setAnimating] = useState(false);
  const [pending, setPending] = useState(false);

  const handleClick = async (e: React.MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
    if (pending) return;

    setPending(true);
    setAnimating(true);
    setTimeout(() => setAnimating(false), 300);

    try {
      await likeBlog(blogId);
      onChange();
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : '操作失败';
      Toast.show({ content: message });
    } finally {
      setPending(false);
    }
  };

  return (
    <span
      onClick={handleClick}
      style={{
        display: 'inline-flex',
        alignItems: 'center',
        gap: 3,
        cursor: 'pointer',
        fontSize: 14,
        color: liked ? '#ff4757' : '#999',
        userSelect: 'none',
        transition: 'transform 0.3s ease, color 0.2s ease',
        transform: animating ? 'scale(1.3)' : 'scale(1)',
      }}
    >
      {liked ? (
        <HeartFilled style={{ fontSize: 16, color: '#ff4757' }} />
      ) : (
        <HeartOutlined style={{ fontSize: 16 }} />
      )}
      {count > 0 && <span>{count}</span>}
    </span>
  );
}
