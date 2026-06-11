import client from './client';
import type { Result, UserDTO } from '../types';

export async function follow(userId: number, isFollow: boolean): Promise<Result> {
  const res = await client.put(`/follow/${userId}/${isFollow}`);
  return res.data;
}

export async function isFollow(userId: number): Promise<Result<boolean>> {
  const res = await client.get(`/follow/or/not/${userId}`);
  return res.data;
}

export async function followCommons(userId: number): Promise<Result<UserDTO[]>> {
  const res = await client.get(`/follow/common/${userId}`);
  return res.data;
}
