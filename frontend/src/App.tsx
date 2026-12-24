import { lazy, Suspense } from 'react'
import { Link, Route, Routes } from 'react-router'
import { Header } from './components/Header'
import { RequireRole } from './components/RequireRole'
import { Loading, Page } from './components/Status'
import { AdminSalePage } from './features/admin/AdminSalePage'
import { AdminSalesPage } from './features/admin/AdminSalesPage'
import { LoginPage, RegisterPage } from './features/auth/AuthPages'
import { OrderPage } from './features/orders/OrderPage'
import { OrdersPage } from './features/orders/OrdersPage'
import { RacePage } from './features/race/RacePage'
import { HomePage } from './features/sales/HomePage'
import { SalePage } from './features/sales/SalePage'

// Loaded only when opened, because the chart library is large and visitors don't need it.
const RunsPage = lazy(() => import('./features/runs/RunsPage'))

export function App() {
  return (
    <>
      <Header />
      <Routes>
        <Route path="/" element={<HomePage />} />
        <Route path="/race" element={<RacePage />} />
        <Route path="/race/:id" element={<RacePage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/register" element={<RegisterPage />} />
        <Route path="/sales/:id" element={<SalePage />} />
        <Route path="/orders" element={<RequireRole role="BUYER"><OrdersPage /></RequireRole>} />
        <Route path="/orders/:id" element={<RequireRole role="BUYER"><OrderPage /></RequireRole>} />
        <Route path="/admin/sales" element={<RequireRole role="ADMIN"><AdminSalesPage /></RequireRole>} />
        <Route path="/admin/sales/new" element={<RequireRole role="ADMIN"><AdminSalePage /></RequireRole>} />
        <Route path="/admin/sales/:id" element={<RequireRole role="ADMIN"><AdminSalePage /></RequireRole>} />
        <Route
          path="/admin/runs"
          element={
            <RequireRole role="ADMIN">
              <Suspense fallback={<Page title="Load tests" wide><Loading what="charts" /></Page>}>
                <RunsPage />
              </Suspense>
            </RequireRole>
          }
        />
        <Route
          path="*"
          element={
            <Page title="Page not found">
              <Link to="/" className="underline">Go to the home page</Link>
            </Page>
          }
        />
      </Routes>
    </>
  )
}
