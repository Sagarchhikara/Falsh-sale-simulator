import type { Order } from '../../api/types'

export function statusText(order: Order) {
  if (order.status === 'RESERVED') return 'Held for you'
  if (order.status === 'PAID') return 'Paid'
  const refunded = order.payment?.status === 'REFUND_DUE' || order.payment?.status === 'REFUNDED'
  const ended = order.status === 'EXPIRED' ? 'Expired' : 'Cancelled'
  return refunded ? `${ended}, refunded` : ended
}
