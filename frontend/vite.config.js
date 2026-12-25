import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    // pixi 相关包统一成一个实例，避免 renderer 和纹理来自两套 pixi
    dedupe: [
      'pixi.js',
      '@pixi/core',
      '@pixi/ticker',
      '@pixi/display',
      '@pixi/sprite',
      '@pixi/loaders',
      '@pixi/utils',
      '@pixi/math',
    ],
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8081',
        changeOrigin: true,
      },
    },
  },
})
