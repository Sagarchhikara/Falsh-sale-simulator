import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { type FormEvent, type ReactNode, useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { ApiError, get, post, request } from '../../api/client'
import type { AdminSale, Product, SaleStats } from '../../api/types'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatPaise } from '../../lib/money'
import { formatDateTime } from '../../lib/time'
import { SaleActions } from './AdminSalesPage'

export function AdminSalePage() {
  const { id } = useParams()
  const sales = useQuery({ queryKey: ['admin-sales'], queryFn: () => get<AdminSale[]>('/api/admin/sales'), enabled: !!id })
  if (!id) return <Page title="New sale"><SaleForm /></Page>
  if (!sales.data) {
    return <Page title="Sale">{sales.error ? <ErrorNote error={sales.error} retry={sales.refetch} /> : <Loading what="the sale" />}</Page>
  }
  const sale = sales.data.find((candidate) => candidate.id === id)
  if (!sale) return <Page title="Sale"><p>This sale doesn't exist.</p></Page>
  return (
    <Page title={sale.productName}>
      <p className="mb-3 font-semibold">{sale.status}</p>
      <SaleActions sale={sale} />
      <div className="mt-6">{sale.status === 'DRAFT' ? <SaleForm sale={sale} /> : <Stats sale={sale} />}</div>
    </Page>
  )
}

function Stats({ sale }: { sale: AdminSale }) {
  const stats = useQuery({
    queryKey: ['stats', sale.id],
    queryFn: () => get<SaleStats>(`/api/admin/sales/${sale.id}/stats`),
    refetchInterval: 2000,
  })
  if (!stats.data) return stats.error ? <ErrorNote error={stats.error} retry={stats.refetch} /> : <Loading what="numbers" />
  const { data } = stats
  const rows: [string, ReactNode][] = [
    ['Total stock', data.total],
    ['Available', data.available],
    ['Held', data.held],
    ['Paid', data.paid],
    ['Expired', data.expired],
    ['Cancelled', data.cancelled],
    ['Oversold by', data.oversoldBy],
    ['Strategy', sale.strategy],
    ['Hold time', `${sale.holdSeconds} seconds`],
    ['Price', formatPaise(sale.pricePaise)],
    ['Starts', formatDateTime(sale.startsAt)],
    ['Ends', formatDateTime(sale.endsAt)],
  ]
  return (
    <dl className="card grid grid-cols-[auto_1fr] gap-x-8 gap-y-2 tabular-nums">
      {rows.map(([name, value]) => (
        <div key={name} className="contents">
          <dt className="text-ink">{name}</dt>
          <dd className="font-semibold">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

/** An ISO time as the local value that <input type="datetime-local"> expects. */
function toLocalInput(time: number) {
  return new Date(time - new Date(time).getTimezoneOffset() * 60000).toISOString().slice(0, 16)
}

function SaleForm({ sale }: { sale?: AdminSale }) {
  const navigate = useNavigate()
  const queries = useQueryClient()
  const products = useQuery({ queryKey: ['products'], queryFn: () => get<Product[]>('/api/admin/products') })
  const [productId, setProductId] = useState(sale?.productId ?? '')
  const isNewProduct = productId === 'new' || products.data?.length === 0

  const save = useMutation({
    mutationFn: async (form: FormData) => {
      const text = (name: string) => String(form.get(name))
      let product = productId
      if (isNewProduct) {
        const created = await post<Product>('/api/admin/products', {
          name: text('name'),
          description: text('description'),
          imageUrl: text('imageUrl'),
          pricePaise: Math.round(Number(text('price')) * 100),
        })
        // If saving the sale fails, the next try must not create the product again.
        product = created.id
        await queries.invalidateQueries({ queryKey: ['products'] })
        setProductId(created.id)
      }
      const body = {
        productId: product,
        totalStock: Number(text('totalStock')),
        startsAt: new Date(text('startsAt')).toISOString(),
        endsAt: new Date(text('endsAt')).toISOString(),
        holdSeconds: Number(text('holdSeconds')),
        strategy: text('strategy'),
      }
      return sale ? request<AdminSale>('PUT', `/api/admin/sales/${sale.id}`, body) : post<AdminSale>('/api/admin/sales', body)
    },
    onSuccess: async (saved) => {
      await queries.invalidateQueries({ queryKey: ['admin-sales'] })
      if (!sale) navigate(`/admin/sales/${saved.id}`)
    },
  })

  const errors = save.error instanceof ApiError ? save.error.body.errors : undefined
  const field = (name: string, label: string, input: ReactNode) => (
    <label className="grid gap-1 font-medium">
      {label}
      {input}
      {errors?.[name] && <span className="text-danger">{label} {errors[name]}</span>}
    </label>
  )
  if (products.isPending) return <Loading what="products" />
  if (products.error) return <ErrorNote error={products.error} retry={products.refetch} />
  return (
    <form
      className="grid gap-4"
      onSubmit={(event: FormEvent<HTMLFormElement>) => {
        event.preventDefault()
        save.mutate(new FormData(event.currentTarget))
      }}
    >
      {field('productId', 'Product', (
        <select className="field" value={isNewProduct ? 'new' : productId} onChange={(e) => setProductId(e.target.value)} required>
          <option value="" disabled>Choose a product</option>
          {products.data.map((product) => (
            <option key={product.id} value={product.id}>{product.name}, {formatPaise(product.pricePaise)}</option>
          ))}
          <option value="new">Add a new product</option>
        </select>
      ))}
      {isNewProduct && (
        <fieldset className="card grid gap-4">
          <legend className="px-1 font-semibold">New product</legend>
          {field('name', 'Name', <input className="field" name="name" required />)}
          {field('description', 'Description', <textarea className="field" name="description" required />)}
          {field('imageUrl', 'Image address', <input className="field" name="imageUrl" placeholder="https://..." required />)}
          {field('pricePaise', 'Price in rupees', <input className="field" name="price" type="number" min="0.01" step="0.01" required />)}
        </fieldset>
      )}
      <div className="grid gap-4 sm:grid-cols-2">
        {field('totalStock', 'Stock', <input className="field" name="totalStock" type="number" min="0" defaultValue={sale?.totalStock ?? 100} required />)}
        {field('holdSeconds', 'Hold time in seconds (60 to 900)', <input className="field" name="holdSeconds" type="number" min="60" max="900" defaultValue={sale?.holdSeconds ?? 300} required />)}
        {field('startsAt', 'Starts', <input className="field" name="startsAt" type="datetime-local" defaultValue={toLocalInput(sale ? Date.parse(sale.startsAt) : Date.now())} required />)}
        {field('endsAt', 'Ends', <input className="field" name="endsAt" type="datetime-local" defaultValue={toLocalInput(sale ? Date.parse(sale.endsAt) : Date.now() + 3600_000)} required />)}
        {field('strategy', 'Strategy', (
          <select className="field" name="strategy" defaultValue={sale?.strategy ?? 'ATOMIC'}>
            <option value="ATOMIC">ATOMIC: one UPDATE</option>
            <option value="ROW_LOCK">ROW_LOCK: lock the row first</option>
            <option value="REDIS">REDIS: a fast gate, then ATOMIC</option>
            <option value="QUEUE">QUEUE: a ticket now, the answer a little later</option>
          </select>
        ))}
      </div>
      {save.error && !errors && <ErrorNote error={save.error} />}
      {save.isSuccess && <p role="status">Draft saved.</p>}
      <button className="btn justify-self-start" disabled={save.isPending}>{save.isPending ? 'Saving...' : 'Save draft'}</button>
    </form>
  )
}
