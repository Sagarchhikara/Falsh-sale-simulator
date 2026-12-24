export type Phase = 'UPCOMING' | 'OPEN' | 'SOLD_OUT' | 'PAUSED' | 'ENDED'

export type Sale = {
  id: string
  product: { name: string; description: string; imageUrl: string }
  pricePaise: number
  totalStock: number
  availableStock: number
  phase: Phase
  startsAt: string
  endsAt: string
  serverTime: string
}

export type Reservation = { orderId: string; status: string; pricePaise: number; expiresAt: string }

/** A QUEUE sale's first answer. The result comes later. */
export type Ticket = { ticketId: string }

export type OrderStatus = 'RESERVED' | 'PAID' | 'EXPIRED' | 'CANCELLED'
export type PaymentStatus = 'PENDING' | 'SUCCEEDED' | 'FAILED' | 'REFUND_DUE' | 'REFUNDED'

export type Order = {
  id: string
  saleId: string
  productName: string
  productImageUrl: string
  status: OrderStatus
  pricePaise: number
  expiresAt: string
  paidAt: string | null
  createdAt: string
  payment: { status: PaymentStatus } | null
}

export type OrderPage = { orders: Order[]; hasMore: boolean }

export type Product = { id: string; name: string; description: string; imageUrl: string; pricePaise: number }

export type Strategy = 'NAIVE' | 'ROW_LOCK' | 'ATOMIC' | 'REDIS' | 'QUEUE'

export type AdminSale = {
  id: string
  productId: string
  productName: string
  pricePaise: number
  totalStock: number
  availableStock: number
  startsAt: string
  endsAt: string
  holdSeconds: number
  status: 'DRAFT' | 'PUBLISHED' | 'PAUSED' | 'ENDED'
  strategy: Strategy
}

export type SaleStats = {
  total: number
  available: number
  held: number
  paid: number
  expired: number
  cancelled: number
  oversoldBy: number
  difference: number
}

export type Attempt = { buyer: number; result: 'RESERVED' | 'SOLD_OUT'; unit: number | null; atMs: number }
export type RaceSide = { strategy: Strategy; orders: number; oversoldBy: number; durationMs: number; attempts: Attempt[] }
export type Race = { id: string; buyers: number; units: number; sides: RaceSide[] }

export type Sample = {
  time: string
  requests: number
  reserved: number
  soldOut: number
  errors: number
  p95Ms: number
  availableStock: number | null
  oversoldBy: number | null
}
export type Live = { activeRun: { id: string; scenario: string; strategy: Strategy } | null; samples: Sample[] }

export type Latency = { count: number; p50: number; p95: number; p99: number }
export type TestRun = {
  id: string
  strategy: Strategy
  config: { scenario: string; buyers: number; stock: number }
  summary: { requestsPerSecond?: number; latency?: Latency | null; machine?: { dbPoolSize: number } } | null
  oversoldBy: number | null
  startedAt: string
  finishedAt: string | null
}
