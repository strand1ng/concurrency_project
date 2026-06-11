import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { TabBar } from 'antd-mobile';
import { AppOutline, HeartOutline, AddCircleOutline, TruckOutline, UserOutline } from 'antd-mobile-icons';
import AuthGuard from './AuthGuard';

const tabs = [
  { key: '/', title: '首页', icon: <AppOutline /> },
  { key: '/feed', title: '关注', icon: <HeartOutline /> },
  { key: '/publish', title: '发布', icon: <AddCircleOutline /> },
  { key: '/orders', title: '订单', icon: <TruckOutline /> },
  { key: '/me', title: '我的', icon: <UserOutline /> },
];

export default function TabBarLayout() {
  const location = useLocation();
  const navigate = useNavigate();
  const currentPath = '/' + location.pathname.split('/')[1] || '/';

  if (!tabs.find((t) => t.key === currentPath) && currentPath !== '/') {
    return (
      <AuthGuard>
        <Outlet />
      </AuthGuard>
    );
  }

  return (
    <div style={{ paddingBottom: 50, minHeight: '100vh' }}>
      <AuthGuard>
        <Outlet />
      </AuthGuard>
      <div style={{ position: 'fixed', bottom: 0, left: 0, right: 0, background: '#fff', borderTop: '1px solid #eee', zIndex: 100 }}>
        <TabBar activeKey={currentPath} onChange={(key) => navigate(key)}>
          {tabs.map((tab) => (
            <TabBar.Item key={tab.key} icon={tab.icon} title={tab.title} />
          ))}
        </TabBar>
      </div>
    </div>
  );
}
