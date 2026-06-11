import client from './client';
import type { Result, Blog, ScrollResult, UserDTO } from '../types';

export async function getBlogById(id: number): Promise<Result<Blog>> {
  const res = await client.get(`/blog/${id}`);
  return res.data;
}

export async function getHotBlogs(current: number): Promise<Result<Blog[]>> {
  const res = await client.get('/blog/hot', { params: { current } });
  return res.data;
}

export async function getMyBlogs(current: number): Promise<Result<Blog[]>> {
  const res = await client.get('/blog/of/me', { params: { current } });
  return res.data;
}

export async function getUserBlogs(userId: number, current: number): Promise<Result<Blog[]>> {
  const res = await client.get('/blog/of/user', { params: { current, id: userId } });
  return res.data;
}

export async function getBlogOfFollow(lastId: number, offset: number): Promise<Result<ScrollResult>> {
  const res = await client.get('/blog/of/follow_optimzed', {
    params: { lastId, offset },
  });
  return res.data;
}

export async function likeBlog(id: number): Promise<Result> {
  const res = await client.put(`/blog/like/${id}`);
  return res.data;
}

export async function getBlogLikes(id: number): Promise<Result<UserDTO[]>> {
  const res = await client.get(`/blog/likes/${id}`);
  return res.data;
}

export async function saveBlog(blog: Partial<Blog>): Promise<Result> {
  const res = await client.post('/blog', blog);
  return res.data;
}
