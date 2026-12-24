import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router'
import { get, post } from '../../api/client'
import type { AdminSale } from '../../api/types'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatDateTime } from '../../lib/time'

const ACTIONS: Record<AdminSale['status'], string[]> = {
  DRAFT: ['publish'],
  PUBLISHED: ['pause', 'end'],
  PAUSED: ['resume', 'end'],
  ENDED: [],
}

export function SaleActions({ sale }: { sale: AdminSale }) {
  const queries = useQueryClient()
  const act = useMutation({
    mutationFn: (action: string) => post(`/api/admin/sales/${sale.id}/${action}`),
    onSettled: () => queries.invalidateQueries({ queryKey: ['admin-sales'] }),
  })
  return (
    <div className="flex flex-wrap items-center gap-2">
      {ACTIONS[sale.status].map((action) => (
        <button
          key={action}
          className="btn-quiet capitalize"
          disabled={act.isPending}
          onClick={() => {
            if (action !== 'end' || confirm(`End the sale of ${sale.productName}? It can't be reopened.`)) act.mutate(action)
          }}
        >
          {action}
        </button>
      ))}
      {act.error && <ErrorNote error={act.error} />}
    </div>
  )
}

export function AdminSalesPage() {
  const sales = useQuery({ queryKey: ['admin-sales'], queryFn: () => get<AdminSale[]>('/api/admin/sales') })
  return (
    <Page title="Sales" wide>
      <Link to="/admin/sales/new" className="btn mb-6">New sale</Link>
      {sales.isPending && <Loading what="sales" />}
      {sales.error && <ErrorNote error={sales.error} retry={sales.refetch} />}
      {sales.data?.length === 0 && <p>No sales yet.</p>}
      <ul className="grid gap-3">
        {sales.data?.map((sale) => (
          <li key={sale.id} className="card flex flex-wrap items-center gap-x-6 gap-y-3">
            <div className="mr-auto">
              <Link to={`/admin/sales/${sale.id}`} className="font-display text-lg font-bold underline underline-offset-4">
                {sale.productName}
              </Link>
              <p className="text-ink">
                {formatDateTime(sale.startsAt)} to {formatDateTime(sale.endsAt)}
              </p>
            </div>
            <p className="tabular-nums">
              {sale.availableStock} of {sale.totalStock} left
            </p>
            <p className="font-semibold">{sale.status}</p>
            <SaleActions sale={sale} />
          </li>
        ))}
      </ul>
    </Page>
  )
}
