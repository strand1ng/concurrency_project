import client from './client';
import type { Result, Voucher } from '../types';

export async function getVouchersByShop(shopId: number): Promise<Result<Voucher[]>> {
  const res = await client.get(`/voucher/list/${shopId}`);
  return res.data;
}
