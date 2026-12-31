import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import type { Plugin } from 'vite';
import path from 'path';
import { VitePWA } from 'vite-plugin-pwa';

/**
 * PHASE130: CSP nonce 占位符注入插件
 *
 * 目的：为 CSP 的 style-src 提供 nonce 机制，从而移除 'unsafe-inline'
 *
 * 设计：构建期只注入占位符 `__CSP_NONCE__`，真实 nonce 由容器启动时
 * （render_nginx.py）生成并替换。这样每次容器启动 nonce 都会变化，
 * 而非烧进镜像被所有部署/会话长期共享。
 *
 * 回退：若容器启动替换失败，占位符会残留在 meta 中，但 render_nginx.py
 * 会同时把 CSP 降级为 'unsafe-inline'，此时 Emotion 注入的 style 仍被放行，
 * 不会出现白屏。
 */
function noncePlugin(): Plugin {
  const NONCE_PLACEHOLDER = '__CSP_NONCE__';

  return {
    name: 'vite-plugin-nonce',

    transformIndexHtml(html: string) {
      return html.replace(
        '<head>',
        `<head>\n    <meta name="csp-nonce" content="${NONCE_PLACEHOLDER}" />\n`,
      );
    },
  };
}

export default defineConfig({
  plugins: [
    react(),
    noncePlugin(),
    VitePWA({
      registerType: 'autoUpdate',
      includeAssets: ['favicon.svg', 'vite.svg'],
      manifest: {
        name: 'DBCool · 业务协同平台',
        short_name: 'DBCool',
        description: '低代码业务协同平台，支持业务表格、表单、流程审批、Wiki 知识库与数据看板',
        theme_color: '#2563eb',
        background_color: '#F3F5F9',
        display: 'standalone',
        start_url: '/',
        lang: 'zh-CN',
        categories: ['productivity', 'business', 'developer tools'],
        icons: [
          { src: '/pwa-192x192.png', sizes: '192x192', type: 'image/png' },
          { src: '/pwa-512x512.png', sizes: '512x512', type: 'image/png' },
          { src: '/maskable-icon-512x512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
        ],
        shortcuts: [
          {
            name: '工作台',
            short_name: '工作台',
            url: '/workbench',
            icons: [{ src: '/pwa-192x192.png', sizes: '192x192', type: 'image/png' }],
          },
          {
            name: '即时通讯',
            short_name: 'IM',
            url: '/im',
            icons: [{ src: '/pwa-192x192.png', sizes: '192x192', type: 'image/png' }],
          },
        ],
        screenshots: [],
      },
      workbox: {
        globPatterns: ['**/*.{js,css,html,svg,png,jpg,jpeg,gif,webp,woff,woff2,ttf,eot,otf}'],
        navigateFallback: '/index.html',
      },
      devOptions: {
        enabled: false,
      },
    }),
  ],
  define: {
    global: 'globalThis',
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: {
    port: 5173,
    host: true,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, '/api'),
      },
      '/api/ai': {
        target: 'http://localhost:8000',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/ai/, '/api/ai'),
      },
      '/ws': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        ws: true,
      },
      '/ws/huddle': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        ws: true,
      },
    },
  },
  build: {
    outDir: 'dist',
    sourcemap: true,
    rollupOptions: {
      output: {
        manualChunks: {
          'react-vendor': ['react', 'react-dom', 'react-router-dom'],
          // PHASE133: MUI 全家桶独立分包（约 150-200KB），避免打散到主 bundle
          'mui-vendor': [
            '@mui/material',
            '@mui/icons-material',
            '@mui/system',
            '@emotion/react',
            '@emotion/styled',
            '@emotion/cache',
          ],
          'reactflow-vendor': ['reactflow'],
          'form-vendor': ['react-hook-form', '@hookform/resolvers', 'zod'],
          'state-vendor': ['zustand', '@tanstack/react-query'],
          'ui-vendor': ['lucide-react'],
        },
      },
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
    pool: 'forks',
    isolate: true,
    sequence: { concurrent: false },
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    exclude: ['node_modules', 'dist', '.vscode-server'],
    coverage: {
      provider: 'v8',
      reporter: ['text', 'html', 'lcov'],
      reportsDirectory: './coverage',
      include: ['src/**/*.{ts,tsx}'],
      exclude: [
        'src/**/*.test.{ts,tsx}',
        'src/**/*.spec.{ts,tsx}',
        'src/test-setup.ts',
        // PHASE132 覆盖率口径豁免（方案 B）：以下两类为**确实不适合 jsdom 单测**的
        // 重型交互 UI，强行补测只能写出"假断言"（如 expect(true).toBe(true)）充数，
        // 反而虚增覆盖率。故在统计口径中明确豁免，并在 BASELINE.md 2.3 注明理由。
        //  1) 协同富文本编辑器：依赖 Yjs/CRDT 实时协同 + 大量 contenteditable 行为，
        //     jsdom 无真实选区/输入事件，单测无法覆盖其真实交互路径。
        'src/components/wiki/NotionStyleEditor.tsx',
        //  2) 音视频通话面板：依赖 WebRTC（RTCPeerConnection / getUserMedia / 媒体流）
        //     与原生 WS 信令，jsdom 无 MediaDevices 与 RTCPeerConnection 实现。
        'src/features/im/HuddlePanel.tsx',
        'src/main.tsx',
        'src/router.tsx',
        'src/types/**',
      ],
    },
  },
});
