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
export default defineConfig(({ mode }) => ({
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
    // 分析工具与图片压缩只在 `--mode analyze` 时启用，生产构建不带：
    // · visualizer 产出 dist/stats.html（约 3.8MB），会被整目录 COPY 进 nginx 镜像
    //   且可公网访问，等于公开前端模块结构；其 7.0.1 在容器内还会因 path.join
    //   收到非字符串而抛错，直接拖垮整个构建。
    // · viteImagemin 依赖 pngquant/gifsicle/jpegtran 的 native 二进制，这些包的
    //   postinstall 要从 GitHub 下载预编译包，国内失败后回退本地编译又缺库
    //   ⇒ pnpm install 直接 exit 1。
    ...(mode === 'analyze'
      ? [
          visualizer({
            open: false,
            gzipSize: true,
            brotliSize: true,
            filename: 'dist/stats.html',
          }),
          viteImagemin({
            gifsicle: { optimizationLevel: 7, interlaced: false },
            optipng: { optimizationLevel: 7 },
            mozjpeg: { quality: 80 },
            pngquant: { quality: [0.8, 0.9], speed: 4 },
            svgo: {
              plugins: [
                { name: 'removeViewBox', active: false },
                { name: 'removeEmptyAttrs', active: false },
              ],
            },
          }),
        ]
      : []),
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
  // 生产构建剔除调试语句（等价原先 terser 的 drop_console/drop_debugger，
  // 但保留 console.error/warn 便于线上排障）。
  esbuild: {
    drop: ['debugger'],
    pure: ['console.log', 'console.debug'],
  },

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

    // 压缩配置：用 esbuild（Vite 默认）而非 terser。
    // terser 与 manualChunks 一起用时，会把不同作用域的变量重命名为同名——实测
    // dashboard 模块里外层 `B(...)` 与 setup 内 `const B=e()` 撞名，生产报
    // "Cannot access 'B' before initialization"（TDZ）白屏；dev 不打包所以正常。
    // esbuild 的作用域/重命名处理更稳，且是 Vite 官方默认。console 剔除见顶层 esbuild 配置。
    minify: 'esbuild',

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

        // 代码分割策略：不再手动 manualChunks。
        // 原配置按目录把业务模块硬拆成 dashboard-module / common-components / api-module /
        // common-utils 等，但这些模块之间存在循环依赖；硬拆后 Rollup 无法保证跨 chunk 的
        // 初始化顺序，生产构建报 "Cannot access 'X' before initialization"（TDZ）白屏
        // （dev 不打包拆分所以正常，已用 Playwright 无头浏览器复现实证）。
        // 交给 Rollup 按 import 图自动分组：依赖顺序由它保证，路由级动态 import 仍会拆包。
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
  // renderBuiltUrl 已移除。自定义的 `new URL(filename, import.meta.url)` 有两个硬伤：
  //  1) filename 是相对路径（js/xxx.js），经 import.meta.url 解析会得到 js/js/xxx.js；
  //  2) 它改写了 __vite__mapDeps 的依赖映射，导致动态 chunk 的预加载/加载顺序错乱，
  //     生产实测报 "Cannot access 'B' before initialization"（TDZ）白屏。
  // 恢复 Vite 默认的资源 URL 处理（基于 base，默认 '/'）：根路径部署最稳。
}))