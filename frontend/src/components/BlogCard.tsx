import { useNavigate } from 'react-router-dom';
import { Image } from 'antd-mobile';
import { HeartOutlined, MessageOutlined } from '@ant-design/icons';
import type { Blog } from '../types';
import { splitImages, getImageUrl, formatTime } from '../utils/format';

export default function BlogCard({ blog }: { blog: Blog }) {
  const navigate = useNavigate();
  const images = splitImages(blog.images);
  const preview = blog.content.length > 100 ? blog.content.slice(0, 100) + '...' : blog.content;

  return (
    <div
      onClick={() => navigate(`/blog/${blog.id}`)}
      style={{
        margin: '8px 12px',
        padding: 14,
        borderRadius: 12,
        backgroundColor: '#fff',
        boxShadow: '0 1px 4px rgba(0,0,0,0.06)',
        cursor: 'pointer',
      }}
    >
      {/* Author row */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 10 }}>
        <Image
          src={getImageUrl(blog.icon || '')}
          width={36}
          height={36}
          style={{ borderRadius: '50%', objectFit: 'cover' }}
          fallback={
            <div
              style={{
                width: 36,
                height: 36,
                borderRadius: '50%',
                backgroundColor: '#eee',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontSize: 14,
                color: '#999',
              }}
            >
              {(blog.name || '?')[0]}
            </div>
          }
        />
        <span style={{ fontSize: 14, fontWeight: 500, color: '#333' }}>
          {blog.name || '未知用户'}
        </span>
      </div>

      {/* Title */}
      {blog.title && (
        <div style={{ fontSize: 16, fontWeight: 600, color: '#111', marginBottom: 8 }}>
          {blog.title}
        </div>
      )}

      {/* Content preview */}
      <div style={{ fontSize: 14, color: '#555', lineHeight: 1.6, marginBottom: 8 }}>
        {preview}
      </div>

      {/* Thumbnail */}
      {images.length > 0 && (
        <Image
          src={getImageUrl(images[0])}
          width="100%"
          height={160}
          fit="cover"
          style={{ borderRadius: 8, marginBottom: 8 }}
        />
      )}

      {/* Bottom row */}
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          fontSize: 13,
          color: '#999',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
          <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
            <HeartOutlined /> {blog.liked || 0}
          </span>
          <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
            <MessageOutlined /> {blog.comments || 0}
          </span>
        </div>
        <span>{formatTime(blog.createTime)}</span>
      </div>
    </div>
  );
}
