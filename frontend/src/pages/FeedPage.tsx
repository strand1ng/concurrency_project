import { useState, useEffect, useRef, useCallback } from 'react';
import { NavBar, SpinLoading } from 'antd-mobile';
import type { Blog } from '../types';
import { getBlogOfFollow } from '../api/blog';
import { useAuthStore } from '../stores/authStore';
import BlogCard from '../components/BlogCard';
import EmptyState from '../components/EmptyState';

export default function FeedPage() {
  const currentUser = useAuthStore((s) => s.currentUser);

  const [blogs, setBlogs] = useState<Blog[]>([]);
  const [loading, setLoading] = useState(false);
  const [initialLoading, setInitialLoading] = useState(true);
  const [hasMore, setHasMore] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const lastIdRef = useRef(Date.now());
  const offsetRef = useRef(0);
  const loadingRef = useRef(false);

  const loadMore = useCallback(async () => {
    if (loadingRef.current || !hasMore) return;
    loadingRef.current = true;
    setLoading(true);
    setError(null);

    try {
      const res = await getBlogOfFollow(lastIdRef.current, offsetRef.current);
      if (res.success && res.data) {
        const { list, minTime, offset } = res.data;

        if (list.length === 0) {
          setHasMore(false);
        } else {
          setBlogs((prev) => {
            const existingIds = new Set(prev.map((b) => b.id));
            const newBlogs = list.filter((b) => !existingIds.has(b.id));
            return [...prev, ...newBlogs];
          });
          lastIdRef.current = minTime;
          offsetRef.current = offset;
        }
      } else {
        setHasMore(false);
      }
    } catch {
      setError('加载失败');
      setHasMore(false);
    } finally {
      setLoading(false);
      setInitialLoading(false);
      loadingRef.current = false;
    }
  }, [hasMore]);

  // First load on mount
  useEffect(() => {
    loadMore();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Scroll-based infinite scroll
  const handleScroll = useCallback(
    (e: React.UIEvent<HTMLDivElement>) => {
      const { scrollTop, scrollHeight, clientHeight } = e.currentTarget;
      if (scrollHeight - scrollTop - clientHeight < 300 && hasMore && !loadingRef.current) {
        loadMore();
      }
    },
    [hasMore, loadMore],
  );

  if (!currentUser) {
    return (
      <div style={{ minHeight: '100vh', background: '#f5f5f5' }}>
        <NavBar>关注动态</NavBar>
        <EmptyState description="请先登录以查看关注动态" />
      </div>
    );
  }

  return (
    <div
      style={{ minHeight: '100vh', background: '#f5f5f5' }}
      onScroll={handleScroll}
    >
      <NavBar>关注动态</NavBar>

      {initialLoading && blogs.length === 0 ? (
        <div
          style={{
            display: 'flex',
            justifyContent: 'center',
            alignItems: 'center',
            height: '60vh',
          }}
        >
          <SpinLoading color="primary" style={{ '--size': '36px' }} />
        </div>
      ) : error && blogs.length === 0 ? (
        <EmptyState description={error} />
      ) : blogs.length === 0 ? (
        <EmptyState description="暂无关注动态，去关注一些用户吧" />
      ) : (
        <>
          {blogs.map((blog) => (
            <BlogCard key={blog.id} blog={blog} />
          ))}
          {loading && (
            <div style={{ textAlign: 'center', padding: '16px 0' }}>
              <SpinLoading color="primary" style={{ '--size': '24px' }} />
            </div>
          )}
          {!hasMore && (
            <div
              style={{
                textAlign: 'center',
                padding: '16px 0 32px',
                fontSize: 12,
                color: '#ccc',
              }}
            >
              没有更多了
            </div>
          )}
        </>
      )}
    </div>
  );
}
