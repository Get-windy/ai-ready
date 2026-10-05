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
    }
  },
  server: {
    port: 3003,
    host: true
  },
  build: {
    outDir: 'dist',
    sourcemap: true
  }
})