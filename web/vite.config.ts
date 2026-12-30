import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react()],
  server: { proxy: { '/api': 'http://localhost:7070', '/live': { target: 'ws://localhost:7070', ws: true } } },
})
