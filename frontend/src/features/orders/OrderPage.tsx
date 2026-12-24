import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { get, post } from '../../api/client'
import type { Order } from '../../api/types'
import { ProductImage } from '../../components/ProductImage'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatPaise } from '../../lib/money'
import { formatCountdown, formatDateTime, formatTime, serverNow, useServerNow } from '../../lib/time'

const OUTCOMES = [
  ['SUCCESS', 'Payment succeeds'],
  ['FAIL', 'Payment fails'],
  ['SLOW_SUCCESS', 'Payment succeeds after 10 seconds'],
  ['DUPLICATE', 'Success is reported twice'],
] as const

export function OrderPage() {
  const { id } = useParams()
  const now = useServerNow()
  const order = useQuery({
    queryKey: ['order', id],
    queryFn: () => get<Order>(`/api/orders/${id}`),
    // Asks every second while an answer from the gateway or the expiry job is due.
    refetchInterval: ({ state: { data } }) => {
      if (!data) return false
      const waiting = data.payment?.status === 'PENDING' || data.payment?.status === 'REFUND_DUE'
      const timerOver = data.status === 'RESERVED' && Date.parse(data.expiresAt) <= serverNow() + 1500
      return waiting || timerOver ? 1000 : 5000
    },
  })
  if (!order.data) {
    return (
      <Page title="Order">
        {order.error ? <ErrorNote error={order.error} retry={order.refetch} /> : <Loading what="your order" />}
      </Page>
    )
  }
  const { data } = order
  return (
    <Page title={data.status === 'RESERVED' ? 'Checkout' : 'Your order'}>
      <div className="card grid gap-5 sm:grid-cols-[10rem_1fr]">
        <ProductImage url={data.productImageUrl} name={data.productName} className="h-40" />
        <div className="grid content-start gap-3">
          <h2 className="font-display text-xl font-bold">{data.productName}</h2>
          <p>{formatPaise(data.pricePaise)}</p>
          {data.status === 'RESERVED' ? <Checkout order={data} now={now} /> : <Finished order={data} />}
          {order.error && <ErrorNote error={order.error} />}
        </div>
      </div>
      <p className="mt-6"><Link to="/orders" className="underline">All my orders</Link></p>
    </Page>
  )
}

function Checkout({ order, now }: { order: Order; now: number }) {
  const [outcome, setOutcome] = useState<string>('SUCCESS')
  const queries = useQueryClient()
  const refresh = () => queries.invalidateQueries({ queryKey: ['order', order.id] })
  const pay = useMutation({ mutationFn: () => post(`/api/orders/${order.id}/payments`, { outcome }), onSettled: refresh })
  const cancel = useMutation({ mutationFn: () => post(`/api/orders/${order.id}/cancel`), onSettled: refresh })

  const left = Date.parse(order.expiresAt) - now
  const pending = order.payment?.status === 'PENDING' || pay.isPending
  const busy = pending || cancel.isPending || left <= 0
  if (left <= 0) return <p role="status">Time is up. Checking the final status...</p>
  return (
    <>
      <p>
        Held for you until {formatTime(order.expiresAt)}.{' '}
        <strong className="tabular-nums">{formatCountdown(left)} left</strong>
      </p>
      <fieldset disabled={busy} className="grid gap-1 rounded-lg border border-line p-3">
        <legend className="px-1 font-semibold">Simulated payment: choose what happens</legend>
        {OUTCOMES.map(([value, label]) => (
          <label key={value} className="flex min-h-8 items-center gap-2">
            <input type="radio" name="outcome" checked={outcome === value} onChange={() => setOutcome(value)} />
            {label}
          </label>
        ))}
      </fieldset>
      {pending && <p role="status">Waiting for the payment result...</p>}
      {!pending && order.payment?.status === 'FAILED' && (
        <p role="alert" className="font-medium text-danger">Payment failed. Your unit is still held</p>
      )}
      <div className="flex flex-wrap gap-3">
        <button className="btn" disabled={busy} onClick={() => pay.mutate()}>
          {order.payment?.status === 'FAILED' ? 'Pay again' : 'Pay'} {formatPaise(order.pricePaise)}
        </button>
        <button className="btn-quiet" disabled={busy} onClick={() => cancel.mutate()}>
          Cancel order
        </button>
      </div>
      {(pay.error ?? cancel.error) && <ErrorNote error={(pay.error ?? cancel.error)!} />}
    </>
  )
}

function Finished({ order }: { order: Order }) {
  const again = (
    <Link to={`/sales/${order.saleId}`} className="btn-quiet justify-self-start">
      Back to the sale
    </Link>
  )
  if (order.status === 'PAID') {
    return (
      <>
        <p role="status" className="text-lg font-semibold text-success">Paid. This unit is yours.</p>
        <p>Paid {formatDateTime(order.paidAt!)}</p>
        <p className="text-sm break-all text-ink">Order {order.id}</p>
      </>
    )
  }
  const late = order.payment?.status === 'REFUND_DUE' || order.payment?.status === 'REFUNDED'
  return (
    <>
      <p role="status" className="text-lg font-semibold">{order.status === 'EXPIRED' ? 'Expired' : 'Cancelled'}</p>
      {late ? (
        <p>Your hold ended before the payment arrived, so it was refunded</p>
      ) : order.payment?.status === 'PENDING' ? (
        <p>A payment is still on its way. If it arrives, it will be refunded.</p>
      ) : (
        <p>Your unit went back on sale. You weren't charged.</p>
      )}
      {again}
    </>
  )
}
