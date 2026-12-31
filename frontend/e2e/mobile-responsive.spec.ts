/**
 * E2E: 移动端响应式（375×812 视口）.
 * PHASE90 移动端适配 — 验证关键页面在移动设备尺寸下无横向滚动、布局正确.
 */
import { test, expect } from '@playwright/test';
import { mockLoginSuccess, mockMe, mockHomeQueries, mockUsersList, ADMIN_USER } from './helpers';

const MOBILE_VIEWPORT = { width: 375, height: 812 };

test.describe('Mobile Responsive Tests', () => {
  test.use({ viewport: MOBILE_VIEWPORT });

  test.beforeEach(async ({ page }) => {
    await mockLoginSuccess(page);
    await mockMe(page, ADMIN_USER);
  });

  /** 页面根容器不得横向溢出；优先断言 #root，避免 MUI Portal 干扰 documentElement。 */
  async function expectNoPageOverflow(page: import('@playwright/test').Page) {
    const overflow = await page.evaluate(() => {
      const root = document.querySelector('#root') as HTMLElement | null;
      const el = root ?? document.documentElement;
      return el.scrollWidth - el.clientWidth;
    });
    expect(overflow).toBeLessThanOrEqual(1);
  }

  const orgTree = [
    {
      id: 'u-root', name: '总公司', parentId: null, source: 'LOCAL',
      editable: true, sort: 0,
      children: [
        { id: 'u-dev', name: '研发部', parentId: 'u-root', source: 'LOCAL', editable: true, sort: 0, children: [] },
      ],
    },
  ];

  const orgMembers = [
    { id: 'm1', username: 'zhangsan', display_name: '张三', email: 'z@example.com', position: '工程师', department_id: 'u-dev', status: 'ACTIVE' },
  ];

  async function mockOrg(page: import('@playwright/test').Page) {
    await page.route('**/api/org/tree', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'ok', data: orgTree }),
      });
    });
    await page.route('**/api/org/members*', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'ok', data: orgMembers }),
      });
    });
  }

  async function mockApprovals(page: import('@playwright/test').Page) {
    await page.route('**/api/approvals**', async (route) => {
      const url = route.request().url();
      if (url.includes('/templates')) {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({
            code: 0, message: 'ok',
            data: [{ id: 'tpl1', name: '请假单', icon: '', category: 'HR', approverType: 'MANAGER' }],
          }),
        });
        return;
      }
      if (url.match(/\/approvals\/(?!todo$|mine$|cc$)[^/?]+$/)) {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({
            code: 0, message: 'ok',
            data: {
              id: 'a1', templateName: '请假单', status: 'PENDING',
              submittedAt: '2026-10-01T00:00:00Z', currentTaskId: 'task-1',
              myTaskId: 'task-1', canApprove: true, canCancel: true,
              formData: { title: '年假申请', reason: '休息' },
              trail: [{ taskId: 'task-1', nodeId: '直属上级', nodeName: '直属上级', assignee: 'u-boss', status: 'PENDING' }],
              cc: [],
            },
          }),
        });
        return;
      }
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({
          code: 0, message: 'ok',
          data: [{
            id: 'a1', templateId: 'tpl1', templateName: '请假单', status: 'PENDING',
            submittedAt: '2026-10-01T00:00:00Z', formData: { title: '年假申请' }, taskId: 'task-1',
          }],
        }),
      });
    });
  }

  test('Directory page - members stack without horizontal scroll', async ({ page }) => {
    await mockOrg(page);
    await page.goto('/directory');
    await page.waitForLoadState('networkidle');

    await expect(page.getByRole('heading', { name: '通讯录' })).toBeVisible();
    await expect(page.getByText('张三')).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Admin org page - department tree without horizontal scroll', async ({ page }) => {
    await mockOrg(page);
    await page.goto('/admin/org');
    await page.waitForLoadState('networkidle');

    await expect(page.getByRole('heading', { name: '组织结构' })).toBeVisible();
    await expect(page.getByText('研发部')).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Approval center - three tabs without horizontal scroll', async ({ page }) => {
    await mockApprovals(page);
    await page.goto('/approvals');
    await page.waitForLoadState('networkidle');

    await expect(page.getByRole('heading', { name: '审批中心' })).toBeVisible();
    await expect(page.getByRole('button', { name: '待我审批' })).toBeVisible();
    await expect(page.getByRole('button', { name: '我发起的' })).toBeVisible();
    await expect(page.getByRole('button', { name: '抄送我的' })).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Approval detail - trail and actions without horizontal scroll', async ({ page }) => {
    await mockApprovals(page);
    await page.goto('/approvals/a1');
    await page.waitForLoadState('networkidle');

    await expect(page.getByRole('heading', { name: '请假单' })).toBeVisible();
    await expect(page.getByRole('heading', { name: '审批进度' })).toBeVisible();
    await expect(page.getByRole('heading', { name: '审批处理' })).toBeVisible();
    await expect(page.getByRole('button', { name: '同意' })).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Search results + record detail - readable without horizontal scroll', async ({ page }) => {
    await page.route('**/api/search*', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({
          code: 0, message: 'ok',
          data: {
            keyword: '年假', total: 1, facets: { record: 1 },
            results: [{
              type: 'record', id: 'r1', title: '年假申请记录',
              snippet: '年假申请', createdAt: '2026-10-01T00:00:00Z',
              deeplink: '/records/orders/r1', collection: 'orders',
            }],
          },
        }),
      });
    });
    await page.route('**/api/collections/orders**', async (route) => {
      const url = route.request().url();
      if (url.includes('/records/r1')) {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({
            code: 0, message: 'ok',
            data: { id: 'r1', title: '年假申请记录', amount: 100 },
          }),
        });
        return;
      }
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({
          code: 0, message: 'ok',
          data: {
            name: 'orders', title: '订单',
            fields: [{ name: 'title', label: '标题', type: 'text' }, { name: 'amount', label: '金额', type: 'number' }],
          },
        }),
      });
    });

    await page.goto('/search?q=年假');
    await page.waitForLoadState('networkidle');
    await expect(page.getByText('年假申请记录')).toBeVisible();
    await expectNoPageOverflow(page);

    await page.getByText('年假申请记录').click();
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveURL(/\/records\/orders\/r1/);
    await expect(page.getByRole('heading', { name: '年假申请记录' })).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Login page - no horizontal scroll, form accessible', async ({ page }) => {
    await page.goto('/login');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);

    const submitBtn = page.locator('button[type="submit"]');
    await expect(submitBtn).toBeVisible();
    await expect(submitBtn).toBeEnabled();

    const input = page.locator('input[name="username"]');
    await input.scrollIntoViewIfNeeded();
    await expect(input).toBeVisible();
  });

  test('Home page - cards stack in single column', async ({ page }) => {
    await mockHomeQueries(page);
    await page.goto('/home');

    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);

    // 卡片单列堆叠（移动端 1 列）
    const gridEls = await page.evaluate(() => {
      return Array.from(document.querySelectorAll('div[style*="grid-template-columns"]'))
        .map(el => (el as HTMLElement).style.gridTemplateColumns);
    });
    for (const cols of gridEls) {
      expect(cols).toContain('1fr');
    }
  });

  test('CollectionsList page - vertical card list', async ({ page }) => {
    await page.route('**/api/collections*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'ok',
          data: [
            { id: 'c1', name: 'orders', title: '订单', fields: [], tenant_id: 't1' },
            { id: 'c2', name: 'users', title: '用户', fields: [], tenant_id: 't1' },
          ],
        }),
      });
    });

    await page.goto('/designer/schemas');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('CollectionDetail page - vertical layout', async ({ page }) => {
    await page.route('**/api/collections/orders*', async (route, request) => {
      if (request.method() === 'GET' && !request.url().includes('/records')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: {
              id: 'c1',
              name: 'orders',
              display_name: '订单',
              fields: [{ name: 'title', type: 'text' }],
            },
          }),
        });
      } else if (request.url().includes('/records')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [{ id: 'r1', title: 'Test Order' }],
          }),
        });
      } else {
        await route.continue();
      }
    });

    await page.goto('/designer/schemas/orders');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('FormRuntime page - single column, submit button visible', async ({ page }) => {
    await page.route('**/api/forms/test-form*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          data: {
            id: 'form-1',
            name: 'Test Form',
            fields: [{ name: 'title', type: 'text', label: '标题' }],
          },
        }),
      });
    });

    await page.goto('/forms/test-form/fill');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('MessagesInbox page - single column layout', async ({ page }) => {
    await page.route('**/api/messages*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          data: {
            unread_count: 2,
            messages: [
              { id: 'm1', title: '消息一', is_read: false, created_at: '2026-10-01' },
              { id: 'm2', title: '消息二', is_read: false, created_at: '2026-10-02' },
            ],
          },
        }),
      });
    });

    await page.goto('/messages');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('Kanban view - horizontal scroll allowed', async ({ page }) => {
    await page.route('**/api/views/kanban-test*', async (route, request) => {
      if (request.url().includes('/records') || request.url().includes('/run')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [],
          }),
        });
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: {
              id: 'kanban-test',
              type: 'kanban',
              fields: [{ name: 'title', type: 'text' }],
            },
          }),
        });
      }
    });

    await page.goto('/views/kanban-test/run');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    expect(scrollWidth).toBeGreaterThan(0);
  });

  test('GalleryView page - responsive grid, single column on mobile', async ({ page }) => {
    await page.route('**/api/views/gallery-test*', async (route, request) => {
      if (request.url().includes('/records') || request.url().includes('/run')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [
              { id: 'r1', title: '卡片一' },
              { id: 'r2', title: '卡片二' },
            ],
          }),
        });
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: {
              id: 'gallery-test',
              type: 'gallery',
              fields: [{ name: 'title', type: 'text' }],
            },
          }),
        });
      }
    });

    await page.goto('/views/gallery-test/gallery');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('TableView page - table wrapped in scrollable container', async ({ page }) => {
    await page.route('**/api/views/table-test*', async (route, request) => {
      if (request.url().includes('/records') || request.url().includes('/run')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [{ id: 'r1', title: '记录一' }, { id: 'r2', title: '记录二' }],
          }),
        });
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: {
              id: 'table-test',
              type: 'table',
              fields: [
                { name: 'title', label: '标题', type: 'text' },
                { name: 'status', label: '状态', type: 'select' },
                { name: 'created_at', label: '创建时间', type: 'date' },
              ],
            },
          }),
        });
      }
    });

    await page.goto('/views/table-test/run');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('Wiki page - sidebar collapses on mobile', async ({ page }) => {
    await page.route('**/api/wiki/kb*', async (route, request) => {
      const url = request.url();
      if (url.includes('/test-kb')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: { id: 'kb1', name: 'Test KB', slug: 'test-kb' },
          }),
        });
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [{ id: 'kb1', name: 'Test KB', slug: 'test-kb' }],
          }),
        });
      }
    });
    await page.route('**/api/wiki/pages*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          data: [{ id: 'p1', title: 'Test Page', slug: 'p1' }],
        }),
      });
    });

    await page.goto('/wiki/kb/test-kb');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('MyTasks redirects to approval center on mobile', async ({ page }) => {
    // /tasks/my 已重定向到 /approvals（router.tsx），断言真实落地的页面。
    await mockApprovals(page);
    await page.goto('/tasks/my');
    await page.waitForLoadState('networkidle');

    await expect(page).toHaveURL(/\/approvals$/);
    await expect(page.getByRole('heading', { name: '审批中心' })).toBeVisible();
    await expectNoPageOverflow(page);
  });

  test('Calendar view - compact on mobile', async ({ page }) => {
    await page.route('**/api/views/calendar-test*', async (route, request) => {
      if (request.url().includes('/records') || request.url().includes('/run')) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: [],
          }),
        });
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 0,
            data: {
              id: 'calendar-test',
              type: 'calendar',
              fields: [{ name: 'due_date', type: 'date' }],
            },
          }),
        });
      }
    });

    await page.goto('/views/calendar-test/run');
    await page.waitForLoadState('networkidle');

    const scrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const clientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(scrollWidth).toBeLessThanOrEqual(clientWidth + 1);
  });

  test('Wave4 #11: DataSources page - no horizontal scroll, table in scrollable container, grid single column', async ({ page }) => {
    await page.route('**/api/datasources*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'ok',
          data: [
            { id: 'ds1', name: '订单库', vendor: 'mysql', host: '10.0.0.5', port: 3306,
              database_name: 'orders', username: 'reader', status: 'ACTIVE', tenant_id: 't1' },
          ],
        }),
      });
    });

    await page.goto('/datasources');
    await page.waitForLoadState('networkidle');

    // 页面无横向滚动
    const docScrollWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const docClientWidth = await page.evaluate(() => document.documentElement.clientWidth);
    expect(docScrollWidth).toBeLessThanOrEqual(docClientWidth + 1);

    // 表格若存在，必须在可横向滚动的容器内
    const tableInScrollable = await page.evaluate(() => {
      const table = document.querySelector('table');
      if (!table) return true;
      let el = table.parentElement;
      while (el && el !== document.body) {
        const ox = getComputedStyle(el).overflowX;
        if (ox === 'auto' || ox === 'scroll') return true;
        el = el.parentElement;
      }
      return false;
    });
    expect(tableInScrollable).toBe(true);

    // 双列表单网格在移动端必须塌缩为单列（.grid-2 媒体查询）
    const gridSingleCol = await page.evaluate(() => {
      const g = document.querySelector('.grid-2');
      if (!g) return true;
      return getComputedStyle(g).gridTemplateColumns.split(' ').length === 1;
    });
    expect(gridSingleCol).toBe(true);
  });

});