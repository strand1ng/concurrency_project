import { useState, useEffect } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { SpinLoading, Toast, Swiper } from 'antd-mobile';
import { LeftOutline, StarFill, StarOutline, LocationOutline, ClockCircleOutline } from 'antd-mobile-icons';
import { getShopById } from '../api/shop';
import { getVouchersByShop } from '../api/voucher';
import VoucherCard from '../components/VoucherCard';
import EmptyState from '../components/EmptyState';
import type { Shop, Voucher } from '../types';
import { formatScore, formatPrice, splitImages, getImageUrl } from '../utils/format';

function ShopDetailPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();

  const [shop, setShop] = useState<Shop | null>(null);
  const [vouchers, setVouchers] = useState<Voucher[]>([]);
  const [loading, setLoading] = useState(true);
  const [vouchersLoading, setVouchersLoading] = useState(true);

  useEffect(() => {
    const shopId = Number(id);
    if (!shopId) return;

    const load = async () => {
      setLoading(true);
      try {
        const res = await getShopById(shopId);
        if (res.success && res.data) {
          setShop(res.data);
        } else {
          Toast.show({ content: res.errorMsg || '加载店铺失败' });
        }
      } catch (e: unknown) {
        const msg = e instanceof Error ? e.message : '加载店铺失败';
        Toast.show({ content: msg });
      } finally {
        setLoading(false);
      }
    };

    const loadVouchers = async () => {
      setVouchersLoading(true);
      try {
        const res = await getVouchersByShop(shopId);
        if (res.success && res.data) {
          setVouchers(res.data);
        }
      } catch {
        // silent — vouchers are optional
      } finally {
        setVouchersLoading(false);
      }
    };

    load();
    loadVouchers();
  }, [id]);

  if (loading) {
    return (
      <div style={{ display: 'flex', justifyContent: 'center', paddingTop: '45vh' }}>
        <SpinLoading color="primary" style={{ '--size': '36px' }} />
      </div>
    );
  }

  if (!shop) {
    return (
      <div style={{ textAlign: 'center', paddingTop: '40vh', color: '#999' }}>
        店铺不存在
      </div>
    );
  }

  const images = splitImages(shop.images);
  const score = Number(formatScore(shop.score));

  const renderStars = (rating: number) => {
    const full = Math.floor(rating);
    const hasHalf = rating - full >= 0.5;
    const stars = [];
    for (let i = 0; i < 5; i++) {
      if (i < full) {
        stars.push(<StarFill key={i} style={{ color: '#ffc107', fontSize: 16 }} />);
      } else if (i === full && hasHalf) {
        stars.push(<StarFill key={i} style={{ color: '#ffc107', fontSize: 16, opacity: 0.5 }} />);
      } else {
        stars.push(<StarOutline key={i} style={{ color: '#ddd', fontSize: 16 }} />);
      }
    }
    return stars;
  };

  return (
    <div style={{ minHeight: '100vh', background: '#f8f8f8', paddingBottom: 20 }}>
      {/* Header with back button */}
      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 100,
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          padding: '10px 12px',
          borderBottom: '1px solid #f0f0f0',
        }}
      >
        <div
          onClick={() => navigate(-1)}
          style={{
            width: 36,
            height: 36,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            cursor: 'pointer',
          }}
        >
          <LeftOutline style={{ fontSize: 20, color: '#333' }} />
        </div>
        <span
          style={{
            flex: 1,
            fontSize: 17,
            fontWeight: 600,
            textAlign: 'center',
            marginRight: 36,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap',
          }}
        >
          {shop.name}
        </span>
      </div>

      {/* Image Carousel */}
      {images.length > 0 ? (
        <Swiper autoplay loop style={{ aspectRatio: '2/1' }}>
          {images.map((img, idx) => (
            <Swiper.Item key={idx}>
              <div
                style={{
                  width: '100%',
                  height: '100%',
                  background: `url(${getImageUrl(img)}) center/cover no-repeat`,
                  backgroundColor: '#f5f5f5',
                }}
              />
            </Swiper.Item>
          ))}
        </Swiper>
      ) : (
        <div
          style={{
            width: '100%',
            aspectRatio: '2/1',
            background: '#f5f5f5',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            color: '#ccc',
            fontSize: 14,
          }}
        >
          暂无图片
        </div>
      )}

      {/* Shop Info */}
      <div style={{ background: '#fff', padding: '16px 12px', marginBottom: 8 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <h2 style={{ margin: 0, fontSize: 20, fontWeight: 700, color: '#222' }}>
            {shop.name}
          </h2>
          <div style={{ display: 'flex', alignItems: 'center', gap: 2 }}>
            {renderStars(score)}
            <span style={{ marginLeft: 4, fontSize: 15, fontWeight: 600, color: '#ff6b35' }}>
              {score.toFixed(1)}
            </span>
          </div>
        </div>

        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            marginTop: 10,
            fontSize: 13,
            color: '#666',
          }}
        >
          <span>人均 {formatPrice(shop.avgPrice)}</span>
          <span style={{ color: '#ddd' }}>|</span>
          <span>{shop.area}</span>
          <span style={{ color: '#ddd' }}>|</span>
          <span>已售 {shop.sold}</span>
          <span style={{ color: '#ddd' }}>|</span>
          <span>{shop.comments} 评论</span>
        </div>

        {shop.address && (
          <div
            style={{
              display: 'flex',
              alignItems: 'flex-start',
              gap: 6,
              marginTop: 10,
              fontSize: 13,
              color: '#888',
            }}
          >
            <LocationOutline style={{ flexShrink: 0, marginTop: 2 }} />
            <span>{shop.address}</span>
          </div>
        )}

        {shop.openHours && (
          <div
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 6,
              marginTop: 6,
              fontSize: 13,
              color: '#888',
            }}
          >
            <ClockCircleOutline />
            <span>{shop.openHours}</span>
          </div>
        )}
      </div>

      {/* Vouchers */}
      <div style={{ padding: '0 12px' }}>
        <div
          style={{
            fontSize: 17,
            fontWeight: 700,
            color: '#333',
            marginBottom: 10,
          }}
        >
          优惠券
        </div>
        {vouchersLoading ? (
          <div style={{ display: 'flex', justifyContent: 'center', padding: 20 }}>
            <SpinLoading color="primary" style={{ '--size': '24px' }} />
          </div>
        ) : vouchers.length === 0 ? (
          <EmptyState description="暂无可用优惠券" />
        ) : (
          vouchers.map((v) => <VoucherCard key={v.id} voucher={v} />)
        )}
      </div>

      {/* Blog Section Placeholder */}
      <div style={{ padding: '0 12px', marginTop: 20 }}>
        <div
          style={{
            fontSize: 17,
            fontWeight: 700,
            color: '#333',
            marginBottom: 10,
          }}
        >
          探店笔记
        </div>
        <div
          style={{
            background: '#fff',
            borderRadius: 10,
            padding: '32px 16px',
            textAlign: 'center',
            color: '#bbb',
            fontSize: 13,
          }}
        >
          暂无相关笔记，敬请期待
        </div>
      </div>
    </div>
  );
}

export default ShopDetailPage;
