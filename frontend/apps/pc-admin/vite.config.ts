import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { AntDesignVueResolver } from 'unplugin-vue-components/resolvers'
import viteCompression from 'vite-plugin-compression'
import { visualizer } from 'rollup-plugin-visualizer'
import viteImagemin from 'vite-plugin-imagemin'

// Node 18+ 对 localhost 可能优先解析 IPv6(::1)，而后端只监听 IPv4 ⇒ ECONNREFUSED。
// 与其余各端统一用 127.0.0.1，并允许 VITE_API_TARGET 覆盖。
const apiTarget = process.env.VITE_API_TARGET || 'http://127.0.0.1:5655'

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [
    vue(),
    AutoImport({
      imports: ['vue', 'vue-router', 'pinia', { 'vue-i18n': ['useI18n'] }],
      dts: 'src/auto-imports.d.ts',
    }),
    Components({
      resolvers: [
        AntDesignVueResolver({
          importStyle: false, // 使用 CSS-in-JS（按需引入样式）
        }),
      ],
      dts: 'src/components.d.ts',
    }),
    // Gzip 压缩
    viteCompression({
      algorithm: 'gzip',
      threshold: 10240, // 大于 10KB 的文件压缩
      deleteOriginFile: false,
    }),
    // Brotli 压缩（更好的压缩率）
    viteCompression({
      algorithm: 'brotliCompress',
      threshold: 10240,
      deleteOriginFile: false,
    }),
    // 性能分析（仅生产环境）
    visualizer({
      open: false,
      gzipSize: true,
      brotliSize: true,
      filename: 'dist/stats.html',
    }),
    // 图片优化
    viteImagemin({
      gifsicle: {
        optimizationLevel: 7,
        interlaced: false,
      },
      optipng: {
        optimizationLevel: 7,
      },
      mozjpeg: {
        quality: 80,
      },
      pngquant: {
        quality: [0.8, 0.9],
        speed: 4,
      },
      svgo: {
        plugins: [
          {
            name: 'removeViewBox',
            active: false,
          },
          {
            name: 'removeEmptyAttrs',
            active: false,
          },
        ],
      },
    }),
  ],

  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
      '@ai-ready/components': resolve(__dirname, '../../packages/components/src'),
      '@ai-ready/utils': resolve(__dirname, '../../packages/utils/src'),
      '@ai-ready/styles': resolve(__dirname, '../../packages/styles/src'),
    },
  },

  // CSS 配置
  css: {
    // CSS 预处理器配置
    preprocessorOptions: {
      less: {
        javascriptEnabled: true,
      },
    },
    // 开发时的 CSS source map
    devSourcemap: false,
    // 模块化 CSS（更好的 tree-shaking）
    modules: {
      scopeBehaviour: 'local',
    },
  },

  server: {
    port: 5656,
    host: true, // 允许外部访问
    open: false, // 不自动打开浏览器
    headers: {
      'Cache-Control': 'no-store, no-cache, must-revalidate, max-age=0',
      'Pragma': 'no-cache',
      'Expires': '0'
    },
    proxy: {
      '/api/erp/mall': {
        target: apiTarget,
        changeOrigin: true,
        configure: (proxy) => {
          proxy.on('proxyRes', (proxyRes) => {
            proxyRes.headers['Cache-Control'] = 'no-store, no-cache, must-revalidate, max-age=0';
            proxyRes.headers['Pragma'] = 'no-cache';
            proxyRes.headers['Expires'] = '0';
          });
        },
      },
      '/api': {
        target: apiTarget,
        changeOrigin: true,
        configure: (proxy) => {
          proxy.on('proxyRes', (proxyRes) => {
            // 确保所有代理响应都带防缓存头，避免浏览器缓存错误响应
            proxyRes.headers['Cache-Control'] = 'no-store, no-cache, must-revalidate, max-age=0';
            proxyRes.headers['Pragma'] = 'no-cache';
            proxyRes.headers['Expires'] = '0';
          });
        },
      },
      '/ws': {
        target: apiTarget,
        ws: true,
        changeOrigin: true,
      },
    },
    // 预热常用文件（提升开发启动速度）
    warmup: {
      clientFiles: [
        './src/main.ts',
        './src/App.vue',
        './src/router/index.ts',
        './src/stores/user.ts',
      ],
    },
  },

  // 构建优化
  build: {
    // 目标浏览器
    target: 'es2020',

    // 输出目录
    outDir: 'dist',

    // 静态资源目录
    assetsDir: 'assets',

    // 是否生成 source map
    sourcemap: false,

    // chunk 大小警告阈值（降低到 500KB）
    chunkSizeWarningLimit: 500,

    // 注：原先这里写了 Nuxt 风格的 `typescript.ignoreBuildErrors`，Vite 并不识别该配置
    //（既不报错也不生效），容易让人误以为构建阶段已关掉类型检查。类型门禁统一走
    // `vue-tsc --noEmit`（CI 的 frontend-typecheck 作业，棘轮基线为 0 错误）。

    // 压缩配置
    minify: 'terser',
    terserOptions: {
      compress: {
        // 生产环境移除 console
        drop_console: true,
        drop_debugger: true,
        // 移除注释
        pure_funcs: ['console.log'],
      },
      format: {
        // 移除注释
        comments: false,
      },
    },

    // Rollup 配置
    rollupOptions: {
      output: {
        // 入口文件名
        entryFileNames: 'js/[name]-[hash].js',

        // chunk 文件名
        chunkFileNames: 'js/[name]-[hash].js',

        // 静态资源文件名
        assetFileNames: (assetInfo) => {
          const info = assetInfo.name.split('.')
          const ext = info[info.length - 1]

          if (/png|jpe?g|gif|svg|webp|ico/.test(ext)) {
            return 'images/[name]-[hash].[ext]'
          }
          if (/woff2?|eot|ttf|otf/.test(ext)) {
            return 'fonts/[name]-[hash].[ext]'
          }
          if (/css/.test(ext)) {
            return 'css/[name]-[hash].[ext]'
          }
          return 'assets/[name]-[hash].[ext]'
        },

        // 代码分割策略
        manualChunks: (id) => {
          // 第三方库分割
          if (id.includes('node_modules')) {
            // Ant Design Vue 相关
            if (id.includes('ant-design-vue') || id.includes('@ant-design')) {
              return 'antd'
            }

            // Vue 核心库
            if (id.includes('vue') || id.includes('vue-router') || id.includes('pinia')) {
              return 'vue-vendor'
            }

            // 工具库
            if (id.includes('lodash') || id.includes('dayjs') || id.includes('axios')) {
              return 'utils-vendor'
            }

            // 图表库（如果使用）
            if (id.includes('echarts') || id.includes('chart')) {
              return 'charts-vendor'
            }

            // 其他第三方库
            return 'vendor'
          }

          // 业务模块分割
          if (id.includes('src/views/erp')) {
            return 'erp-module'
          }
          if (id.includes('src/views/crm')) {
            return 'crm-module'
          }
          if (id.includes('src/views/system')) {
            return 'system-module'
          }
          if (id.includes('src/views/dashboard')) {
            return 'dashboard-module'
          }

          // API 模块
          if (id.includes('src/api')) {
            return 'api-module'
          }

          // 公共组件
          if (id.includes('src/components') || id.includes('src/layouts')) {
            return 'common-components'
          }

          // 工具函数
          if (id.includes('src/utils') || id.includes('src/composables')) {
            return 'common-utils'
          }
        },
      },
    },
  },

  // 优化依赖预构建
  optimizeDeps: {
    include: [
      'vue',
      'vue-router',
      'pinia',
      'vue-i18n',
      'ant-design-vue',
      '@ant-design/icons-vue',
      'axios',
      'dayjs',
      'lodash-es',
      'nprogress',
    ],
    exclude: [],
  },

  // 实验性功能
  experimental: {
    renderBuiltUrl: (filename, { hostType }) => {
      if (hostType === 'js') {
        return { runtime: `new URL(${filename}, import.meta.url).href` }
      }
      return { relative: filename }
    },
  },
})