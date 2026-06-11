import { useRef } from 'react';
import { Image, Toast } from 'antd-mobile';
import { PlusOutlined, CloseOutlined } from '@ant-design/icons';
import { uploadImage } from '../api/upload';
import { getImageUrl } from '../utils/format';

const MAX_IMAGES = 9;

export default function ImageUploadGrid({
  images,
  onChange,
}: {
  images: string[];
  onChange: (images: string[]) => void;
}) {
  const inputRef = useRef<HTMLInputElement>(null);

  const handleFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const files = e.target.files;
    if (!files || files.length === 0) return;

    const remaining = MAX_IMAGES - images.length;
    if (remaining <= 0) {
      Toast.show({ content: `最多上传 ${MAX_IMAGES} 张图片` });
      return;
    }

    const filesToUpload = Array.from(files).slice(0, remaining);

    for (const file of filesToUpload) {
      try {
        const result = await uploadImage(file);
        if (result.success && result.data) {
          images = [...images, result.data];
          onChange(images);
        } else {
          Toast.show({ content: result.errorMsg || '上传失败' });
        }
      } catch (err: unknown) {
        const message = err instanceof Error ? err.message : '上传失败';
        Toast.show({ content: message });
      }
    }

    // Reset input so the same file can be re-selected
    if (inputRef.current) {
      inputRef.current.value = '';
    }
  };

  const removeImage = (index: number) => {
    const updated = images.filter((_, i) => i !== index);
    onChange(updated);
  };

  const canAdd = images.length < MAX_IMAGES;

  return (
    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
      {/* Uploaded thumbnails */}
      {images.map((img, i) => (
        <div
          key={i}
          style={{
            position: 'relative',
            width: 80,
            height: 80,
            borderRadius: 6,
            overflow: 'hidden',
          }}
        >
          <Image src={getImageUrl(img)} width={80} height={80} fit="cover" />
          <div
            onClick={() => removeImage(i)}
            style={{
              position: 'absolute',
              top: 2,
              right: 2,
              width: 20,
              height: 20,
              borderRadius: '50%',
              backgroundColor: 'rgba(0,0,0,0.5)',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
            }}
          >
            <CloseOutlined style={{ color: '#fff', fontSize: 12 }} />
          </div>
        </div>
      ))}

      {/* Add button */}
      {canAdd && (
        <div
          onClick={() => inputRef.current?.click()}
          style={{
            width: 80,
            height: 80,
            borderRadius: 6,
            border: '1.5px dashed #ccc',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            cursor: 'pointer',
            backgroundColor: '#fafafa',
          }}
        >
          <PlusOutlined style={{ fontSize: 24, color: '#bbb' }} />
        </div>
      )}

      <input
        ref={inputRef}
        type="file"
        accept="image/*"
        multiple
        style={{ display: 'none' }}
        onChange={handleFileChange}
      />
    </div>
  );
}
