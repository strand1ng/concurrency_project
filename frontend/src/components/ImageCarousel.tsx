import { useState } from 'react';
import { ImageViewer, Image } from 'antd-mobile';
import { getImageUrl } from '../utils/format';

export default function ImageCarousel({ images }: { images: string[] }) {
  const [viewerVisible, setViewerVisible] = useState(false);
  const [currentIndex, setCurrentIndex] = useState(0);

  if (!images || images.length === 0) return null;

  const urls = images.map(getImageUrl);

  return (
    <>
      <div
        style={{
          display: 'flex',
          overflowX: 'auto',
          gap: 8,
          padding: '0 12px',
          scrollSnapType: 'x mandatory',
          WebkitOverflowScrolling: 'touch',
        }}
      >
        {urls.map((url, i) => (
          <Image
            key={i}
            src={url}
            width={200}
            height={150}
            fit="cover"
            style={{
              borderRadius: 8,
              flexShrink: 0,
              scrollSnapAlign: 'start',
              cursor: 'pointer',
            }}
            onClick={() => {
              setCurrentIndex(i);
              setViewerVisible(true);
            }}
          />
        ))}
      </div>

      <ImageViewer
        image={urls[currentIndex]}
        visible={viewerVisible}
        onClose={() => setViewerVisible(false)}
        renderFooter={() => (
          <div
            style={{
              textAlign: 'center',
              color: '#fff',
              fontSize: 14,
              padding: '12px 0',
            }}
          >
            {currentIndex + 1} / {urls.length}
          </div>
        )}
      />
    </>
  );
}
