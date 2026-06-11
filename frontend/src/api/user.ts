import client from './client';
import type { Result, UserDTO, UserInfo } from '../types';

export async function sendCode(phone: string): Promise<Result> {
  const res = await client.post('/user/code', null, { params: { phone } });
  return res.data;
}

export async function login(phone: string, code: string): Promise<Result<string>> {
  const res = await client.post('/user/login', { phone, code });
  return res.data;
}

export async function getMe(): Promise<Result<UserDTO>> {
  const res = await client.get('/user/me');
  return res.data;
}

export async function getUserById(id: number): Promise<Result<UserDTO>> {
  const res = await client.get(`/user/${id}`);
  return res.data;
}

export async function getUserInfo(id: number): Promise<Result<UserInfo>> {
  const res = await client.get(`/user/info/${id}`);
  return res.data;
}

export async function sign(): Promise<Result> {
  const res = await client.post('/user/sign');
  return res.data;
}

export async function signCount(): Promise<Result<number>> {
  const res = await client.get('/user/sign/count');
  return res.data;
}
