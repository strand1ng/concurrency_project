export function formatScore(score: number): string {
  return (score / 10).toFixed(1);
}

export function formatPrice(value: number): string {
  return (value / 100).toFixed(2);
}

export function formatTime(dateStr: string): string {
  if (!dateStr) return '';
  const d = new Date(dateStr);
  const now = new Date();
  const diff = now.getTime() - d.getTime();
  const min = 60 * 1000;
  const hour = 60 * min;
  const day = 24 * hour;

  if (diff < min) return '刚刚';
  if (diff < hour) return `${Math.floor(diff / min)}分钟前`;
  if (diff < day) return `${Math.floor(diff / hour)}小时前`;
  if (diff < 3 * day) return `${Math.floor(diff / day)}天前`;
  return d.toLocaleDateString('zh-CN');
}

export function splitImages(images: string): string[] {
  if (!images) return [];
  return images.split(',').filter(Boolean);
}

export function getImageUrl(filename: string): string {
  if (!filename) return '';
  if (filename.startsWith('http')) return filename;
  return `http://localhost:8081${filename}`;
}
