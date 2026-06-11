import { useEffect, useState, useCallback } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { NavBar, Button, Input, Toast, SpinLoading, Avatar, Divider } from 'antd-mobile';
import type { Blog, BlogComments, UserDTO } from '../types';
import { getBlogById, getBlogLikes } from '../api/blog';
import { getComments, saveComment } from '../api/comments';
import { splitImages, getImageUrl, formatTime } from '../utils/format';
import { useAuthStore } from '../stores/authStore';
import ImageCarousel from '../components/ImageCarousel';
import LikeButton from '../components/LikeButton';
import FollowButton from '../components/FollowButton';
import CommentItem from '../components/CommentItem';
import EmptyState from '../components/EmptyState';

const COMMENT_PAGE_SIZE = 10;

export default function BlogDetailPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const currentUser = useAuthStore((s) => s.currentUser);

  const [blog, setBlog] = useState<Blog | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [likeUsers, setLikeUsers] = useState<UserDTO[]>([]);
  const [totalLikes, setTotalLikes] = useState(0);

  const [comments, setComments] = useState<BlogComments[]>([]);
  const [commentOffset, setCommentOffset] = useState(0);
  const [hasMoreComments, setHasMoreComments] = useState(true);
  const [commentsLoading, setCommentsLoading] = useState(false);

  const [commentText, setCommentText] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const blogId = Number(id);

  const loadBlog = useCallback(async () => {
    try {
      const res = await getBlogById(blogId);
      if (res.success && res.data) {
        setBlog(res.data);
      }
    } catch {
      setError('笔记不存在或已被删除');
    } finally {
      setLoading(false);
    }
  }, [blogId]);

  const loadLikes = useCallback(async () => {
    try {
      const res = await getBlogLikes(blogId);
      if (res.success && res.data) {
        setTotalLikes(res.data.length);
        setLikeUsers(res.data.slice(0, 5));
      }
    } catch {
      // silently ignore
    }
  }, [blogId]);

  const loadComments = useCallback(
    async (offsetVal: number, append: boolean) => {
      if (commentsLoading) return;
      setCommentsLoading(true);
      try {
        const res = await getComments(blogId, offsetVal, COMMENT_PAGE_SIZE);
        if (res.success && res.data) {
          if (append) {
            setComments((prev) => [...prev, ...res.data!]);
          } else {
            setComments(res.data);
          }
          setCommentOffset(offsetVal + res.data.length);
          setHasMoreComments(res.data.length === COMMENT_PAGE_SIZE);
        } else {
          setHasMoreComments(false);
        }
      } catch {
        Toast.show({ icon: 'fail', content: '加载评论失败' });
      } finally {
        setCommentsLoading(false);
      }
    },
    [blogId, commentsLoading],
  );

  useEffect(() => {
    if (!id || isNaN(blogId)) {
      setError('无效的笔记ID');
      setLoading(false);
      return;
    }
    loadBlog();
    loadLikes();
    loadComments(0, false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id]);

  const handleSubmitComment = async () => {
    const text = commentText.trim();
    if (!text) return;
    if (!currentUser) {
      Toast.show({ icon: 'fail', content: '请先登录' });
      navigate('/login');
      return;
    }
    setSubmitting(true);
    try {
      await saveComment(blogId, text);
      Toast.show({ icon: 'success', content: '评论成功' });
      setCommentText('');
      loadComments(0, false);
      loadBlog();
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : '评论失败';
      Toast.show({ icon: 'fail', content: msg });
    } finally {
      setSubmitting(false);
    }
  };

  const handleBlogChange = () => {
    loadBlog();
    loadLikes();
  };

  if (loading) {
    return (
      <div
        style={{
          display: 'flex',
          justifyContent: 'center',
          alignItems: 'center',
          minHeight: '100vh',
        }}
      >
        <SpinLoading color="primary" style={{ '--size': '36px' }} />
      </div>
    );
  }

  if (error || !blog) {
    return (
      <div>
        <NavBar onBack={() => navigate(-1)}>笔记详情</NavBar>
        <EmptyState description={error || '笔记不存在'} />
      </div>
    );
  }

  const images = splitImages(blog.images).map(getImageUrl);
  const isOwner = currentUser?.id === blog.userId;

  return (
    <div style={{ paddingBottom: 60, minHeight: '100vh', background: '#f5f5f5' }}>
      <NavBar onBack={() => navigate(-1)}>笔记详情</NavBar>

      {/* Author */}
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          padding: '12px 16px',
          background: '#fff',
        }}
      >
        <Avatar src={getImageUrl(blog.icon || '')} style={{ '--size': '40px' }} />
        <span style={{ marginLeft: 10, fontSize: 15, fontWeight: 500, flex: 1 }}>
          {blog.name || `用户${blog.userId}`}
        </span>
        {!isOwner && <FollowButton userId={blog.userId} initialIsFollowed={false} />}
      </div>

      {/* Images */}
      {images.length > 0 && <ImageCarousel images={images} />}

      {/* Content */}
      <div style={{ padding: '16px', background: '#fff', marginTop: 8 }}>
        <h2 style={{ fontSize: 18, fontWeight: 600, margin: '0 0 12px', color: '#222' }}>
          {blog.title}
        </h2>
        <div
          style={{
            fontSize: 15,
            lineHeight: 1.7,
            color: '#333',
            whiteSpace: 'pre-wrap',
            wordBreak: 'break-word',
          }}
        >
          {blog.content}
        </div>
        <div style={{ fontSize: 12, color: '#999', marginTop: 12 }}>
          {formatTime(blog.createTime)}
        </div>
      </div>

      {/* Like Users */}
      <div style={{ padding: '12px 16px', background: '#fff', marginTop: 8 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontSize: 13, color: '#666' }}>
            {totalLikes > 0 ? `共 ${totalLikes} 人点赞` : '暂无点赞'}
          </span>
          {likeUsers.length > 0 && (
            <div style={{ display: 'flex', gap: 4 }}>
              {likeUsers.map((user) => (
                <Avatar
                  key={user.id}
                  src={getImageUrl(user.icon)}
                  style={{ '--size': '28px' }}
                />
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Comments */}
      <div style={{ marginTop: 8, background: '#fff' }}>
        <div
          style={{
            padding: '12px 16px',
            fontSize: 15,
            fontWeight: 600,
            borderBottom: '1px solid #f0f0f0',
            color: '#222',
          }}
        >
          评论 {blog.comments > 0 ? `(${blog.comments})` : ''}
        </div>

        {comments.length === 0 && !commentsLoading ? (
          <EmptyState description="暂无评论，来说两句吧" />
        ) : (
          <>
            {comments.map((c) => (
              <CommentItem key={c.id} comment={c} />
            ))}
            {hasMoreComments && (
              <div style={{ textAlign: 'center', padding: '12px 0' }}>
                <Button
                  fill="none"
                  size="small"
                  loading={commentsLoading}
                  onClick={() => loadComments(commentOffset, true)}
                  style={{ color: '#1677ff', fontSize: 13 }}
                >
                  加载更多评论
                </Button>
              </div>
            )}
            {!hasMoreComments && comments.length > 0 && (
              <div
                style={{
                  textAlign: 'center',
                  padding: '12px 0',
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

      <Divider style={{ margin: 0 }} />

      {/* Bottom Action Bar */}
      <div
        style={{
          position: 'fixed',
          bottom: 0,
          left: 0,
          right: 0,
          background: '#fff',
          borderTop: '1px solid #eee',
          display: 'flex',
          alignItems: 'center',
          padding: '8px 12px',
          gap: 8,
          zIndex: 100,
        }}
      >
        <LikeButton
          blogId={blog.id}
          liked={blog.isLike ?? false}
          count={blog.liked}
          onChange={handleBlogChange}
        />
        <Input
          placeholder="说点什么..."
          value={commentText}
          onChange={setCommentText}
          style={{ flex: 1, '--font-size': '14px' }}
          onEnterPress={handleSubmitComment}
        />
        <Button
          color="primary"
          size="small"
          loading={submitting}
          onClick={handleSubmitComment}
          disabled={!commentText.trim()}
        >
          发送
        </Button>
      </div>
    </div>
  );
}
