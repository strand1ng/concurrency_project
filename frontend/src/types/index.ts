// --- Entities (match backend exactly) ---

export interface UserDTO {
  id: number;
  nickName: string;
  icon: string;
}

export interface UserInfo {
  userId: number;
  city: string;
  introduce: string;
  fans: number;
  followee: number;
  gender: boolean;
  birthday: string;
  credits: number;
  level: boolean;
}

export interface Shop {
  id: number;
  name: string;
  typeId: number;
  images: string;
  area: string;
  address: string;
  x: number;
  y: number;
  avgPrice: number;
  sold: number;
  comments: number;
  score: number;
  openHours: string;
  createTime: string;
  updateTime: string;
  distance?: number;
}

export interface ShopType {
  id: number;
  name: string;
  icon: string;
  sort: number;
}

export interface Blog {
  id: number;
  shopId: number;
  userId: number;
  icon?: string;
  name?: string;
  isLike?: boolean;
  title: string;
  images: string;
  content: string;
  liked: number;
  comments: number;
  createTime: string;
  updateTime: string;
}

export interface BlogComments {
  id: number;
  userId: number;
  blogId: number;
  parentId: number;
  answerId: number;
  content: string;
  liked: number;
  status: boolean;
  createTime: string;
  userName?: string;
  userIcon?: string;
}

export interface Voucher {
  id: number;
  shopId: number;
  title: string;
  subTitle: string;
  rules: string;
  payValue: number;
  actualValue: number;
  type: number;
  status: number;
  stock?: number;
  beginTime?: string;
  endTime?: string;
  createTime: string;
  updateTime: string;
}

export interface VoucherOrder {
  id: number;
  userId: number;
  voucherId: number;
  payType: number;
  status: number;
  createTime: string;
  payTime?: string;
  useTime?: string;
  refundTime?: string;
}

export interface ScrollResult {
  list: Blog[];
  minTime: number;
  offset: number;
}

// --- API ---

export interface Result<T = unknown> {
  success: boolean;
  errorMsg?: string;
  data?: T;
  total?: number;
}

// --- Local Types ---

export interface OrderRecord {
  orderId: number;
  voucherId: number;
  voucherTitle: string;
  actualValue: number;
  payValue: number;
  status: number;
  createTime: string;
}

export const ORDER_STATUS_MAP: Record<number, string> = {
  1: '未支付',
  2: '已支付',
  3: '已核销',
  4: '已取消',
  5: '退款中',
  6: '已退款',
};
