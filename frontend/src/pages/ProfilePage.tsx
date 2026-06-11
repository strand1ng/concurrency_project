import { useState, useEffect, useRef, useCallback } from 'react';
import { useNavigate } from 'react-router-dom';
import { Avatar, Button, SpinLoading, Toast } from 'antd-mobile';
import { getMe, getUserInfo } from '../api/user';
import { getMyBlogs } from '../api/blog';
import { useAuthStore } from '../stores/authStore';
import { getImageUrl } from '../utils/format';
import type { UserInfo, Blog } from '../types';
import SignInCalendar from '../components/SignInCalendar';
import BlogCard from '../components/BlogCard';
import EmptyState from '../components/EmptyState';

function ProfilePage() {
  const navigate = useNavigate();
  const currentUser = useAuthStore((s) => s.currentUser);
  const logout = useAuthStore((s) => s.logout);
  const fetchMe = useAuthStore((s) => s.fetchMe);

  const [info, setInfo] = useState<UserInfo | null>(null);
  const [blogs, setBlogs] = useState<Blog[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    let cancelled = false;

    async function load() {
      setLoading(true);
      try {
        const meRes = await getMe();
        if (meRes.success && meRes.data && !cancelled) {
          // ensure store is up to date
          fetchMe();
        }

        const userId = currentUser?.id || meRes.data?.id;
        if (!userId) return;

        const [infoRes, blogRes] = await Promise.all([
          getUserInfo(userId),
          getMyBlogs(1),
        ]);

        if (cancelled) return;

        if (infoRes.success && infoRes.data) setInfo(infoRes.data);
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
  // Only run on mount
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const loadMore = useCallback(async () => {
    if (loadingMore || !hasMore) return;
    setLoadingMore(true);

    try {
      const nextPage = page + 1;
      const res = await getMyBlogs(nextPage);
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
  }, [page, hasMore, loadingMore]);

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

  const handleLogout = () => {
    logout();
    navigate('/login', { replace: true });
  };

  if (loading) {
    return (
      <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', minHeight: '60vh' }}>
        <SpinLoading color="primary" />
      </div>
    );
  }

  const avatarUrl = getImageUrl(currentUser?.icon || '');

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5', paddingBottom: 24 }}>
      {/* Header */}
      <div
        style={{
          background: '#fff',
          padding: '32px 16px 20px',
          textAlign: 'center',
          marginBottom: 12,
        }}
      >
        <Avatar
          src={avatarUrl}
          style={{ '--size': '72px', marginBottom: 12 } as React.CSSProperties}
        />
        <div style={{ fontSize: 18, fontWeight: 600, marginBottom: 4 }}>
          {currentUser?.nickName || '未登录'}
        </div>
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
      </div>

      {/* Sign-in calendar */}
      <div style={{ marginBottom: 12 }}>
        <SignInCalendar />
      </div>

      {/* My blogs */}
      <div style={{ background: '#fff', padding: '16px' }}>
        <div style={{ fontSize: 15, fontWeight: 600, marginBottom: 12 }}>我的笔记</div>
        {blogs.length === 0 && !loadingMore ? (
          <EmptyState description="还没有发布笔记" />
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

      {/* Logout */}
      <div style={{ padding: '16px' }}>
        <Button
          block
          color="danger"
          size="large"
          onClick={handleLogout}
          style={{ borderRadius: 8 }}
        >
          退出登录
        </Button>
      </div>
    </div>
  );
}

export default ProfilePage;
