import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { Bell } from 'lucide-react';
import apiClient from '@/api/client';

/**
 * 顶栏通知铃铛（E3）：未读数 30 秒轮询，点击进入通知中心。
 */
export function NotificationBell() {
  const { data } = useQuery({
    queryKey: ['messages-unread'],
    queryFn: () => apiClient.get<{ unread: number }>('/messages/unread-count'),
    refetchInterval: 30_000,
    staleTime: 10_000,
    retry: false,
  });
  const unread = data?.unread ?? 0;

  return (
    <Link
      to="/messages"
      aria-label="通知中心"
      title={`通知中心${unread > 0 ? `（${unread} 条未读）` : ''}`}
      style={{
        position: 'relative',
        textDecoration: 'none',
        width: 36,
        height: 36,
        borderRadius: '50%',
        display: 'inline-flex',
        alignItems: 'center',
        justifyContent: 'center',
        color: 'var(--color-text-secondary)',
        background: 'transparent',
        transition: 'background-color 150ms ease',
      }}
      onMouseEnter={(e) => { (e.currentTarget as HTMLElement).style.background = '#f1f5f9'; }}
      onMouseLeave={(e) => { (e.currentTarget as HTMLElement).style.background = 'transparent'; }}
    >
      <Bell size={19} strokeWidth={1.8} />
      {unread > 0 && (
        <span
          style={{
            position: 'absolute',
            top: 2,
            right: 0,
            minWidth: 16,
            height: 16,
            padding: '0 4px',
            borderRadius: 8,
            background: '#ef4444',
            color: '#ffffff',
            fontSize: 10,
            lineHeight: '16px',
            textAlign: 'center',
            fontWeight: 600,
            border: '2px solid #ffffff',
            boxSizing: 'content-box',
          }}
        >
          {unread > 99 ? '99+' : unread}
        </span>
      )}
    </Link>
  );
}
