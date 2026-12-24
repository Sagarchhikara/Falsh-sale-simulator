import { useQueryClient } from '@tanstack/react-query'
import { Link, useLocation } from 'react-router'
import { setSession, useSession } from '../lib/session'

export function Header() {
  const session = useSession()
  const queries = useQueryClient()
  const { pathname } = useLocation()
  const dark = pathname === '/' || pathname.startsWith('/race')
  const link = 'inline-flex min-h-11 items-center underline-offset-4 hover:underline'
  return (
    <header className={dark ? 'bg-night text-cream' : 'border-b border-line'}>
      <nav aria-label="Main" className={`mx-auto flex flex-wrap items-center gap-x-5 px-4 py-1.5 ${pathname.startsWith('/race') ? 'max-w-[1300px]' : 'max-w-6xl'}`}>
        <Link to="/" className={`${link} mr-auto font-display text-lg font-bold`}>
          Flash sale
        </Link>
        {session?.role === 'BUYER' && (
          <Link to="/orders" className={link}>
            My orders
          </Link>
        )}
        {session?.role === 'ADMIN' && (
          <>
            <Link to="/admin/sales" className={link}>
              Sales
            </Link>
            <Link to="/admin/runs" className={link}>
              Load tests
            </Link>
          </>
        )}
        {session ? (
          <button
            className={link}
            onClick={() => {
              setSession(null)
              queries.clear()
            }}
          >
            Log out
          </button>
        ) : (
          <Link to="/login" state={{ from: pathname }} className={link}>
            Log in
          </Link>
        )}
        <Link
          to="/race"
          className={`inline-flex min-h-10 items-center rounded-full px-4 font-semibold ${dark ? 'bg-cream text-night' : 'bg-night text-cream'}`}
        >
          Watch the race
        </Link>
      </nav>
    </header>
  )
}
