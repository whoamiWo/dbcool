/**
 * PHASE 4.2 覆盖率补测：pages/AclEditor.tsx
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AclEditorPage } from './AclEditor';

vi.mock('@/api/client', () => ({
  default: { get: vi.fn(), post: vi.fn(), delete: vi.fn() },
}));

import apiClient from '@/api/client';

function renderView(roleId?: string) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter initialEntries={[roleId ? `/admin/acl?roleId=${roleId}` : '/admin/acl']}>
        <Routes>
          <Route path="/admin/acl" element={<AclEditorPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
});

describe('AclEditorPage', () => {
  it('无 roleId 参数时显示引导提示', () => {
    renderView();
    expect(screen.getByText(/选择一个角色/i)).toBeInTheDocument();
  });

  it('有 roleId 时显示角色名称', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>)
      .mockResolvedValueOnce([{ id: 'r1', name: 'Admin' }])
      .mockResolvedValueOnce([]);

    renderView('r1');
    await waitFor(() => {
      expect(screen.getByText('🔐 权限配置 — 角色 Admin')).toBeInTheDocument();
    });
  });

  it('创建 FIELD 类型策略调用 POST', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>)
      .mockResolvedValueOnce([{ id: 'r1', name: 'Admin' }])
      .mockResolvedValueOnce([]);
    (apiClient.post as ReturnType<typeof vi.fn>).mockResolvedValue({ id: 'p1' });

    renderView('r1');
    await waitFor(() => expect(screen.getByText('🔐 权限配置 — 角色 Admin')).toBeInTheDocument());
    
    fireEvent.change(screen.getByLabelText('策略类型'), { target: { value: 'FIELD' } });
    const addBtn = screen.getByRole('button', { name: /添加/i });
    fireEvent.click(addBtn);
    
    await waitFor(() => {
      expect(apiClient.post).toHaveBeenCalledWith('/admin/acl', expect.objectContaining({
        roleId: 'r1',
        type: 'FIELD',
      }));
    });
  });

  it('支持从集合列表选择业务表并配置数据范围 (SELF)', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>).mockImplementation((url: string) => {
      if (url === '/admin/roles') return Promise.resolve([{ id: 'r1', name: 'Admin' }]);
      if (url.startsWith('/admin/acl')) return Promise.resolve([]);
      return Promise.resolve([{ name: 'customer' }, { name: 'expense', title: '报销单' }]);
    });
    (apiClient.post as ReturnType<typeof vi.fn>).mockResolvedValue({ id: 'p1' });

    renderView('r1');
    await waitFor(() => expect(screen.getByText('expense — 报销单')).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText('授权对象'), { target: { value: 'expense' } });
    fireEvent.change(screen.getByLabelText('数据范围'), { target: { value: 'SELF' } });

    fireEvent.click(screen.getByRole('button', { name: /添加/i }));

    await waitFor(() => {
      expect(apiClient.post).toHaveBeenCalledWith('/admin/acl', expect.objectContaining({
        roleId: 'r1',
        type: 'ACTION',
        subject: 'expense',
        action: 'READ',
        data_scope_type: 'SELF',
      }));
    });
  });

  it('解析后端 envelope {code, data} 形式的策略与角色列表', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>).mockImplementation((url: string) => {
      if (url === '/admin/roles') return Promise.resolve({ code: 0, data: [{ id: 'r1', name: '普通员工角色' }] });
      if (url.startsWith('/admin/acl')) return Promise.resolve({ code: 0, data: [{ id: 'p1', type: 'ACTION', subject: 'expense_ledger', action: 'READ', config_json: '{}', data_scope_type: 'SELF' }] });
      return Promise.resolve({ code: 0, data: [{ name: 'expense_ledger' }] });
    });

    renderView('r1');
    await waitFor(() => expect(screen.getByText(/普通员工角色/)).toBeInTheDocument());
    expect(screen.getByText('SELF')).toBeInTheDocument();
  });

  it('删除策略调用 DELETE', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>)
      .mockResolvedValueOnce([{ id: 'r1', name: 'Admin' }])
      .mockResolvedValueOnce([
        { id: 'p1', type: 'FIELD', subject: 'customer', action: null, config_json: '{}', collection: 'orders' },
      ]);
    (apiClient.delete as ReturnType<typeof vi.fn>).mockResolvedValue({});

    renderView('r1');
    await waitFor(() => expect(screen.getByText('🔐 权限配置 — 角色 Admin')).toBeInTheDocument());
    
    fireEvent.click(screen.getByRole('button', { name: /删/i }));
    
    await waitFor(() => {
      expect(apiClient.delete).toHaveBeenCalledWith('/admin/acl/p1');
    });
  });

  it('创建失败时显示错误提示', async () => {
    (apiClient.get as ReturnType<typeof vi.fn>)
      .mockResolvedValueOnce([{ id: 'r1', name: 'Admin' }])
      .mockResolvedValueOnce([]);
    (apiClient.post as ReturnType<typeof vi.fn>).mockRejectedValue({
      response: { data: { message: '权限不足' } },
    });

    renderView('r1');
    await waitFor(() => expect(screen.getByText('🔐 权限配置 — 角色 Admin')).toBeInTheDocument());
    
    const addBtn = screen.getByRole('button', { name: /添加/i });
    fireEvent.click(addBtn);
    
    await waitFor(() => {
      expect(screen.getByText('权限不足')).toBeInTheDocument();
    });
  });
});
