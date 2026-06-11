import { useState, useEffect, useRef, useCallback } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { SearchBar, SpinLoading, Toast } from 'antd-mobile';
import { LeftOutline } from 'antd-mobile-icons';
import { queryShopByName } from '../api/shop';
import type { Shop } from '../types';
import ShopCard from '../components/ShopCard';
import EmptyState from '../components/EmptyState';

function SearchPage() {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const initialKeyword = searchParams.get('keyword') || '';

  const [keyword, setKeyword] = useState(initialKeyword);
  const [shops, setShops] = useState<Shop[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [searched, setSearched] = useState(false);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  const doSearch = useCallback(
    async (kw: string, pageNum: number, append = false) => {
      if (!kw.trim()) return;

      if (!append) {
        setLoading(true);
        setSearched(true);
      } else {
        setLoadingMore(true);
      }

      try {
        const res = await queryShopByName(kw.trim(), pageNum);
        if (res.success && res.data) {
          if (append) {
            setShops((prev) => [...prev, ...res.data!]);
          } else {
            setShops(res.data);
          }
          setPage(pageNum);
          setHasMore(res.data.length >= 10);
        } else {
          if (!append) setShops([]);
          setHasMore(false);
        }
      } catch (e: unknown) {
        const msg = e instanceof Error ? e.message : '搜索失败';
        Toast.show({ content: msg });
        if (!append) setShops([]);
      } finally {
        setLoading(false);
        setLoadingMore(false);
      }
    },
    []
  );

  // Auto-search if keyword in URL
  useEffect(() => {
    if (initialKeyword) {
      doSearch(initialKeyword, 1);
    }
  // Only on mount
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const handleSearch = (value: string) => {
    const trimmed = value.trim();
    setKeyword(trimmed);
    setSearchParams(trimmed ? { keyword: trimmed } : {});
    if (trimmed) {
      doSearch(trimmed, 1);
    }
  };

  const loadMore = useCallback(async () => {
    if (loadingMore || !hasMore || !keyword.trim()) return;
    const nextPage = page + 1;
    await doSearch(keyword, nextPage, true);
  }, [keyword, page, hasMore, loadingMore, doSearch]);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel) return;

    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0].isIntersecting && hasMore && !loadingMore && !loading) {
          loadMore();
        }
      },
      { rootMargin: '200px' }
    );

    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [hasMore, loadingMore, loading, loadMore]);

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5' }}>
      {/* Header with back + search */}
      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 10,
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          padding: '8px 12px',
          gap: 8,
          borderBottom: '1px solid #eee',
        }}
      >
        <LeftOutline
          fontSize={20}
          onClick={() => navigate(-1)}
          style={{ cursor: 'pointer', flexShrink: 0 }}
        />
        <div style={{ flex: 1 }}>
          <SearchBar
            placeholder="搜索店铺"
            value={keyword}
            onChange={(val) => setKeyword(val)}
            onSearch={handleSearch}
            style={{ '--border-radius': '20px' } as React.CSSProperties}
          />
        </div>
      </div>

      {/* Results */}
      <div style={{ padding: '12px' }}>
        {loading ? (
          <div style={{ display: 'flex', justifyContent: 'center', padding: '40px 0' }}>
            <SpinLoading color="primary" />
          </div>
        ) : searched && shops.length === 0 ? (
          <EmptyState description="没有找到相关店铺" />
        ) : (
          <>
            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(2, 1fr)',
                gap: 10,
              }}
            >
              {shops.map((shop) => (
                <ShopCard key={shop.id} shop={shop} />
              ))}
            </div>
            {loadingMore && (
              <div style={{ display: 'flex', justifyContent: 'center', padding: 16 }}>
                <SpinLoading color="primary" />
              </div>
            )}
            <div ref={sentinelRef} style={{ height: 1 }} />
            {!hasMore && shops.length > 0 && (
              <div style={{ textAlign: 'center', padding: 16, color: '#ccc', fontSize: 13 }}>
                没有更多了
              </div>
            )}
          </>
        )}
      </div>
    </div>
  );
}

export default SearchPage;
