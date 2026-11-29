import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueRouter from 'vue-router/vite'
import vueLayouts from 'vite-plugin-vue-layouts'
import ui from '@nuxt/ui/vite'

import { fileURLToPath } from 'node:url'

// https://vitejs.dev/config/
export default defineConfig(({ command, mode }) => ({
  cacheDir: process.env.AI_QA_VITE_CACHE_DIR || 'node_modules/.vite',
  plugins: [
    vueRouter({
      dts: fileURLToPath(new URL('./src/route-map.d.ts', import.meta.url))
    }),
    vueLayouts(),
    vue(),

    ui({
      // Generate declarations in development; concurrent production bundles
      // must not race to overwrite the same files on Windows.
      dts: command === 'serve',
      prose: true,
      ui: {
        colors: {
          primary: 'blue',
          neutral: 'zinc'
        }
      }
    }),
  ],
  build: { outDir: process.env.AI_QA_BUILD_DIR || 'dist' },
  server: {
    fs: { allow: [fileURLToPath(new URL('.', import.meta.url)), fileURLToPath(new URL('./node_modules', import.meta.url))] },
    host: '127.0.0.1',
    port: 5173,
    proxy: {
      '/api': { target: loadEnv(mode, process.cwd(), '').JAVA_BACKEND_URL || 'http://127.0.0.1:8080', changeOrigin: false }
    }
  }
}))

