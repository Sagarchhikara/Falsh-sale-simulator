import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { get } from '../../api/client'
import type { OrderPage } from '../../api/types'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatPaise } from '../../lib/money'
import { formatCountdown, formatDateTime, useServerNow } from '../../lib/time'
import { statusText } from './status'

export function OrdersPage() {
  const [search] = useSearchParams()
  const page = Math.max(0, Number(search.get('page')) || 0)
  const now = useServerNow()
  const orders = useQuery({
    queryKey: ['orders', 'page', page],
    queryFn: () => get<OrderPage>(`/api/orders?page=${page}`),
    refetchInterval: 5000,
  })
  return (
    <Page title="My orders">
      {orders.isPending && <Loading what="your orders" />}
      {orders.error && <ErrorNote error={orders.error} retry={orders.refetch} />}
      {orders.data?.orders.length === 0 && (
        <p>
          No orders here yet. <Link to="/" className="underline">See the sales</Link>
        </p>
      )}
      <ul className="grid gap-3">
        {orders.data?.orders.map((order) => {
          const left = Date.parse(order.expiresAt) - now
          return (
            <li key={order.id}>
              <Link to={`/orders/${order.id}`} className="card flex flex-wrap items-baseline gap-x-6 gap-y-1 hover:border-night">
                <span className="mr-auto font-display text-lg font-bold">{order.productName}</span>
                <span>{formatPaise(order.pricePaise)}</span>
                <span className="font-semibold tabular-nums">
                  {statusText(order)}
                  {order.status === 'RESERVED' && left > 0 && `, ${formatCountdown(left)} left`}
                </span>
                <span className="w-full text-sm text-ink">{formatDateTime(order.createdAt)}</span>
              </Link>
            </li>
          )
        })}
      </ul>
      <nav aria-label="Pages" className="mt-6 flex gap-3">
        {page > 0 && <Link className="btn-quiet" to={`?page=${page - 1}`}>Newer</Link>}
        {orders.data?.hasMore && <Link className="btn-quiet" to={`?page=${page + 1}`}>Older</Link>}
      </nav>
    </Page>
  )
}
