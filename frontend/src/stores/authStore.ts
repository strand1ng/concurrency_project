import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { UserDTO } from '../types';
import client from '../api/client';

interface AuthState {
  token: string | null;
  currentUser: UserDTO | null;
  setToken: (token: string) => void;
  setUser: (user: UserDTO) => void;
  logout: () => void;
  fetchMe: () => Promise<void>;
  isLoggedIn: () => boolean;
}

export const useAuthStore = create<AuthState>()(
  persist(
    (set, get) => ({
      token: null,
      currentUser: null,

      setToken: (token: string) => {
        localStorage.setItem('token', token);
        set({ token });
      },

      setUser: (user: UserDTO) => {
        localStorage.setItem('currentUser', JSON.stringify(user));
        set({ currentUser: user });
      },

      logout: () => {
        localStorage.removeItem('token');
        localStorage.removeItem('currentUser');
        set({ token: null, currentUser: null });
      },

      fetchMe: async () => {
        try {
          const res = await client.get('/user/me');
          if (res.data?.success && res.data.data) {
            get().setUser(res.data.data);
          }
        } catch {
          // not logged in
        }
      },

      isLoggedIn: () => !!get().token,
    }),
    {
      name: 'auth-storage',
      partialize: (state) => ({ token: state.token, currentUser: state.currentUser }),
    }
  )
);
