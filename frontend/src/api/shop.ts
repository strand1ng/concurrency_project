import client from './client';
import type { Result, Shop, ShopType } from '../types';

export async function getShopById(id: number): Promise<Result<Shop>> {
  const res = await client.get(`/shop/${id}`);
  return res.data;
}

export async function getShopTypes(): Promise<Result<ShopType[]>> {
  const res = await client.get('/shop-type/list');
  return res.data;
}

export async function queryShopByType(
  typeId: number,
  current: number,
  x?: number,
  y?: number
): Promise<Result<Shop[]>> {
  const res = await client.get('/shop/of/type', {
    params: { typeId, current, x, y },
  });
  return res.data;
}

export async function queryShopByName(
  name: string,
  current: number
): Promise<Result<Shop[]>> {
  const res = await client.get('/shop/of/name', {
    params: { name, current },
  });
  return res.data;
}
