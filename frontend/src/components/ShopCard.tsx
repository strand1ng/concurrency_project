import { useNavigate } from 'react-router-dom';
import { Card, Image } from 'antd-mobile';
import { StarFilled, StarOutlined, EnvironmentOutlined } from '@ant-design/icons';
import type { Shop } from '../types';
import { formatScore, formatPrice, splitImages, getImageUrl } from '../utils/format';

const MAX_STARS = 5;

function renderStars(score: number) {
  const rating = parseFloat(formatScore(score));
  const fullStars = Math.floor(rating);
  const hasHalf = rating - fullStars >= 0.5;
  const stars: React.ReactNode[] = [];

  for (let i = 0; i < MAX_STARS; i++) {
    if (i < fullStars) {
      stars.push(<StarFilled key={i} style={{ color: '#ffba00', fontSize: 14 }} />);
    } else if (i === fullStars && hasHalf) {
      stars.push(<StarFilled key={i} style={{ color: '#ffba00', fontSize: 14, opacity: 0.5 }} />);
    } else {
      stars.push(<StarOutlined key={i} style={{ color: '#ddd', fontSize: 14 }} />);
    }
  }
  return stars;
}

export default function ShopCard({ shop }: { shop: Shop }) {
  const navigate = useNavigate();
  const images = splitImages(shop.images);
  const coverUrl = images.length > 0 ? getImageUrl(images[0]) : '';

  return (
    <Card
      onClick={() => navigate(`/shop/${shop.id}`)}
      style={{ margin: '8px 12px', borderRadius: 12, overflow: 'hidden', padding: 0 }}
      bodyStyle={{ padding: 0 }}
    >
      <div style={{ display: 'flex', flexDirection: 'column' }}>
        {coverUrl && (
          <Image
            src={coverUrl}
            style={{ width: '100%', height: 160, objectFit: 'cover' }}
            fit="cover"
          />
        )}
        <div style={{ padding: '10px 12px' }}>
          <div style={{ fontSize: 16, fontWeight: 600, marginBottom: 4, color: '#222' }}>
            {shop.name}
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginBottom: 4 }}>
            {renderStars(shop.score)}
            <span style={{ fontSize: 13, color: '#ff6600', fontWeight: 500, marginLeft: 2 }}>
              {formatScore(shop.score)}
            </span>
            <span style={{ color: '#999', fontSize: 12 }}>
              人均 {formatPrice(shop.avgPrice)}
            </span>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span
                style={{
                  fontSize: 11,
                  color: '#fff',
                  backgroundColor: '#ff9500',
                  padding: '1px 6px',
                  borderRadius: 3,
                }}
              >
                {shop.area}
              </span>
              {shop.distance != null && (
                <span style={{ fontSize: 12, color: '#999', display: 'flex', alignItems: 'center', gap: 2 }}>
                  <EnvironmentOutlined style={{ fontSize: 12 }} />
                  {shop.distance < 1000
                    ? `${shop.distance}m`
                    : `${(shop.distance / 1000).toFixed(1)}km`}
                </span>
              )}
            </div>
            <span style={{ fontSize: 12, color: '#bbb' }}>
              已售 {shop.sold > 999 ? `${(shop.sold / 1000).toFixed(1)}k` : shop.sold}
            </span>
          </div>
        </div>
      </div>
    </Card>
  );
}
