import client from './client';
import type { Result, BlogComments } from '../types';

export async function getComments(
  blogId: number,
  offset: number = 0,
  limit: number = 10
): Promise<Result<BlogComments[]>> {
  const res = await client.get(`/blog-comments/${blogId}`, {
    params: { offset, limit },
  });
  return res.data;
}

export async function saveComment(
  blogId: number,
  content: string
): Promise<Result> {
  const res = await client.post(`/blog-comments/${blogId}`, {
    content,
  });
  return res.data;
}
