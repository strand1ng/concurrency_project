import client from './client';
import type { Result } from '../types';

export async function seckillVoucher(voucherId: number): Promise<Result<number>> {
  const res = await client.post(`/voucher-order/seckill/${voucherId}`);
  return res.data;
}

export async function seckillVoucherKafka(voucherId: number): Promise<Result<number>> {
  const res = await client.post(`/voucher-order/seckill-kafka/${voucherId}`);
  return res.data;
}
