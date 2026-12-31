import { useTranslation } from 'react-i18next';
import { useState, useEffect, useCallback } from 'react';
import { useNavigate } from 'react-router-dom';
import { IconButtonA11y } from '@/components/IconButtonA11y';
import {
  Box,
  Button,
  Chip,
  CircularProgress,
  Dialog,
  DialogTitle,
  DialogContent,
  List,
  ListItem,
  ListItemText,
  TextField,
  Typography,
} from '@mui/material';
import {
  Search as SearchIcon,
  Close as CloseIcon,
  Description as WikiIcon,
  TableChart as RecordIcon,
  Forum as ImIcon,
  Assignment as ProjectIcon,
  Build as AutomationIcon,
} from '@mui/icons-material';
import { useQuery } from '@tanstack/react-query';
import { searchApi, SEARCH_FACET_COLORS, type SearchResult } from '@/api/search';
import { useIsMobile } from '@/hooks/useIsMobile';

/** 搜索结果项组件 */
function SearchResultItem({ result, onClick, t, active }: { result: SearchResult; onClick: () => void; t: (k: string) => string; active?: boolean }) {
  const getTypeIcon = () => {
    switch (result.type) {
      case 'wiki': return <WikiIcon />;
      case 'record': return <RecordIcon />;
      case 'im': return <ImIcon />;
      case 'project': return <ProjectIcon />;
      case 'automation': return <AutomationIcon />;
      default: return <SearchIcon />;
    }
  };

  const color = SEARCH_FACET_COLORS[result.type] || 'var(--color-text-secondary)';

  return (
    <ListItem
      onClick={onClick}
      sx={{
        cursor: 'pointer',
        bgcolor: active ? 'rgba(37,99,235,0.09)' : 'transparent',
        '&:hover': { bgcolor: 'rgba(37,99,235,0.05)' },
        borderBottom: '1px solid var(--color-border-light)',
      }}
    >
      <Box sx={{ mr: 1, color }}>{getTypeIcon()}</Box>
      <ListItemText
        primary={
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
            <Typography variant="body2" sx={{ fontWeight: 500 }}>
              {result.title || t('common.untitled')}
            </Typography>
            <Chip
              size="small"
              label={t(`search.${result.type}`) || result.type}
              sx={{
                bgcolor: `${color}20`,
                color,
                fontSize: 10,
                height: 18,
              }}
            />
          </Box>
        }
        secondary={
          <Typography variant="caption" color="text.secondary">
            {result.snippet}
          </Typography>
        }
      />
    </ListItem>
  );
}

/** 全局搜索面板 — 从 AppLayout 触发 */
export function GlobalSearchPanel() {
  const { t } = useTranslation();
  const isMobile = useIsMobile();
  const [open, setOpen] = useState(false);
  const [activeIdx, setActiveIdx] = useState(0);
  const [query, setQuery] = useState('');
  const navigate = useNavigate();

  // E4：Ctrl/Cmd+K 打开搜索（移动端不启用，移动端走独立搜索页入口）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        if (window.innerWidth <= 768) return;
        e.preventDefault();
        setOpen(true);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const { data, isFetching, refetch } = useQuery({
    queryKey: ['search', query],
    queryFn: () => searchApi.search(query, undefined, 10),
    enabled: false, // 手动触发
  });

  const handleOpen = () => {
    setActiveIdx(0);
    setOpen(true);
  };
  const handleClose = () => {
    setOpen(false);
    setQuery('');
  };

  const handleSearch = useCallback((q: string) => {
    if (q.trim()) {
      refetch();
    }
  }, [refetch]);

  const handleResultClick = (result: SearchResult) => {
    handleClose();
    // D16：统一走后端 deeplink（保证与权限判定同源，后端路径变更时不再二次断链）
    if (result.deeplink) {
      navigate(result.deeplink);
      return;
    }
    switch (result.type) {
      case 'wiki':
        navigate(`/wiki/${result.slug || result.id}`);
        break;
      case 'record':
        navigate(result.collection ? `/records/${result.collection}/${result.id}` : '/search');
        break;
      case 'approval':
        navigate(`/approvals/${result.id}`);
        break;
      case 'im':
        navigate(`/im`);
        break;
      case 'project':
        navigate(`/projects`);
        break;
      case 'automation':
        navigate(`/designer/workflows`);
        break;
      default:
        navigate('/search');
    }
  };

  useEffect(() => {
    if (query.trim()) {
      handleSearch(query);
    }
  }, [query, handleSearch]);

  return (
    <>
      {/* PHASE98 R4: 图标按钮必须有可访问名 */}
      <Button
        onClick={handleOpen}
        aria-label={t('globalSearch.title')}
        startIcon={<SearchIcon sx={{ fontSize: 18 }} />}
        sx={{
          minWidth: isMobile ? 34 : 'auto',
          width: isMobile ? 34 : 'auto',
          height: 34,
          borderRadius: '17px',
          px: isMobile ? 0 : 1.5,
          color: 'var(--color-text-muted)',
          bgcolor: '#f8fafc',
          border: '1px solid var(--color-border-medium)',
          fontSize: 13,
          fontWeight: 400,
          boxShadow: 'none',
          '& .MuiButton-startIcon': { margin: isMobile ? 0 : undefined },
          '&:hover': { bgcolor: '#f1f5f9', color: 'var(--color-primary-500)' },
        }}
      >
        {isMobile ? null : '搜索'}
      </Button>

      <Dialog open={open} onClose={handleClose} maxWidth="sm" fullWidth>
        <DialogTitle sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          {t('globalSearch.title')}
          {/*
            PHASE98 R4: 原先是 <CloseIcon onClick={handleClose} /> —— 一个裸 SVG，
            没有 role、没有 tabIndex、无法用键盘触发（WCAG 2.1.1 键盘可访问性失败）。
            改为真正的图标按钮并给出可访问名。
          */}
          <IconButtonA11y aria-label={t('common.cancel')} onClick={handleClose} size="small">
            <CloseIcon />
          </IconButtonA11y>
        </DialogTitle>
        <DialogContent>
          <TextField
            // eslint-disable-next-line jsx-a11y/no-autofocus -- 弹窗/面板内首个输入框自动聚焦，符合交互预期
            autoFocus
            fullWidth
            placeholder={t('globalSearch.placeholder')}
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setActiveIdx(0);
            }}
            onKeyDown={(e) => {
              const total = data?.data.results.length ?? 0;
              if (e.key === 'ArrowDown' && total > 0) {
                e.preventDefault();
                setActiveIdx((i) => (i + 1) % total);
              } else if (e.key === 'ArrowUp' && total > 0) {
                e.preventDefault();
                setActiveIdx((i) => (i - 1 + total) % total);
              } else if (e.key === 'Enter' && total > 0) {
                e.preventDefault();
                const target = data?.data.results[activeIdx];
                if (target) handleResultClick(target);
              }
            }}
            variant="outlined"
            size="small"
            sx={{ mb: 2 }}
          />
          {isFetching && <CircularProgress size={24} />}
          {data && (
            <>
              <Box sx={{ mb: 2, display: 'flex', gap: 1, flexWrap: 'wrap' }}>
                {Object.keys(SEARCH_FACET_COLORS).map((type) => (
                  <Chip
                    key={type}
                    label={`${t(`search.${type}`)} (${data.data.facets[type as keyof typeof data.data.facets] || 0})`}
                    size="small"
                    sx={{
                      bgcolor: `${SEARCH_FACET_COLORS[type as keyof typeof SEARCH_FACET_COLORS]}20`,
                      color: SEARCH_FACET_COLORS[type as keyof typeof SEARCH_FACET_COLORS],
                    }}
                  />
                ))}
              </Box>
              <Typography variant="body2" color="text.secondary">
                {t('globalSearch.resultsCount', { count: data.data.total })}
              </Typography>
              <List sx={{ pt: 1 }}>
                {data.data.results.map((r, index) => (
                  <SearchResultItem
                    key={`${r.type}-${r.id}`}
                    result={r}
                    active={index === activeIdx}
                    onClick={() => handleResultClick(r)}
                    t={t}
                  />
                ))}
              </List>
              <Button
                fullWidth
                onClick={() => {
                  setOpen(false);
                  navigate(`/search?q=${encodeURIComponent(query)}`);
                }}
              >
                查看全部结果
              </Button>
            </>
          )}
          {query.trim() && !isFetching && (!data || data.data.results.length === 0) && (
            <Typography variant="body2" color="text.secondary" sx={{ mt: 2 }}>
              {t('globalSearch.noResults')}
            </Typography>
          )}
        </DialogContent>
      </Dialog>
    </>
  );
}