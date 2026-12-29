import './index.css'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Analytics } from '@vercel/analytics/react'
import { SpeedInsights } from '@vercel/speed-insights/react'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { ApiError } from './api/client'
import { App } from './App'

// 'always' makes an offline request fail at once. The default holds it back and sends it later,
// so an offline "Buy now" would buy by itself when the connection returns.
const queries = new QueryClient({
  defaultOptions: {
    mutations: { networkMode: 'always' },
    queries: {
      networkMode: 'always',
      refetchOnReconnect: true,
      // Asking again helps only when no clear answer came.
      retry: (failures, error) => failures < 2 && error instanceof ApiError && (error.status === 0 || error.status >= 500),
    },
  },
})

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queries}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
      {/* Vercel's visitor counts and page speed. They do nothing outside a Vercel deployment. */}
      <Analytics />
      <SpeedInsights />
    </QueryClientProvider>
  </StrictMode>,
)
