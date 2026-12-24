import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  // CORS allows only port 5173, so fail instead of silently moving to another port.
  server: { strictPort: true },
})
