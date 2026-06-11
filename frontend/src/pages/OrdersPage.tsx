import { useState, useEffect } from 'react';
import { Card, Badge } from 'antd-mobile';
import { formatPrice, formatTime } from '../utils/format';
import type { OrderRecord } from '../types';
import { ORDER_STATUS_MAP } from '../types';
import EmptyState from '../components/EmptyState';

const ORDERS_KEY = 'myOrders';

export function getMyOrders(): OrderRecord[] {
  try {
    const raw = localStorage.getItem(ORDERS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed;
  } catch {
    return [];
  }
}

export function addMyOrder(order: OrderRecord): void {
  const orders = getMyOrders();
  orders.unshift(order);
  localStorage.setItem(ORDERS_KEY, JSON.stringify(orders));
}

const statusBadgeStyle: Record<number, React.CSSProperties> = {
  1: { background: '#fff7e6', color: '#fa8c16', border: '1px solid #ffd591' },
  2: { background: '#f6ffed', color: '#52c41a', border: '1px solid #b7eb8f' },
  3: { background: '#e6f7ff', color: '#1890ff', border: '1px solid #91d5ff' },
  4: { background: '#f5f5f5', color: '#999', border: '1px solid #d9d9d9' },
  5: { background: '#fff0f6', color: '#eb2f96', border: '1px solid #ffadd2' },
  6: { background: '#f5f5f5', color: '#666', border: '1px solid #d9d9d9' },
};

function OrdersPage() {
  const [orders, setOrders] = useState<OrderRecord[]>([]);

  useEffect(() => {
    setOrders(getMyOrders());
  }, []);

  return (
    <div style={{ minHeight: '100vh', background: '#f5f5f5' }}>
      {/* Title */}
      <div
        style={{
          background: '#fff',
          padding: '16px',
          borderBottom: '1px solid #eee',
          position: 'sticky',
          top: 0,
          zIndex: 10,
        }}
      >
        <h2 style={{ margin: 0, fontSize: 18, fontWeight: 600, textAlign: 'center' }}>
          我的订单
        </h2>
      </div>

      {/* Note */}
      <div
        style={{
          background: '#fffbe6',
          color: '#ad6800',
          fontSize: 12,
          textAlign: 'center',
          padding: '8px 16px',
          borderBottom: '1px solid #ffe58f',
        }}
      >
        状态更新需联系商家
      </div>

      {/* Order list */}
      <div style={{ padding: '12px 16px' }}>
        {orders.length === 0 ? (
          <EmptyState description="暂无订单" />
        ) : (
          orders.map((order) => {
            const statusText = ORDER_STATUS_MAP[order.status] || '未知';
            const badgeStyle = statusBadgeStyle[order.status] || statusBadgeStyle[4];

            return (
              <Card
                key={order.orderId}
                style={{
                  marginBottom: 12,
                  borderRadius: 12,
                  overflow: 'hidden',
                }}
              >
                <div style={{ padding: '4px 0' }}>
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      marginBottom: 10,
                    }}
                  >
                    <span style={{ fontSize: 13, color: '#999' }}>
                      订单号：{order.orderId}
                    </span>
                    <Badge
                      content={statusText}
                      style={{
                        ...badgeStyle,
                        borderRadius: 4,
                        padding: '2px 8px',
                        fontSize: 12,
                      }}
                    />
                  </div>

                  <div
                    style={{
                      fontSize: 16,
                      fontWeight: 600,
                      color: '#222',
                      marginBottom: 8,
                    }}
                  >
                    {order.voucherTitle}
                  </div>

                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                    }}
                  >
                    <div>
                      <span style={{ fontSize: 18, fontWeight: 700, color: '#ff4d4f' }}>
                        {formatPrice(order.payValue)}
                      </span>
                      {order.actualValue > order.payValue && (
                        <span
                          style={{
                            fontSize: 13,
                            color: '#999',
                            textDecoration: 'line-through',
                            marginLeft: 8,
                          }}
                        >
                          {formatPrice(order.actualValue)}
                        </span>
                      )}
                    </div>
                    <span style={{ fontSize: 12, color: '#bbb' }}>
                      {formatTime(order.createTime)}
                    </span>
                  </div>
                </div>
              </Card>
            );
          })
        )}
      </div>
    </div>
  );
}

export default OrdersPage;
