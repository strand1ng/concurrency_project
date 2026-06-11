import { Image } from 'antd-mobile';
import { LikeOutlined } from '@ant-design/icons';
import type { BlogComments } from '../types';
import { getImageUrl, formatTime } from '../utils/format';

export default function CommentItem({ comment }: { comment: BlogComments }) {
  return (
    <div
      style={{
        display: 'flex',
        gap: 10,
        padding: '10px 0',
        borderBottom: '1px solid #f5f5f5',
      }}
    >
      {/* Avatar */}
      <Image
        src={getImageUrl(comment.userIcon || '')}
        width={32}
        height={32}
        style={{ borderRadius: '50%', objectFit: 'cover', flexShrink: 0 }}
        fallback={
          <div
            style={{
              width: 32,
              height: 32,
              borderRadius: '50%',
              backgroundColor: '#eee',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              fontSize: 13,
              color: '#999',
              flexShrink: 0,
            }}
          >
            {(comment.userName || '?')[0]}
          </div>
        }
      />

      {/* Content */}
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 4, marginBottom: 4 }}>
          <span style={{ fontSize: 13, fontWeight: 500, color: '#ff6600' }}>
            {comment.userName || '匿名用户'}
          </span>
        </div>
        <div style={{ fontSize: 14, color: '#333', lineHeight: 1.5, wordBreak: 'break-word' }}>
          {comment.content}
        </div>
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            marginTop: 6,
            fontSize: 12,
            color: '#999',
          }}
        >
          <span>{formatTime(comment.createTime)}</span>
          {comment.liked > 0 && (
            <span style={{ display: 'flex', alignItems: 'center', gap: 3 }}>
              <LikeOutlined style={{ fontSize: 12 }} />
              {comment.liked}
            </span>
          )}
        </div>
      </div>
    </div>
  );
}
