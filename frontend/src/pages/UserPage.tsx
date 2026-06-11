import { useState, useEffect, useRef, useCallback } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { Avatar, SpinLoading, Toast } from 'antd-mobile';
import { LeftOutline } from 'antd-mobile-icons';
import { getUserById, getUserInfo } from '../api/user';
import { getUserBlogs } from '../api/blog';
import { followCommons } from '../api/follow';
import { getImageUrl } from '../utils/format';
import type { UserDTO, UserInfo, Blog } from '../types';
import FollowButton from '../components/FollowButton';
import BlogCard from '../components/BlogCard';
import EmptyState from '../components/EmptyState';

function UserPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const userId = Number(id);

  const [user, setUser] = useState<UserDTO | null>(null);
  const [info, setInfo] = useState<UserInfo | null>(null);
  const [commonFollows, setCommonFollows] = useState<UserDTO[]>([]);
  const [blogs, setBlogs] = useState<Blog[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!userId) return;

    let cancelled = false;

    async function load() {
      setLoading(true);
      try {
        const [userRes, infoRes, commonRes, blogRes] = await Promise.all([
          getUserById(userId),
          getUserInfo(userId),
          followCommons(userId),
          getUserBlogs(userId, 1),
        ]);

        if (cancelled) return;

        if (userRes.success && userRes.data) setUser(userRes.data);
        if (infoRes.success && infoRes.data) setInfo(infoRes.data);
        if (commonRes.success && commonRes.data) setCommonFollows(commonRes.data);
        if (blogRes.success && blogRes.data) {
          setBlogs(blogRes.data);
          setHasMore(blogRes.data.length >= 10);
        } else {
          setHasMore(false);
        }
      } catch (e: unknown) {
        if (!cancelled) {
          const msg = e instanceof Error ? e.message : '加载失败';
          Toast.show({ content: msg });
        }
      } finally {
        if (!cancelled) setLoading(false);
      }
    }

    load();
    return () => { cancelled = true; };
  }, [userId]);

  const loadMore = useCallback(async () => {
    if (loadingMore || !hasMore) return;
    setLoadingMore(true);

    try {
      const nextPage = page + 1;
      const res = await getUserBlogs(userId, nextPage);
      if (res.success && res.data && res.data.length > 0) {
        setBlogs((prev) => [...prev, ...res.data!]);
        setPage(nextPage);
        setHasMore(res.data.length >= 10);
      } else {
        setHasMore(false);
      }
    } catch (e: unknown) {
      const msg = e instanceof Error ? e.message : '加载失败';
      Toast.show({ content: msg });
    } finally {
      setLoadingMore(false);
    }
  }, [page, hasMore, loadingMore, userId]);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel) return;

    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0].isIntersecting && hasMore && !loadingMore) {
          loadMore();
        }
      },
      { rootMargin: '200px' }
    );

    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [hasMore, loadingMore, loadMore]);

  if (loading) {
    return (
      <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', minHeight: '100vh' }}>
        <SpinLoading color="primary" />
      </div>
    );
  }

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5', paddingBottom: 24 }}>
      {/* Back button */}
      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 10,
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          padding: '12px 16px',
          borderBottom: '1px solid #eee',
        }}
      >
        <LeftOutline
          fontSize={20}
          onClick={() => navigate(-1)}
          style={{ cursor: 'pointer', marginRight: 12 }}
        />
        <span style={{ fontSize: 17, fontWeight: 600 }}>
          {user?.nickName || '用户'} 的主页
        </span>
      </div>

      {/* Header */}
      <div
        style={{
          background: '#fff',
          padding: '24px 16px 20px',
          textAlign: 'center',
          marginBottom: 12,
        }}
      >
        <Avatar
          src={getImageUrl(user?.icon || '')}
          style={{ '--size': '72px', marginBottom: 12 } as React.CSSProperties}
        />
        <div style={{ fontSize: 18, fontWeight: 600, marginBottom: 4 }}>
          {user?.nickName || '未知用户'}
        </div>
        {info?.introduce && (
          <div style={{ fontSize: 14, color: '#666', marginBottom: 4 }}>{info.introduce}</div>
        )}
        {info?.city && (
          <div style={{ fontSize: 13, color: '#999' }}>{info.city}</div>
        )}

        {/* Stats */}
        <div style={{ display: 'flex', justifyContent: 'center', gap: 32, marginTop: 16 }}>
          <div style={{ textAlign: 'center' }}>
            <div style={{ fontSize: 18, fontWeight: 700, color: '#333' }}>{info?.fans ?? 0}</div>
            <div style={{ fontSize: 12, color: '#999' }}>粉丝</div>
          </div>
          <div style={{ textAlign: 'center' }}>
            <div style={{ fontSize: 18, fontWeight: 700, color: '#333' }}>{info?.followee ?? 0}</div>
            <div style={{ fontSize: 12, color: '#999' }}>关注</div>
          </div>
          <div style={{ textAlign: 'center' }}>
            <div style={{ fontSize: 18, fontWeight: 700, color: '#333' }}>{info?.credits ?? 0}</div>
            <div style={{ fontSize: 12, color: '#999' }}>积分</div>
          </div>
        </div>

        {/* Follow button */}
        <div style={{ marginTop: 16 }}>
          <FollowButton userId={userId} initialIsFollowed={false} />
        </div>
      </div>

      {/* Common follows */}
      {commonFollows.length > 0 && (
        <div
          style={{
            background: '#fff',
            padding: '16px',
            marginBottom: 12,
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 600, marginBottom: 12 }}>共同关注</div>
          <div style={{ display: 'flex', gap: 16, overflowX: 'auto' }}>
            {commonFollows.map((u) => (
              <div
                key={u.id}
                style={{
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  cursor: 'pointer',
                  flexShrink: 0,
                }}
                onClick={() => navigate(`/user/${u.id}`)}
              >
                <Avatar
                  src={getImageUrl(u.icon)}
                  style={{ '--size': '48px', marginBottom: 6 } as React.CSSProperties}
                />
                <span style={{ fontSize: 12, color: '#333', maxWidth: 64, textOverflow: 'ellipsis', overflow: 'hidden', whiteSpace: 'nowrap' }}>
                  {u.nickName}
                </span>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* User's blogs */}
      <div style={{ background: '#fff', padding: '16px' }}>
        <div style={{ fontSize: 15, fontWeight: 600, marginBottom: 12 }}>TA的笔记</div>
        {blogs.length === 0 && !loadingMore ? (
          <EmptyState description="暂无笔记" />
        ) : (
          blogs.map((blog) => <BlogCard key={blog.id} blog={blog} />)
        )}
        {loadingMore && (
          <div style={{ display: 'flex', justifyContent: 'center', padding: 16 }}>
            <SpinLoading color="primary" />
          </div>
        )}
        <div ref={sentinelRef} style={{ height: 1 }} />
        {!hasMore && blogs.length > 0 && (
          <div style={{ textAlign: 'center', padding: 12, color: '#ccc', fontSize: 13 }}>
            没有更多了
          </div>
        )}
      </div>
    </div>
  );
}

export default UserPage;
