import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import TabBarLayout from './components/TabBarLayout';
import LoginPage from './pages/LoginPage';
import HomePage from './pages/HomePage';
import ShopDetailPage from './pages/ShopDetailPage';
import SearchPage from './pages/SearchPage';
import TypeBrowsePage from './pages/TypeBrowsePage';
import BlogDetailPage from './pages/BlogDetailPage';
import HotBlogsPage from './pages/HotBlogsPage';
import PublishPage from './pages/PublishPage';
import FeedPage from './pages/FeedPage';
import UserPage from './pages/UserPage';
import ProfilePage from './pages/ProfilePage';
import OrdersPage from './pages/OrdersPage';

function App() {
  return (
    <BrowserRouter>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/" element={<TabBarLayout />}>
          <Route index element={<HomePage />} />
          <Route path="feed" element={<FeedPage />} />
          <Route path="publish" element={<PublishPage />} />
          <Route path="orders" element={<OrdersPage />} />
          <Route path="me" element={<ProfilePage />} />
        </Route>
        <Route path="/shop/:id" element={<ShopDetailPage />} />
        <Route path="/shop/search" element={<SearchPage />} />
        <Route path="/shop/type/:typeId" element={<TypeBrowsePage />} />
        <Route path="/blog/:id" element={<BlogDetailPage />} />
        <Route path="/blog/hot" element={<HotBlogsPage />} />
        <Route path="/user/:id" element={<UserPage />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
    </BrowserRouter>
  );
}

export default App;
