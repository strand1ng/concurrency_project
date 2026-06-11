# Hmdp Frontend Design Spec

## Summary

Production-grade React SPA for the Hmdp (点评-style) platform. C-end consumer-facing mobile web app covering shop browsing with Geo search, flash-sale voucher purchasing, blog posting with likes/comments, user follow system, feed streaming, and sign-in.

- **Stack**: React 18 + TypeScript + Vite + Ant Design Mobile + Zustand + Axios
- **Target**: Mobile Web (responsive, mobile-first)
- **Backend**: Spring Boot on port 8081, token-based auth (`authorization` header)

## Route Architecture

```
/login              → 登录页（手机号 + 验证码）
/                   → 首页（分类导航 + 热门商铺 + 热门笔记）
/shop/:id           → 商铺详情（信息 + 优惠券 + 探店笔记）
/shop/search        → 商铺搜索（名称关键词）
/shop/type/:typeId  → 按类型浏览商铺（可切换距离排序）
/blog/:id           → 笔记详情（内容 + 点赞 + 评论）
/blog/hot           → 热门笔记
/publish            → 发布探店笔记
/feed               → 关注动态 Feed 流
/user/:id           → 他人主页（用户信息 + 笔记列表）
/me                  → 个人中心（信息 + 签到 + 我的笔记）
/me/orders           → 我的优惠券订单
```

**TabBar（5 个主 tab）**:
1. 首页 (HomeOutlined)
2. 关注 (HeartOutlined) — Feed 流
3. 发布 (PlusCircleOutlined) — 发布笔记
4. 订单 (TruckOutlined) — 我的订单
5. 我的 (UserOutlined) — 个人中心

## Data Flow

### Auth
```
Login(phone + code) → POST /user/login → token
  → Zustand authStore (token + currentUser) + localStorage persist
  → Axios request interceptor: headers.authorization = token
  → Backend RefreshTokenInterceptor: token → Redis hash → UserDTO → UserHolder
  → Backend LoginInterceptor: UserHolder null → 401
  → Axios response interceptor: 401 → clear token → redirect /login
```

### API Layer (`src/api/`)
- Axios instance: `baseURL` from env, timeout 10s
- Request interceptor: attach token, handle multipart
- Response interceptor: unwrap `Result<T>`, toast on `success=false`, redirect on 401
- Typed functions: one file per domain (`api/user.ts`, `api/shop.ts`, `api/blog.ts`, etc.)

### State Stores (Zustand)
- `useAuthStore`: token, currentUser, isLoggedIn, login(), logout(), fetchMe()
- No global shop/blog state — per-page local state with React Query for caching

## Component Tree

```
App
├── AuthGuard (redirect to /login if no token)
├── TabBarLayout (5 tabs + nested routes)
│   ├── HomePage
│   │   ├── SearchBar
│   │   ├── ShopTypeTabs (horizontal scroll, GET /shop-type/list)
│   │   ├── ShopCard[] (image, name, rating, price, area, distance)
│   │   └── HotBlogCard[]
│   ├── FeedPage
│   │   └── BlogCard[] (scroll-based, GET /blog/of/follow_optimzed)
│   ├── PublishPage
│   │   ├── ImageUploadGrid (max 9, POST /upload/blog)
│   │   ├── RichTextEditor (title + content)
│   │   └── SubmitButton (POST /blog)
│   ├── OrdersPage
│   │   └── OrderCard[] (status badges, coupon info)
│   └── ProfilePage
│       ├── UserInfoHeader (avatar, nickname, stats)
│       ├── SignInCalendar (POST /user/sign, GET /user/sign/count)
│       └── MyBlogList
├── ShopDetailPage
│   ├── ImageCarousel
│   ├── ShopInfo (name, rating/10, avgPrice, openHours, address)
│   ├── VoucherList (GET /voucher/list/{shopId})
│   │   └── VoucherCard (title, payValue, actualValue, countdown/seckill button)
│   └── ShopBlogList
├── BlogDetailPage
│   ├── AuthorHeader (avatar, nickname, follow button)
│   ├── BlogContent (images, text)
│   ├── LikeButton (PUT /blog/like/{id})
│   ├── LikeUsersRow (GET /blog/likes/{id} — top 5 avatars)
│   ├── CommentList (GET /blog-comments/{blogId})
│   └── CommentInput (POST /blog-comments/{blogId})
├── SearchPage
│   ├── SearchInput (GET /shop/of/name)
│   └── ShopCard[]
├── TypeBrowsePage
│   ├── LocationToggle (switch between distance-sorted / default)
│   └── ShopCard[] (GET /shop/of/type)
└── UserPage
    ├── UserInfoHeader
    ├── FollowButton (PUT /follow/{id}/{isFollow})
    ├── CommonFollows (GET /follow/common/{id})
    └── UserBlogList (GET /blog/of/user)
```

## Page → API Mapping

| Page | API Call | Method |
|------|---------|--------|
| Login | `/user/code` | POST |
| Login | `/user/login` | POST |
| Home | `/shop-type/list` | GET |
| Home | `/shop/of/type` | GET |
| Home | `/blog/hot` | GET |
| ShopDetail | `/shop/{id}` | GET |
| ShopDetail | `/voucher/list/{shopId}` | GET |
| ShopSearch | `/shop/of/name` | GET |
| TypeBrowse | `/shop/of/type` | GET |
| BlogDetail | `/blog/{id}` | GET |
| BlogDetail | `/blog/like/{id}` | PUT |
| BlogDetail | `/blog/likes/{id}` | GET |
| BlogDetail | `/blog-comments/{blogId}` | GET, POST |
| HotBlogs | `/blog/hot` | GET |
| Publish | `/upload/blog` | POST (multipart) |
| Publish | `/blog` | POST |
| Feed | `/blog/of/follow_optimzed` | GET |
| UserPage | `/user/{id}` | GET |
| UserPage | `/user/info/{id}` | GET |
| UserPage | `/blog/of/user` | GET |
| UserPage | `/follow/or/not/{id}` | GET |
| UserPage | `/follow/{id}/{isFollow}` | PUT |
| UserPage | `/follow/common/{id}` | GET |
| Profile | `/user/me` | GET |
| Profile | `/user/sign` | POST |
| Profile | `/user/sign/count` | GET |
| Profile | `/blog/of/me` | GET |
| Seckill | `/voucher-order/seckill-kafka/{id}` | POST |
| Profile | Order list — **backend gap** | — |

## Known Backend Gaps & Frontend Handling

1. **No "my orders" list API**: Add `GET /voucher-order/my` on backend OR store order IDs in localStorage on the client side. Frontend will show orders from localStorage with status display.
2. **Logout returns "功能未完成"**: Frontend will clear local token and redirect regardless of backend response.
3. **No user profile update API**: Profile page is read-only; hide edit buttons.
4. **No blog delete API**: Hide delete button.
5. **Image upload returns relative path**: Frontend prefixes with backend base URL (`http://localhost:8081`) for display.
6. **No CORS config on backend**: Add CORS config to backend `MvcConfig` during implementation or use Vite proxy in dev.

## Project Structure

```
frontend/
├── index.html
├── package.json
├── tsconfig.json
├── vite.config.ts
├── src/
│   ├── main.tsx
│   ├── App.tsx
│   ├── api/
│   │   ├── client.ts          # Axios instance + interceptors
│   │   ├── user.ts
│   │   ├── shop.ts
│   │   ├── blog.ts
│   │   ├── comments.ts
│   │   ├── follow.ts
│   │   ├── voucher.ts
│   │   ├── voucherOrder.ts
│   │   └── upload.ts
│   ├── stores/
│   │   └── authStore.ts       # Zustand token + user
│   ├── hooks/
│   │   ├── useAuth.ts         # Auth guard hook
│   │   └── useGeolocation.ts  # Browser geolocation
│   ├── pages/
│   │   ├── LoginPage.tsx
│   │   ├── HomePage.tsx
│   │   ├── ShopDetailPage.tsx
│   │   ├── SearchPage.tsx
│   │   ├── TypeBrowsePage.tsx
│   │   ├── BlogDetailPage.tsx
│   │   ├── HotBlogsPage.tsx
│   │   ├── PublishPage.tsx
│   │   ├── FeedPage.tsx
│   │   ├── UserPage.tsx
│   │   ├── ProfilePage.tsx
│   │   └── OrdersPage.tsx
│   ├── components/
│   │   ├── TabBarLayout.tsx
│   │   ├── AuthGuard.tsx
│   │   ├── ShopCard.tsx
│   │   ├── BlogCard.tsx
│   │   ├── VoucherCard.tsx
│   │   ├── CommentItem.tsx
│   │   ├── ImageCarousel.tsx
│   │   ├── ImageUploadGrid.tsx
│   │   ├── LikeButton.tsx
│   │   ├── FollowButton.tsx
│   │   ├── SearchBar.tsx
│   │   ├── SignInCalendar.tsx
│   │   ├── CountdownTimer.tsx
│   │   └── EmptyState.tsx
│   ├── types/
│   │   └── index.ts           # TypeScript interfaces for all entities
│   └── utils/
│       ├── constants.ts
│       └── format.ts          # Date, price, score formatting
```

## Implementation Plan

### Phase 1: Foundation
1. Scaffold Vite + React + TS project
2. Install deps (antd-mobile, zustand, axios, react-router-dom)
3. Configure Vite proxy to backend (avoid CORS during dev)
4. Set up Axios client with interceptors
5. Set up Zustand auth store
6. Set up router with AuthGuard and TabBarLayout skeleton

### Phase 2: Auth Flow
7. Login page (phone + code form)
8. Auth flow end-to-end (login → store token → guard routes)

### Phase 3: Core Pages
9. Home page (ShopType tabs + hot blogs)
10. Shop detail page
11. Shop type browse page (with geo toggle)
12. Shop search page

### Phase 4: Blog System
13. Blog detail page (content + images + like)
14. Blog comments (list + create)
15. Hot blogs page
16. Publish blog page (upload + rich text)
17. Blog card component (shared)

### Phase 5: Social
18. User page (profile + blogs + follow)
19. Feed page (scroll-based)

### Phase 6: User Features
20. Profile page (me + sign-in)
21. Orders page (with localStorage fallback)

### Phase 7: Polish
22. Empty states, loading skeletons, error boundaries
23. Seckill countdown and interaction
24. Responsive testing and bug fixes
25. Integration testing with real backend

## Backend Changes Needed

Minimal changes to support the frontend properly:

1. **CORS config** in `MvcConfig.java`:
```java
@Override
public void addCorsMappings(CorsRegistry registry) {
    registry.addMapping("/**")
        .allowedOrigins("http://localhost:5173")
        .allowedMethods("*")
        .allowedHeaders("*")
        .allowCredentials(true);
}
```

2. **Static resource mapping** for uploaded images (or serve via controller)
