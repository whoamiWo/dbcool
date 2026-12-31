import { createBrowserRouter, Navigate } from 'react-router-dom';
import { Suspense, lazy } from 'react';
import { AppLayout } from './components/AppLayout';
import { LoginPage } from './pages/Login';
import { HomePage } from './pages/Home';
import { OidcCallbackPage } from './pages/auth/OidcCallbackPage';
const WeComLoginPage = lazy(() =>
  import('./pages/auth/WeComLoginPage').then(m => ({ default: m.WeComLoginPage } as { default: React.ComponentType })),
);

// R12 代码分割 — React.lazy + 命名导出桥接(不改 29 个页面文件)
const SchemaDesignerPage = lazy(() =>
  import('./pages/SchemaDesigner').then(m => ({ default: m.SchemaDesignerPage } as { default: React.ComponentType })),
);
const SchemaEditorPage = lazy(() =>
  import('./pages/SchemaEditor').then(m => ({ default: m.SchemaEditorPage } as { default: React.ComponentType })),
);
const CollectionsListPage = lazy(() =>
  import('./pages/CollectionsList').then(m => ({ default: m.CollectionsListPage } as { default: React.ComponentType })),
);
const CollectionDetailPage = lazy(() =>
  import('./pages/CollectionDetail').then(m => ({ default: m.CollectionDetailPage } as { default: React.ComponentType })),
);
const FormDesignerPage = lazy(() =>
  import('./pages/FormDesigner').then(m => ({ default: m.FormDesignerPage } as { default: React.ComponentType })),
);
const FormRuntimePage = lazy(() =>
  import('./pages/FormRuntime').then(m => ({ default: m.FormRuntimePage } as { default: React.ComponentType })),
);
const FormsListPage = lazy(() =>
  import('./pages/FormsList').then(m => ({ default: m.FormsListPage } as { default: React.ComponentType })),
);

// PHASE10: 公开表单填写（免登录）
const FormPublicFillPage = lazy(() =>
  import('./pages/FormPublicFill').then(m => ({ default: m.FormPublicFillPage } as { default: React.ComponentType })),
);

// E1/E2/E4: 组织架构、通讯录、审批中心、搜索结果
const DirectoryPage = lazy(() =>
  import('./pages/org/DirectoryPage').then(m => ({ default: m.DirectoryPage } as { default: React.ComponentType })),
);
const OrgStructurePage = lazy(() =>
  import('./pages/org/OrgStructurePage').then(m => ({ default: m.OrgStructurePage } as { default: React.ComponentType })),
);
const ApprovalCenterPage = lazy(() =>
  import('./pages/approval/ApprovalCenterPage').then(m => ({ default: m.ApprovalCenterPage } as { default: React.ComponentType })),
);
const ApprovalDetailPage = lazy(() =>
  import('./pages/approval/ApprovalDetailPage').then(m => ({ default: m.ApprovalDetailPage } as { default: React.ComponentType })),
);
const SearchResultsPage = lazy(() =>
  import('./pages/SearchResultsPage').then(m => ({ default: m.SearchResultsPage } as { default: React.ComponentType })),
);
// R1a：搜索 deeplink 的通用记录详情页
const RecordDetailPage = lazy(() =>
  import('./pages/RecordDetailPage').then(m => ({ default: m.RecordDetailPage } as { default: React.ComponentType })),
);

const FormTemplatesListPage = lazy(() =>
  import('./pages/FormTemplatesList').then(m => ({ default: m.FormTemplatesListPage } as { default: React.ComponentType })),
);
const TableViewPage = lazy(() =>
  import('./pages/TableView').then(m => ({ default: m.TableViewPage } as { default: React.ComponentType })),
);
const GalleryViewPage = lazy(() =>
  import('./pages/GalleryView').then(m => ({ default: m.GalleryViewPage } as { default: React.ComponentType })),
);
const CalendarViewPage = lazy(() =>
  import('./pages/CalendarView').then(m => ({ default: m.CalendarViewPage } as { default: React.ComponentType })),
);
const KanbanViewPage = lazy(() =>
  import('./pages/KanbanView').then(m => ({ default: m.KanbanViewPage } as { default: React.ComponentType })),
);
const DetailViewPage = lazy(() =>
  import('./pages/DetailView').then(m => ({ default: m.DetailViewPage } as { default: React.ComponentType })),
);
const GanttViewPage = lazy(() =>
  import('./pages/GanttView').then(m => ({ default: m.GanttViewPage } as { default: React.ComponentType })),
);
const ViewDesignerPage = lazy(() =>
  import('./pages/ViewDesigner').then(m => ({ default: m.ViewDesignerPage } as { default: React.ComponentType })),
);
const ViewsListPage = lazy(() =>
  import('./pages/ViewsList').then(m => ({ default: m.ViewsListPage } as { default: React.ComponentType })),
);
const WorkflowsListPage = lazy(() =>
  import('./pages/WorkflowsList').then(m => ({ default: m.WorkflowsListPage } as { default: React.ComponentType })),
);
const UsersListPage = lazy(() =>
  import('./pages/UsersList').then(m => ({ default: m.UsersListPage } as { default: React.ComponentType })),
);
const WorkflowDesignerPageWithProvider = lazy(() =>
  import('./pages/WorkflowDesigner').then(m => ({ default: m.WorkflowDesignerPageWithProvider } as { default: React.ComponentType })),
);
const WorkflowInstancesPage = lazy(() =>
  import('./pages/WorkflowInstances').then(m => ({ default: m.WorkflowInstancesPage } as { default: React.ComponentType })),
);
const BusinessAppsPage = lazy(() =>
  import('./pages/BusinessAppsPage').then(m => ({ default: m.BusinessAppsPage } as { default: React.ComponentType })),
);
const ChangePasswordPage = lazy(() =>
  import('./pages/ChangePasswordPage').then(m => ({ default: m.ChangePasswordPage } as { default: React.ComponentType })),
);
const ProfilePage = lazy(() =>
  import('./pages/Profile').then(m => ({ default: m.ProfilePage } as { default: React.ComponentType })),
);
const MessagesInboxPage = lazy(() =>
  import('./pages/MessagesInbox').then(m => ({ default: m.MessagesInboxPage } as { default: React.ComponentType })),
);
const RolesListPage = lazy(() =>
  import('./pages/RolesList').then(m => ({ default: m.RolesListPage } as { default: React.ComponentType })),
);
const AclEditorPage = lazy(() =>
  import('./pages/AclEditor').then(m => ({ default: m.AclEditorPage } as { default: React.ComponentType })),
);
const AuditLogsPage = lazy(() =>
  import('./pages/AuditLogs').then(m => ({ default: m.AuditLogsPage } as { default: React.ComponentType })),
);
const RowAclAdminPage = lazy(() =>
  import('./pages/RowAclAdmin').then(m => ({ default: m.RowAclAdminPage } as { default: React.ComponentType })),
);
const NotificationChannelsPage = lazy(() =>
  import('./pages/NotificationChannels').then(m => ({ default: m.NotificationChannelsPage } as { default: React.ComponentType })),
);
const ErDiagramPage = lazy(() =>
  import('./pages/ErDiagram').then(m => ({ default: m.ErDiagramPage } as { default: React.ComponentType })),
);
const AlertCenterPage = lazy(() =>
  import('./pages/AlertCenter').then(m => ({ default: m.AlertCenterPage } as { default: React.ComponentType })),
);
const PromptTemplateManagerPage = lazy(() =>
  import('./pages/PromptTemplateManagerPage').then(m => ({ default: m.PromptTemplateManagerPage } as { default: React.ComponentType })),
);
const ImChatPage = lazy(() =>
  import('./features/im/ImLayout').then(m => ({ default: m.ImChatPage } as { default: React.ComponentType })),
);
const KnowledgeBaseListPage = lazy(() =>
  import('./pages/wiki/KnowledgeBaseList').then(m => ({ default: m.KnowledgeBaseListPage } as { default: React.ComponentType })),
);
const WikiPageListPage = lazy(() =>
  import('./pages/wiki/WikiPageList').then(m => ({ default: m.WikiPageListPage } as { default: React.ComponentType })),
);
const WikiPageReadPage = lazy(() =>
  import('./pages/wiki/WikiPageRead').then(m => ({ default: m.WikiPageReadPage } as { default: React.ComponentType })),
);
const WikiPageEditPage = lazy(() =>
  import('./pages/wiki/WikiPageEdit').then(m => ({ default: m.WikiPageEditPage } as { default: React.ComponentType })),
);
const WikiVersionHistoryPage = lazy(() =>
  import('./pages/wiki/WikiVersionHistory').then(m => ({ default: m.WikiVersionHistoryPage } as { default: React.ComponentType })),
);
const WikiSearchPage = lazy(() =>
  import('./pages/wiki/WikiSearch').then(m => ({ default: m.WikiSearchPage } as { default: React.ComponentType })),
);
const WikiCategoryManagementPage = lazy(() =>
  import('./pages/wiki/WikiCategoryManagement').then(m => ({ default: m.WikiCategoryManagementPage } as { default: React.ComponentType })),
);
const BiReportPage = lazy(() =>
  import('./features/bi/BiReportPage').then(m => ({ default: m.default } as { default: React.ComponentType })),
);
const ProjectPage = lazy(() =>
  import('./features/project/ProjectPage').then(m => ({ default: m.default } as { default: React.ComponentType })),
);
const CollabPage = lazy(() =>
  import('./features/realtime/CollabPage').then(m => ({ default: m.default } as { default: React.ComponentType })),
);
// B1: 微信 JS-SDK 原生能力演示页（仅微信内可见）
const WorkbenchWechatDemoPage = lazy(() =>
  import('./pages/WorkbenchWechatDemo').then(m => ({ default: m.WorkbenchWechatDemo } as { default: React.ComponentType })),
);
const TimelineViewPage = lazy(() =>
  import('./features/collection/TimelineView').then(m => ({ default: m.TimelineViewPage } as { default: React.ComponentType })),
);
const DingTalkPage = lazy(() =>
  import('./pages/dingtalk/DingTalkPage').then(m => ({ default: m.DingTalkPage } as { default: React.ComponentType })),
);
const AgentChatPage = lazy(() =>
  import('./pages/agent/AgentChatPage').then(m => ({ default: m.AgentChatPage } as { default: React.ComponentType })),
);
const PlaybookListPage = lazy(() =>
  import('./pages/playbook/PlaybookList').then(m => ({ default: m.PlaybookListPage } as { default: React.ComponentType })),
);
const PlaybookRunPage = lazy(() =>
  import('./pages/playbook/PlaybookRun').then(m => ({ default: m.PlaybookRunPage } as { default: React.ComponentType })),
);
const RecycleBinPage = lazy(() =>
  import('./pages/RecycleBin').then(m => ({ default: m.RecycleBinPage } as { default: React.ComponentType })),
);
const DataSourcesPage = lazy(() =>
  import('./pages/DataSources').then(m => ({ default: m.DataSourcesPage } as { default: React.ComponentType })),
);
// Wave4 首批#1：集成市场前端可达（页面与后端 IntegrationMarketController 均已接真）
const IntegrationsPage = lazy(() =>
  import('./pages/IntegrationsPage').then(m => ({ default: m.default } as { default: React.ComponentType })),
);
const BillingPage = lazy(() =>
  import('./pages/Billing').then(m => ({ default: m.BillingPage } as { default: React.ComponentType })),
);

/** R12 懒加载占位 */
function Lazy({ children }: { children: React.ReactNode }) {
  return <Suspense fallback={null}>{children}</Suspense>;
}

const DingTalkLoginPage = lazy(() =>
  import('./pages/auth/DingTalkLoginPage').then(m => ({ default: m.DingTalkLoginPage } as { default: React.ComponentType })),
);

export const router = createBrowserRouter([
  { path: '/login', element: <LoginPage /> },
  { path: '/change-password', element: <Lazy><ChangePasswordPage /></Lazy> },
  { path: '/oidc/callback', element: <OidcCallbackPage /> },
  { path: '/auth/dingtalk', element: <DingTalkLoginPage /> },
  // PHASE10: 公开表单填写 —— 免登录，独立于 AppLayout（不渲染导航栏/侧边栏）
  { path: '/forms/public/:token', element: <Lazy><FormPublicFillPage /></Lazy> },
  {
    path: '/',
    element: <AppLayout />,
    children: [
      { index: true, element: <Navigate to="/home" replace /> },
      { path: 'home', element: <HomePage /> },
      { path: 'apps', element: <Lazy><BusinessAppsPage /></Lazy> },

      // Schema
      { path: 'designer/schemas', element: <Lazy><CollectionsListPage /></Lazy> },
      { path: 'designer/schemas/new', element: <Lazy><SchemaDesignerPage /></Lazy> },
      { path: 'designer/schemas/:name/edit', element: <Lazy><SchemaEditorPage /></Lazy> },
      { path: 'designer/collections/:name', element: <Lazy><CollectionDetailPage /></Lazy> },
      // PHASE125:回收站(软删除记录恢复)
      { path: 'designer/collections/:name/recycle', element: <Lazy><RecycleBinPage /></Lazy> },

      // Form
      { path: 'designer/forms', element: <Lazy><FormsListPage /></Lazy> },
      { path: 'designer/forms/:collection/new', element: <Lazy><FormDesignerPage /></Lazy> },
      { path: 'designer/forms/:collection/:id/edit', element: <Lazy><FormDesignerPage /></Lazy> },
      { path: 'forms/:formId/fill', element: <Lazy><FormRuntimePage /></Lazy> },
      // US-107: 表单模板
      { path: 'designer/form-templates', element: <Lazy><FormTemplatesListPage /></Lazy> },

      // View
      { path: 'designer/views', element: <Lazy><ViewsListPage /></Lazy> },
      { path: 'designer/views/:collection/new', element: <Lazy><ViewDesignerPage /></Lazy> },
      { path: 'admin/users', element: <Lazy><UsersListPage /></Lazy> },
      { path: 'designer/workflows', element: <Lazy><WorkflowsListPage /></Lazy> },
      { path: 'designer/instances', element: <Lazy><WorkflowInstancesPage /></Lazy> },
      { path: 'designer/instances/:id', element: <Lazy><WorkflowInstancesPage /></Lazy> },
      // T3.3：待办已并入审批中心（旧路由重定向，避免断链）
      { path: 'tasks/my', element: <Navigate to="/approvals" replace /> },
      { path: 'designer/workflows/new', element: <Lazy><WorkflowDesignerPageWithProvider /></Lazy> },
      { path: 'designer/workflows/:id/edit', element: <Lazy><WorkflowDesignerPageWithProvider /></Lazy> },
      { path: 'profile', element: <Lazy><ProfilePage /></Lazy> },
      { path: 'messages', element: <Lazy><MessagesInboxPage /></Lazy> },
      { path: 'directory', element: <Lazy><DirectoryPage /></Lazy> },
      { path: 'admin/org', element: <Lazy><OrgStructurePage /></Lazy> },
      { path: 'approvals', element: <Lazy><ApprovalCenterPage /></Lazy> },
      { path: 'approvals/:id', element: <Lazy><ApprovalDetailPage /></Lazy> },
      { path: 'search', element: <Lazy><SearchResultsPage /></Lazy> },
      { path: 'records/:collection/:recordId', element: <Lazy><RecordDetailPage /></Lazy> },
      { path: 'admin/roles', element: <Lazy><RolesListPage /></Lazy> },
      { path: 'admin/acl', element: <Lazy><AclEditorPage /></Lazy> },
      { path: 'admin/audit', element: <Lazy><AuditLogsPage /></Lazy> },
      { path: 'admin/row-acl', element: <Lazy><RowAclAdminPage /></Lazy> },
      { path: 'admin/notifications', element: <Lazy><NotificationChannelsPage /></Lazy> },
      { path: 'admin/alerts', element: <Lazy><AlertCenterPage /></Lazy> },
      { path: 'admin/er', element: <Lazy><ErDiagramPage /></Lazy> },
      { path: 'designer/views/:collection/:id/edit', element: <Lazy><ViewDesignerPage /></Lazy> },
      { path: 'views/:id/run', element: <Lazy><TableViewPage /></Lazy> },
      { path: 'views/:id/kanban', element: <Lazy><KanbanViewPage /></Lazy> },
      { path: 'views/:id/gallery', element: <Lazy><GalleryViewPage /></Lazy> },
      { path: 'views/:id/calendar', element: <Lazy><CalendarViewPage /></Lazy> },
      { path: 'views/:id/gantt', element: <Lazy><GanttViewPage /></Lazy> },
      { path: 'views/:id/detail/:recordId', element: <Lazy><DetailViewPage /></Lazy> },
      { path: 'views/:id/timeline', element: <Lazy><TimelineViewPage /></Lazy> },
      { path: 'workbench', element: <Navigate to="/home" replace /> },
      { path: 'workbench/wechat-demo', element: <Lazy><WorkbenchWechatDemoPage /></Lazy> },
      { path: 'im', element: <Lazy><ImChatPage /></Lazy> },
      { path: 'im/:channelId', element: <Lazy><ImChatPage /></Lazy> },

      // Wiki
      { path: 'wiki/kb', element: <Lazy><KnowledgeBaseListPage /></Lazy> },
      { path: 'wiki/kb/:id', element: <Lazy><WikiPageListPage /></Lazy> },
      { path: 'wiki/:slug/versions', element: <Lazy><WikiVersionHistoryPage /></Lazy> },
      { path: 'wiki/:slug/edit', element: <Lazy><WikiPageEditPage /></Lazy> },
      { path: 'wiki/:slug', element: <Lazy><WikiPageReadPage /></Lazy> },
      { path: 'wiki/search', element: <Lazy><WikiSearchPage /></Lazy> },
      { path: 'wiki/kb/:kbId/categories', element: <Lazy><WikiCategoryManagementPage /></Lazy> },
      { path: 'bi', element: <Lazy><BiReportPage /></Lazy> },
      { path: 'projects', element: <Lazy><ProjectPage /></Lazy> },
      { path: 'collab/:docId', element: <Lazy><CollabPage /></Lazy> },
      { path: 'dingtalk', element: <Lazy><DingTalkPage /></Lazy> },
      { path: 'wecom', element: <Lazy><WeComLoginPage /></Lazy> },

      // Playbooks
      { path: 'playbooks', element: <Lazy><PlaybookListPage /></Lazy> },
      { path: 'playbooks/:id', element: <Lazy><PlaybookRunPage /></Lazy> },
      { path: 'agent', element: <Lazy><AgentChatPage /></Lazy> },
      { path: 'ai/prompt-templates', element: <Lazy><PromptTemplateManagerPage /></Lazy> },

      // Data Sources
      { path: 'admin/datasources', element: <Lazy><DataSourcesPage /></Lazy> },
      { path: 'admin/integrations', element: <Lazy><IntegrationsPage /></Lazy> },
      { path: 'admin/billing', element: <Lazy><BillingPage /></Lazy> },
    ],
  },
  { path: '*', element: <Navigate to="/" replace /> },
]);
