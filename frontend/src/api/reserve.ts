import { ApiError, get, post } from './client'
import type { Reservation, Ticket } from './types'

const PATIENCE_MS = 120_000

/** Reserves one unit. A QUEUE sale gives a ticket first; then this asks until the worker has decided. */
export async function reserve(saleId: string, key: string, onQueued: () => void): Promise<Reservation> {
  const send = () => post<Reservation | Ticket>(`/api/sales/${saleId}/reserve`, undefined, { 'Idempotency-Key': key })
  const giveUpAt = Date.now() + PATIENCE_MS
  let answer = await send()
  while ('ticketId' in answer) {
    if (Date.now() > giveUpAt) {
      throw new ApiError('CONNECTION_LOST', 0, 'The queue is taking too long. Try again.')
    }
    onQueued()
    await new Promise((resolve) => setTimeout(resolve, 500))
    answer = await get<Reservation | Ticket>(`/api/tickets/${answer.ticketId}`).catch((error) => {
      // The queue lost this request, for example because Redis restarted. The same key makes it safe to send again.
      if (error instanceof ApiError && error.code === 'NOT_FOUND') return send()
      throw error
    })
  }
  return answer
}
