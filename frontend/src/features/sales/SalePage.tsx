import { useMutation, useQuery } from '@tanstack/react-query'
import { type ReactNode, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { ApiError, get } from '../../api/client'
import { reserve } from '../../api/reserve'
import type { OrderPage, Phase, Sale } from '../../api/types'
import { ProductImage } from '../../components/ProductImage'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatPaise } from '../../lib/money'
import { useSession } from '../../lib/session'
import { storage } from '../../lib/storage'
import { formatCountdown, formatDateTime, useServerNow } from '../../lib/time'

export function SalePage() {
  const { id } = useParams()
  const sale = useQuery({ queryKey: ['sale', id], queryFn: () => get<Sale>(`/api/sales/${id}`), refetchInterval: 2000 })
  if (sale.data) return <SaleView sale={sale.data} stale={sale.isError} />
  return (
    <Page title="Sale">
      {sale.error ? <ErrorNote error={sale.error} retry={sale.refetch} /> : <Loading what="the sale" />}
    </Page>
  )
}

/** Moves on by itself when a start or end time passes, so nobody has to wait for the next refresh. */
function phaseNow(sale: Sale, now: number): Phase {
  if (sale.phase === 'ENDED' || now >= Date.parse(sale.endsAt)) return 'ENDED'
  if (sale.phase === 'UPCOMING' && now >= Date.parse(sale.startsAt)) return 'OPEN'
  return sale.phase
}

function SaleView({ sale, stale }: { sale: Sale; stale: boolean }) {
  const now = useServerNow()
  const phase = phaseNow(sale, now)
  return (
    <Page title={sale.product.name}>
      <div className="grid gap-8 md:grid-cols-2">
        <ProductImage url={sale.product.imageUrl} name={sale.product.name} className="aspect-4/3" />
        <div className="grid content-start gap-4">
          <p className="font-display text-3xl font-bold">{formatPaise(sale.pricePaise)}</p>
          <p>{sale.product.description}</p>
          <SaleTimes sale={sale} phase={phase} now={now} />
          <BuyArea sale={sale} phase={phase} now={now} />
          {stale && <p role="status" className="text-ink">Connection lost. The numbers above may be old.</p>}
          <Link to="/race" className="justify-self-start underline underline-offset-4">
            See how we stop double-selling
          </Link>
        </div>
      </div>
    </Page>
  )
}

function SaleTimes({ sale, phase, now }: { sale: Sale; phase: Phase; now: number }) {
  if (phase === 'ENDED') return null
  if (phase === 'UPCOMING') {
    return (
      <p className="tabular-nums">
        Starts {formatDateTime(sale.startsAt)}. {sale.totalStock} units.
      </p>
    )
  }
  return <p className="tabular-nums">Sale ends in {formatCountdown(Date.parse(sale.endsAt) - now)}</p>
}

function BuyArea({ sale, phase, now }: { sale: Sale; phase: Phase; now: number }) {
  const session = useSession()
  const navigate = useNavigate()
  const isBuyer = session?.role === 'BUYER'
  const orders = useQuery({
    queryKey: ['orders', 'of-sale', sale.id],
    queryFn: () => get<OrderPage>(`/api/orders?saleId=${sale.id}`),
    enabled: isBuyer,
    refetchInterval: 5000,
  })
  const active = orders.data?.orders.find((order) => order.status === 'RESERVED' || order.status === 'PAID')

  // One press keeps one key, even across a page reload, until the server gives a definite answer.
  const keyName = `reserve-key-${sale.id}`
  const [queued, setQueued] = useState(false)
  const buy = useMutation({
    mutationFn: async () => {
      setQueued(false)
      const key = storage.getItem(keyName) ?? crypto.randomUUID()
      storage.setItem(keyName, key)
      try {
        const reservation = await reserve(sale.id, key, () => setQueued(true))
        storage.removeItem(keyName)
        return reservation
      } catch (error) {
        const definite = error instanceof ApiError && error.status >= 400 && error.status < 500
        if (definite) storage.removeItem(keyName)
        throw error
      }
    },
    onSuccess: (reservation) => navigate(`/orders/${reservation.orderId}`),
    onError: (error) => {
      if (error instanceof ApiError && error.body.orderId) navigate(`/orders/${error.body.orderId}`)
    },
  })
  const unsure = buy.error instanceof ApiError && (buy.error.status === 0 || buy.error.status >= 500)

  if (active) {
    return (
      <>
        <p>You already have a unit in this sale.</p>
        <Link to={`/orders/${active.id}`} className="btn">
          View your order
        </Link>
      </>
    )
  }
  if (phase === 'UPCOMING') return <OffButton>Starts in {formatCountdown(Date.parse(sale.startsAt) - now)}</OffButton>
  if (phase === 'PAUSED') return <><p>Sales will continue soon.</p><OffButton>Paused</OffButton></>
  if (phase === 'ENDED') return <OffButton>Sale ended</OffButton>
  if (phase === 'SOLD_OUT') {
    return <><p>Held units may come back if buyers don't pay.</p><OffButton>Sold out</OffButton></>
  }
  return (
    <>
      <p className="tabular-nums">{sale.availableStock} of {sale.totalStock} left</p>
      {!session && (
        <Link to="/login" state={{ from: `/sales/${sale.id}` }} className="btn">
          Log in to buy
        </Link>
      )}
      {session?.role === 'ADMIN' && <OffButton>Admins can't buy</OffButton>}
      {isBuyer && (
        <button className="btn tabular-nums" disabled={buy.isPending} onClick={() => buy.mutate()}>
          {buy.isPending ? 'Reserving...' : unsure ? 'Try again' : 'Buy now'}
        </button>
      )}
      {buy.isPending && queued && <p role="status">You're in the queue. Your result will appear here.</p>}
      {buy.error && !buy.isPending && <ErrorNote error={buy.error} />}
    </>
  )
}

const OffButton = ({ children }: { children: ReactNode }) => (
  <button className="btn tabular-nums" disabled>
    {children}
  </button>
)
