import { useState, useEffect, useRef, useCallback } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { SearchBar, Tabs, SpinLoading, Toast } from 'antd-mobile';
import { getShopTypes, queryShopByType } from '../api/shop';
import { getHotBlogs } from '../api/blog';
import type { Shop, ShopType, Blog } from '../types';
import ShopCard from '../components/ShopCard';
import BlogCard from '../components/BlogCard';
import EmptyState from '../components/EmptyState';

const PAGE_SIZE = 10;

function HomePage() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();

  const [shopTypes, setShopTypes] = useState<ShopType[]>([]);
  const [selectedTypeId, setSelectedTypeId] = useState<number | null>(null);
  const [shopList, setShopList] = useState<Shop[]>([]);
  const [shopCurrent, setShopCurrent] = useState(1);
  const [shopHasMore, setShopHasMore] = useState(true);
  const [shopLoading, setShopLoading] = useState(false);

  const [hotBlogs, setHotBlogs] = useState<Blog[]>([]);
  const [blogsLoading, setBlogsLoading] = useState(false);

  const geoRef = useRef<{ x: number; y: number } | null>(null);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  const loadShops = useCallback(
    async (typeId: number, page: number, reset: boolean) => {
      setShopLoading(true);
      setSelectedTypeId(typeId);
      try {
        const x = geoRef.current?.x;
        const y = geoRef.current?.y;
        const res = await queryShopByType(typeId, page, x, y);
        if (res.success && res.data) {
          const list = res.data;
          if (reset) {
            setShopList(list);
            setShopCurrent(1);
          } else {
            setShopList((prev) => [...prev, ...list]);
            setShopCurrent(page);
          }
          setShopHasMore(list.length >= PAGE_SIZE);
        } else {
          if (reset) setShopList([]);
          setShopHasMore(false);
        }
      } catch {
        Toast.show({ content: '加载店铺失败' });
        if (reset) setShopList([]);
      } finally {
        setShopLoading(false);
      }
    },
    []
  );

  const loadShopTypes = useCallback(async () => {
    try {
      const res = await getShopTypes();
      if (res.success && res.data) {
        const sorted = [...res.data].sort((a, b) => a.sort - b.sort);
        setShopTypes(sorted);
        if (sorted.length > 0) {
          loadShops(sorted[0].id, 1, true);
        }
      }
    } catch {
      Toast.show({ content: '加载分类失败' });
    }
  }, [loadShops]);

  const loadHotBlogs = useCallback(async () => {
    setBlogsLoading(true);
    try {
      const res = await getHotBlogs(1);
      if (res.success && res.data) {
        setHotBlogs(res.data);
      }
    } catch {
      // silent
    } finally {
      setBlogsLoading(false);
    }
  }, []);

  const loadMoreShops = useCallback(() => {
    if (selectedTypeId === null || !shopHasMore || shopLoading) return;
    loadShops(selectedTypeId, shopCurrent + 1, false);
  }, [selectedTypeId, shopHasMore, shopLoading, shopCurrent, loadShops]);

  useEffect(() => {
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        geoRef.current = { x: pos.coords.longitude, y: pos.coords.latitude };
      },
      () => {
        geoRef.current = null;
      }
    );
    loadShopTypes();
    loadHotBlogs();
  }, []); // eslint-disable-line

  useEffect(() => {
    const keyword = searchParams.get('keyword');
    if (keyword) {
      navigate(`/shop/search?keyword=${encodeURIComponent(keyword)}`, { replace: true });
    }
  }, [searchParams, navigate]);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0].isIntersecting) loadMoreShops();
      },
      { rootMargin: '200px' }
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [loadMoreShops]);

  const handleSearch = (value: string) => {
    if (value.trim()) {
      navigate(`/shop/search?keyword=${encodeURIComponent(value.trim())}`);
    }
  };

  const handleTypeChange = (typeId: string) => {
    const id = Number(typeId);
    setShopList([]);
    setShopHasMore(true);
    setShopCurrent(1);
    loadShops(id, 1, true);
  };

  if (shopTypes.length === 0 && shopLoading) {
    return (
      <div style={{ display: 'flex', justifyContent: 'center', paddingTop: '40vh' }}>
        <SpinLoading color="primary" style={{ '--size': '36px' }} />
      </div>
    );
  }

  return (
    <div style={{ minHeight: '100vh', background: '#f8f8f8', paddingBottom: 16 }}>
      <div style={{ padding: '8px 12px', background: '#fff' }}>
        <SearchBar
          placeholder="搜索店铺"
          onSearch={handleSearch}
          style={{ '--border-radius': '20px' }}
        />
      </div>

      {shopTypes.length > 0 && (
        <Tabs
          defaultActiveKey={String(shopTypes[0]?.id ?? '')}
          onChange={handleTypeChange}
          style={{ background: '#fff', marginBottom: 8 }}
          stretch={false}
        >
          {shopTypes.map((type) => (
            <Tabs.Tab title={type.name} key={String(type.id)} />
          ))}
        </Tabs>
      )}

      <div style={{ padding: '0 12px' }}>
        {shopList.length === 0 && !shopLoading ? (
          <EmptyState description="暂无店铺" />
        ) : (
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, 1fr)', gap: 10 }}>
            {shopList.map((shop) => (
              <ShopCard key={shop.id} shop={shop} />
            ))}
          </div>
        )}

        <div ref={sentinelRef} style={{ height: 1 }} />

        {shopLoading && (
          <div style={{ display: 'flex', justifyContent: 'center', padding: 16 }}>
            <SpinLoading color="primary" style={{ '--size': '24px' }} />
          </div>
        )}

        {!shopHasMore && shopList.length > 0 && (
          <div style={{ textAlign: 'center', padding: 16, color: '#ccc', fontSize: 13 }}>
            — 没有更多了 —
          </div>
        )}
      </div>

      <div style={{ marginTop: 20, padding: '0 12px' }}>
        <div style={{ fontSize: 17, fontWeight: 700, color: '#333', marginBottom: 8, padding: '0 4px' }}>
          热门笔记
        </div>
        {blogsLoading ? (
          <div style={{ display: 'flex', justifyContent: 'center', padding: 16 }}>
            <SpinLoading color="primary" style={{ '--size': '24px' }} />
          </div>
        ) : hotBlogs.length === 0 ? (
          <EmptyState description="暂无热门笔记" />
        ) : (
          <div style={{ background: '#fff', borderRadius: 10, padding: '0 12px', boxShadow: '0 1px 4px rgba(0,0,0,0.06)' }}>
            {hotBlogs.map((blog) => (
              <BlogCard key={blog.id} blog={blog} />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

export default HomePage;
