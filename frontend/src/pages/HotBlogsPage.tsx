import { useState, useRef, useCallback } from 'react';
import { useNavigate } from 'react-router-dom';
import { NavBar, SpinLoading } from 'antd-mobile';
import type { Blog } from '../types';
import { getHotBlogs } from '../api/blog';
import BlogCard from '../components/BlogCard';
import EmptyState from '../components/EmptyState';

const PAGE_SIZE = 10;

export default function HotBlogsPage() {
  const navigate = useNavigate();
  const [blogs, setBlogs] = useState<Blog[]>([]);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(false);
  const [initialLoading, setInitialLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const currentRef = useRef(1);

  const loadMore = useCallback(async () => {
    if (loading || !hasMore) return;
    setLoading(true);
    try {
      const res = await getHotBlogs(currentRef.current);
      if (res.success && res.data) {
        if (res.data.length < PAGE_SIZE) {
          setHasMore(false);
        }
        setBlogs((prev) => {
          const existingIds = new Set(prev.map((b) => b.id));
          const newBlogs = res.data!.filter((b) => !existingIds.has(b.id));
          return [...prev, ...newBlogs];
        });
        currentRef.current += 1;
      } else {
        setHasMore(false);
      }
    } catch {
      setError('加载失败，请重试');
      setHasMore(false);
    } finally {
      setLoading(false);
      setInitialLoading(false);
    }
  }, [loading, hasMore]);

  // Start loading on mount
  if (initialLoading && blogs.length === 0 && !error) {
    loadMore();
  }

  // Attach scroll listener for infinite scroll
  const handleScroll = useCallback(
    (e: React.UIEvent<HTMLDivElement>) => {
      const { scrollTop, scrollHeight, clientHeight } = e.currentTarget;
      if (scrollHeight - scrollTop - clientHeight < 200 && hasMore && !loading) {
        loadMore();
      }
    },
    [hasMore, loading, loadMore],
  );

  return (
    <div
      style={{ minHeight: '100vh', background: '#f5f5f5' }}
      onScroll={handleScroll}
    >
      <NavBar onBack={() => navigate(-1)}>热门笔记</NavBar>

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
        <EmptyState description="暂无热门笔记" />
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
