import { SearchBar as AntdSearchBar } from 'antd-mobile';

interface SearchBarProps {
  placeholder?: string;
  onSearch: (keyword: string) => void;
}

export default function SearchBar({ placeholder = '搜索...', onSearch }: SearchBarProps) {
  return (
    <div style={{ padding: '8px 12px', backgroundColor: '#fff' }}>
      <AntdSearchBar
        placeholder={placeholder}
        onSearch={onSearch}
        style={{
          '--background': '#f5f5f5',
          '--border-radius': '20px',
          '--placeholder-color': '#bbb',
        }}
      />
    </div>
  );
}
