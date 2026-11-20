import { defineConfig, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { VantResolver } from '@vant/auto-import-resolver'
import { resolve } from 'path'
import { execSync } from 'child_process'
import fs from 'fs'

/**
 * 自定义 Vite 插件: 编译 Service Worker
 *
 * 在生产构建时将 src/sw.ts 编译为独立的 sw.js 文件输出到 dist 目录。
 * 使用 esbuild (Vite 内置依赖) 进行编译，支持 TypeScript 转译和压缩。
 */
function buildServiceWorker(): Plugin {
  return {
    name: 'build-service-worker',
    apply: 'build',
    enforce: 'post',

    closeBundle() {
      const swSource = resolve(__dirname, 'src/sw.ts')
      const swOutput = resolve(__dirname, 'dist/sw.js')

      console.log('\n[build-sw] 编译 Service Worker…')

      try {
        // 查找本地 esbuild 安装路径
        const esbuildPaths = [
          resolve(__dirname, '../../node_modules/.bin/esbuild'),
          resolve(__dirname, '../../node_modules/.pnpm/@esbuild+win32-x64@0.21.5/node_modules/@esbuild/win32-x64/esbuild.exe'),
        ]
        const esbuildPath = esbuildPaths.find(p => fs.existsSync(p))
        const esbuildCmd = esbuildPath ? `"${esbuildPath}"` : 'npx esbuild'

        execSync(
          [
            esbuildCmd,
            `"${swSource}"`,
            '--bundle',
            '--format=iife',
            '--target=es2017',
            '--outfile=' + `"${swOutput}"`,
            '--minify',
          ].join(' '),
          { stdio: 'inherit' },
        )

        // 复制一份到 public 目录方便 dev preview
        const swPublic = resolve(__dirname, 'public/sw.js')
        fs.copyFileSync(swOutput, swPublic)

        console.log(`[build-sw] 完成 → ${swOutput}\n`)
      } catch (err) {
        console.error('[build-sw] 编译失败:', err)

        // 兜底: 如果 esbuild 不可用，使用 public/sw.js 直接复制
        const swFallback = resolve(__dirname, 'public/sw.js')
        if (fs.existsSync(swFallback)) {
          fs.mkdirSync(resolve(__dirname, 'dist'), { recursive: true })
          fs.copyFileSync(swFallback, swOutput)
          console.log('[build-sw] 使用备用 public/sw.js 完成')
        }
      }
    },
  }
}

export default defineConfig({
  plugins: [
    vue(),
    Components({
      resolvers: [VantResolver()]
    }),
    buildServiceWorker(),
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
      '@ai-ready/components': resolve(__dirname, '../../packages/components/src'),
      '@ai-ready/utils': resolve(__dirname, '../../packages/utils/src'),
      '@ai-ready/styles': resolve(__dirname, '../../packages/styles/src'),
    }
  },
  server: {
    port: 5658,
    host: true,
    /**
     * 开发代理（2026-09-26 补）。
     *
     * 商城 C 端的 axios `baseURL` 是**相对路径** `/api/v1/mall`，Origin 即 dev server；
     * 而本应用原先**没配 proxy** ⇒ `npm run dev` 起来后所有接口都打到 vite 自己身上、
     * 必然 404，等于 C 端在本地根本没法联调（此前只能靠部署时的 nginx 兜）。
     *
     * 目标后端可用 `VITE_API_TARGET` 覆盖（默认共享 dev 的 5655），
     * 便于对着自己的独立实例调试；验证脚本就是这么用的。
     * ⚠️ 目标必须写 127.0.0.1 而不是 localhost：Node 18+ 对 localhost 优先解析 IPv6(::1)，
     *    而 Java 应用通常只监听 IPv4 ⇒ 代理报 ECONNREFUSED（2026-09-26 实踩）。
     */
    proxy: {
      '/api': {
        target: process.env.VITE_API_TARGET || 'http://127.0.0.1:5655',
        changeOrigin: true
      }
    }
  },
  build: {
    outDir: 'dist',
    sourcemap: false
  }
})