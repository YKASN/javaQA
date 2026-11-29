import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'node',
    hookTimeout: 30_000,
    include: ['tests/**/*.test.ts'],
    fileParallelism: false,
    pool: 'forks',
  },
})
