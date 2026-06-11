import { useState, useEffect, useRef, useCallback } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { Switch, SpinLoading, Toast } from 'antd-mobile';
import { LeftOutline } from 'antd-mobile-icons';
import { getShopTypes, queryShopByType } from '../api/shop';
import type { Shop } from '../types';
import ShopCard from '../components/ShopCard';
import EmptyState from '../components/EmptyState';

function TypeBrowsePage() {
  const { typeId } = useParams<{ typeId: string }>();
  const navigate = useNavigate();
  const typeIdNum = Number(typeId);

  const [typeName, setTypeName] = useState<string>('');
  const [sortByDistance, setSortByDistance] = useState(false);
  const [location, setLocation] = useState<{ x: number; y: number } | null>(null);
  const [shops, setShops] = useState<Shop[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  // Fetch type name once
  useEffect(() => {
    let cancelled = false;
    getShopTypes().then((res) => {
      if (cancelled) return;
      if (res.success && res.data) {
        const found = res.data.find((t) => t.id === typeIdNum);
        if (found) setTypeName(found.name);
      }
    }).catch(() => {});
    return () => { cancelled = true; };
  }, [typeIdNum]);

  // Fetch shops (re-triggered when location or sortByDistance changes)
  const fetchShops = useCallback(
    async (pageNum: number, append = false) => {
      if (!typeIdNum) return;

      if (!append) {
        setLoading(true);
      } else {
        setLoadingMore(true);
      }

      const x = sortByDistance && location ? location.x : undefined;
      const y = sortByDistance && location ? location.y : undefined;

      try {
        const res = await queryShopByType(typeIdNum, pageNum, x, y);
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
        const msg = e instanceof Error ? e.message : '加载失败';
        Toast.show({ content: msg });
        if (!append) setShops([]);
      } finally {
        setLoading(false);
        setLoadingMore(false);
      }
    },
    [typeIdNum, sortByDistance, location]
  );

  // Initial load
  useEffect(() => {
    setShops([]);
    setPage(1);
    setHasMore(true);
    fetchShops(1);
  }, [fetchShops]);

  const loadMore = useCallback(async () => {
    if (loadingMore || !hasMore) return;
    const nextPage = page + 1;
    await fetchShops(nextPage, true);
  }, [page, hasMore, loadingMore, fetchShops]);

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

  const handleToggleDistance = (checked: boolean) => {
    setSortByDistance(checked);

    if (checked) {
      if (!navigator.geolocation) {
        Toast.show({ content: '您的浏览器不支持地理位置' });
        setSortByDistance(false);
        return;
      }

      navigator.geolocation.getCurrentPosition(
        (pos) => {
          setLocation({ x: pos.coords.longitude, y: pos.coords.latitude });
        },
        () => {
          Toast.show({ content: '获取位置失败，请检查定位权限' });
          setSortByDistance(false);
        },
        { timeout: 10000, enableHighAccuracy: false }
      );
    } else {
      setLocation(null);
    }
  };

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5', paddingBottom: 24 }}>
      {/* Header */}
      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 10,
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          padding: '12px 16px',
          borderBottom: '1px solid #eee',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <LeftOutline
            fontSize={20}
            onClick={() => navigate(-1)}
            style={{ cursor: 'pointer' }}
          />
          <span style={{ fontSize: 17, fontWeight: 600 }}>
            {typeName || '店铺列表'}
          </span>
        </div>
      </div>

      {/* Distance sort toggle */}
      <div
        style={{
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          padding: '10px 16px',
          borderBottom: '1px solid #eee',
        }}
      >
        <span style={{ fontSize: 14, color: '#666' }}>按距离排序</span>
        <Switch checked={sortByDistance} onChange={handleToggleDistance} />
      </div>

      {/* Shop list */}
      <div style={{ padding: '8px' }}>
        {loading ? (
          <div style={{ display: 'flex', justifyContent: 'center', padding: '40px 0' }}>
            <SpinLoading color="primary" />
          </div>
        ) : shops.length === 0 ? (
          <EmptyState description="该分类下暂无店铺" />
        ) : (
          <>
            <div style={{ display: 'flex', flexWrap: 'wrap' }}>
              {shops.map((shop) => (
                <div key={shop.id} style={{ width: '50%', padding: 4 }}>
                  <ShopCard shop={shop} />
                </div>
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

export default TypeBrowsePage;
