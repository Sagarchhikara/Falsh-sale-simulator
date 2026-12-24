import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { get } from '../../api/client'
import type { Sale } from '../../api/types'
import { ProductImage } from '../../components/ProductImage'
import { ErrorNote, Loading } from '../../components/Status'
import { formatPaise } from '../../lib/money'
import { formatDateTime } from '../../lib/time'
import { RaceBanner } from '../race/RaceBanner'

export function HomePage() {
  const sales = useQuery({ queryKey: ['sales'], queryFn: () => get<Sale[]>('/api/sales') })
  return (
    <main>
      <title>Flash sale</title>
      <RaceBanner />
      <section className="mx-auto max-w-6xl px-4 py-10">
        <h2 className="mb-5 font-display text-2xl font-bold">Sales</h2>
        {sales.isPending && <Loading what="sales" />}
        {sales.error && <ErrorNote error={sales.error} retry={sales.refetch} />}
        {sales.data?.length === 0 && <p>No sales are planned right now.</p>}
        <ul className="grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
          {sales.data?.map((sale) => (
            <li key={sale.id}>
              <Link to={`/sales/${sale.id}`} className="card block h-full hover:border-night">
                <ProductImage url={sale.product.imageUrl} name={sale.product.name} className="mb-4 h-40" />
                <h3 className="font-display text-xl font-bold">{sale.product.name}</h3>
                <p className="mt-1">{formatPaise(sale.pricePaise)}</p>
                <p className="mt-2 text-ink">
                  {sale.phase === 'UPCOMING' && `Starts ${formatDateTime(sale.startsAt)}`}
                  {sale.phase === 'OPEN' && `Open now, ${sale.availableStock} of ${sale.totalStock} left`}
                  {sale.phase === 'SOLD_OUT' && 'Sold out'}
                </p>
              </Link>
            </li>
          ))}
        </ul>
      </section>
    </main>
  )
}
