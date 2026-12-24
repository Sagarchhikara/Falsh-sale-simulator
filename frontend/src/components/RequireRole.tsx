import type { ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router'
import { useSession } from '../lib/session'
import { Page } from './Status'

/** Only decides what to show. The server refuses the data itself to anyone without the role. */
export function RequireRole({ role, children }: { role: 'BUYER' | 'ADMIN'; children: ReactNode }) {
  const session = useSession()
  const { pathname } = useLocation()
  if (!session) return <Navigate to="/login" replace state={{ from: pathname }} />
  if (session.role !== role) {
    return (
      <Page title="Not available">
        <p>This page is for {role === 'ADMIN' ? 'admins' : 'buyers'}. Your account can't open it.</p>
      </Page>
    )
  }
  return children
}
