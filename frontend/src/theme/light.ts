/**
 * 清爽浅色办公风 MUI 主题 —— 默认主题
 * 参考主流办公协作产品的配色：浅灰底 + 纯白卡片 + 克制的商务蓝主色
 */

import { createTheme } from '@mui/material/styles';

const FONT_FAMILY = '"PingFang SC", "Microsoft YaHei", -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", sans-serif';

export const lightTheme = createTheme({
  palette: {
    mode: 'light',
    primary: {
      main: '#2563eb',
      dark: '#1d4ed8',
      light: '#60a5fa',
      contrastText: '#ffffff',
    },
    secondary: {
      main: '#7c3aed',
      dark: '#6d28d9',
      light: '#a78bfa',
      contrastText: '#ffffff',
    },
    success: { main: '#059669' },
    warning: { main: '#d97706' },
    error: { main: '#dc2626' },
    info: { main: '#2563eb' },
    background: {
      default: '#f3f5f9',
      paper: '#ffffff',
    },
    text: {
      primary: '#1e293b',
      secondary: '#475569',
      disabled: '#94a3b8',
    },
    divider: 'rgba(15, 23, 42, 0.09)',
    action: {
      hover: 'rgba(37, 99, 235, 0.06)',
      selected: 'rgba(37, 99, 235, 0.1)',
      hoverOpacity: 0.06,
    },
  },
  shape: { borderRadius: 8 },
  typography: {
    fontFamily: FONT_FAMILY,
    fontSize: 14,
    button: { textTransform: 'none', fontWeight: 500 },
  },
  components: {
    MuiCssBaseline: {
      styleOverrides: {
        body: {
          backgroundColor: '#f3f5f9',
          color: '#1e293b',
          fontFamily: FONT_FAMILY,
        },
        '*': {
          scrollbarWidth: 'thin',
          scrollbarColor: '#cbd5e1 transparent',
        },
      },
    },
    MuiCard: {
      defaultProps: { elevation: 0 },
      styleOverrides: {
        root: {
          backgroundColor: '#ffffff',
          backgroundImage: 'none',
          border: '1px solid rgba(15, 23, 42, 0.09)',
          borderRadius: 12,
          boxShadow: '0 1px 3px rgba(15, 23, 42, 0.04)',
        },
      },
    },
    MuiPaper: {
      defaultProps: { elevation: 0 },
      styleOverrides: {
        root: {
          backgroundColor: '#ffffff',
          backgroundImage: 'none',
          color: '#1e293b',
        },
        elevation1: { boxShadow: '0 1px 4px rgba(15, 23, 42, 0.08)' },
        elevation3: { boxShadow: '0 8px 24px rgba(15, 23, 42, 0.12)' },
        elevation8: { boxShadow: '0 12px 32px rgba(15, 23, 42, 0.16)' },
      },
    },
    MuiButton: {
      defaultProps: { disableElevation: true },
      styleOverrides: {
        root: {
          borderRadius: 8,
          fontWeight: 500,
          textTransform: 'none',
          transition: 'background-color 150ms ease, border-color 150ms ease, box-shadow 150ms ease',
          '&:hover': { transform: 'none' },
        },
        contained: {
          '&.MuiButton-containedPrimary': {
            backgroundColor: '#2563eb',
            color: 'var(--color-text-primary)',
            '&:hover': { backgroundColor: '#1d4ed8', boxShadow: '0 2px 8px rgba(37, 99, 235, 0.25)' },
          },
        },
        outlined: {
          borderColor: 'rgba(15, 23, 42, 0.16)',
          color: '#1e293b',
          backgroundColor: '#ffffff',
          '&:hover': {
            backgroundColor: '#f8fafc',
            borderColor: '#2563eb',
            color: '#2563eb',
          },
        },
        text: {
          color: '#2563eb',
          '&:hover': { backgroundColor: 'rgba(37, 99, 235, 0.06)' },
        },
      },
    },
    MuiTextField: {
      styleOverrides: {
        root: {
          '& .MuiOutlinedInput-root': {
            backgroundColor: '#ffffff',
            borderRadius: 8,
            '& fieldset': { borderColor: 'rgba(15, 23, 42, 0.16)' },
            '&:hover fieldset': { borderColor: '#2563eb' },
            '&.Mui-focused fieldset': {
              borderColor: '#2563eb',
              boxShadow: '0 0 0 3px rgba(37, 99, 235, 0.12)',
            },
          },
          '& .MuiInputBase-input': { color: '#1e293b' },
          '& .MuiInputLabel-root': { color: '#64748b' },
        },
      },
    },
    MuiChip: {
      styleOverrides: {
        root: { borderRadius: 6, fontWeight: 500 },
      },
    },
    MuiIconButton: {
      styleOverrides: {
        root: {
          color: '#475569',
          '&:hover': { backgroundColor: 'rgba(37, 99, 235, 0.07)', color: '#2563eb' },
        },
      },
    },
    MuiMenu: {
      styleOverrides: {
        paper: {
          backgroundColor: '#ffffff',
          backgroundImage: 'none',
          border: '1px solid rgba(15, 23, 42, 0.09)',
          boxShadow: '0 8px 24px rgba(15, 23, 42, 0.12)',
          borderRadius: 10,
        },
      },
    },
    MuiDialog: {
      styleOverrides: {
        paper: {
          backgroundColor: '#ffffff',
          backgroundImage: 'none',
          color: '#1e293b',
          borderRadius: 14,
          boxShadow: '0 20px 48px rgba(15, 23, 42, 0.18)',
        },
      },
    },
    MuiDrawer: {
      styleOverrides: {
        paper: {
          backgroundColor: '#ffffff',
          backgroundImage: 'none',
          color: '#1e293b',
        },
      },
    },
    MuiTableCell: {
      styleOverrides: {
        root: {
          borderBottomColor: 'rgba(15, 23, 42, 0.07)',
          color: '#1e293b',
        },
        head: {
          backgroundColor: '#f8fafc',
          color: '#475569',
          fontWeight: 600,
        },
      },
    },
    MuiTooltip: {
      styleOverrides: {
        tooltip: {
          backgroundColor: '#1e293b',
          color: 'var(--color-text-primary)',
          fontSize: 12,
          borderRadius: 6,
        },
      },
    },
    MuiTab: {
      styleOverrides: {
        root: {
          textTransform: 'none',
          fontWeight: 500,
          '&.Mui-selected': { color: '#2563eb' },
        },
      },
    },
  },
});

export default lightTheme;
