import { useState, useEffect } from 'react';
import { Button, Toast } from 'antd-mobile';
import { PlusOutlined, CheckOutlined } from '@ant-design/icons';
import { follow, isFollow } from '../api/follow';

interface FollowButtonProps {
  userId: number;
  initialIsFollowed: boolean;
}

export default function FollowButton({ userId, initialIsFollowed }: FollowButtonProps) {
  const [followed, setFollowed] = useState(initialIsFollowed);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    setFollowed(initialIsFollowed);
  }, [initialIsFollowed]);

  const handleToggle = async (e: React.MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
    if (loading) return;
    setLoading(true);
    try {
      await follow(userId, !followed);
      setFollowed(!followed);
      // Verify state with server
      try {
        const result = await isFollow(userId);
        if (result.success && result.data !== undefined) {
          setFollowed(result.data);
        }
      } catch {
        // Server verification is non-critical
      }
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : '操作失败';
      Toast.show({ content: message });
    } finally {
      setLoading(false);
    }
  };

  return (
    <Button
      size="small"
      loading={loading}
      onClick={handleToggle}
      style={{
        borderRadius: 16,
        fontSize: 13,
        padding: '2px 12px',
        border: followed ? '1px solid #ddd' : '1px solid #ff4757',
        color: followed ? '#666' : '#ff4757',
        backgroundColor: followed ? '#f5f5f5' : '#fff',
      }}
      fill="none"
    >
      {followed ? (
        <>
          <CheckOutlined style={{ marginRight: 2 }} />
          已关注
        </>
      ) : (
        <>
          <PlusOutlined style={{ marginRight: 2 }} />
          关注
        </>
      )}
    </Button>
  );
}
