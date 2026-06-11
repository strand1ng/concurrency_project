import axios from 'axios';
import { BASE_URL } from '../utils/constants';
import type { Result } from '../types';

const client = axios.create({
  baseURL: BASE_URL,
  timeout: 10000,
});

client.interceptors.request.use((config) => {
  const token = localStorage.getItem('token');
  if (token) {
    config.headers.authorization = token;
  }
  return config;
});

client.interceptors.response.use(
  (response) => {
    const result = response.data as Result;
    if (result.success === false) {
      return Promise.reject(new Error(result.errorMsg || '请求失败'));
    }
    return response;
  },
  (error) => {
    if (error.response?.status === 401) {
      localStorage.removeItem('token');
      localStorage.removeItem('currentUser');
      window.location.href = '/login';
    }
    return Promise.reject(error);
  }
);

export default client;
