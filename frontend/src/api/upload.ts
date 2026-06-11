import client from './client';
import type { Result } from '../types';

export async function uploadImage(file: File): Promise<Result<string>> {
  const formData = new FormData();
  formData.append('file', file);
  const res = await client.post('/upload/blog', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  });
  return res.data;
}
