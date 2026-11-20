import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { VantResolver } from '@vant/auto-import-resolver'
import { resolve } from 'path'

export default defineConfig({
  plugins: [
    vue(),
    Components({
      resolvers: [VantResolver()]
    })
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
    port: 5657,
    host: true,
    // 全量真实接口走 core-api（5655），与 pc-admin 的代理保持一致。
    // src/api/index.ts 与 src/api/workflow.ts 的 baseURL 均为真实前缀 `/api`，必须靠这条代理才能联通。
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