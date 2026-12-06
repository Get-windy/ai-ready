import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { AntDesignVueResolver } from 'unplugin-vue-components/resolvers'
import { resolve } from 'path'

// 伙伴门户独立部署（建议 partner.xxx.com）；开发端口 5662，后端默认 5655。
const apiTarget = process.env.VITE_API_TARGET || 'http://127.0.0.1:5655'

export default defineConfig({
  // 生产挂在现有前端的 /partner/ 子路径；开发时默认根路径。
  // Docker 构建时以 VITE_BASE=/partner/ 传入。
  base: process.env.VITE_BASE || '/',
  plugins: [
    vue(),
    // Ant Design Vue 按需引入：不整包注册，生产包体积只有全量引入的零头
    Components({
      resolvers: [AntDesignVueResolver({ importStyle: false })],
      dts: 'src/components.d.ts'
    })
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
      // 与 PC 管理端、打印端共用同一份设计 token
      '@ai-ready/styles': resolve(__dirname, '../../packages/styles/src')
    }
  },
  server: {
    port: 5662,
    host: true,
    open: false,
    proxy: {
      '/api': {
        target: apiTarget,
        changeOrigin: true
      }
    }
  },
  build: {
    target: 'es2020',
    outDir: 'dist',
    sourcemap: false,
    chunkSizeWarningLimit: 600
  },
  esbuild: {
    drop: ['debugger'],
    pure: ['console.log', 'console.debug']
  }
})
