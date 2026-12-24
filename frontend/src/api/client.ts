import { currentSession, setSession } from '../lib/session'
import { noteServerTime } from '../lib/time'

const API_URL = import.meta.env.VITE_API_URL ?? 'http://localhost:8080'

/** code is one of the server's error codes, or CONNECTION_LOST when no answer came. */
export class ApiError extends Error {
  constructor(
    readonly code: string,
    readonly status: number,
    message: string,
    readonly body: { errors?: Record<string, string>; orderId?: string; retryAfterSeconds?: number } = {},
  ) {
    super(message)
  }
}

export async function request<T>(method: string, path: string, body?: unknown, headers: Record<string, string> = {}): Promise<T> {
  const token = currentSession()?.token
  let response: Response
  let json
  try {
    response = await fetch(API_URL + path, {
      method,
      headers: {
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(15000),
    })
    const text = await response.text()
    json = text ? JSON.parse(text) : undefined
  } catch {
    throw new ApiError('CONNECTION_LOST', 0, 'The server did not answer. Check your connection and try again.')
  }
  if (!response.ok) {
    if (json?.code === 'UNAUTHENTICATED' && token) setSession(null)
    throw new ApiError(json?.code ?? 'INTERNAL_ERROR', response.status, json?.detail ?? 'Something went wrong.', json)
  }
  noteServerTime(json?.serverTime)
  return json as T
}

export const get = <T,>(path: string) => request<T>('GET', path)
export const post = <T,>(path: string, body?: unknown, headers?: Record<string, string>) => request<T>('POST', path, body, headers)
