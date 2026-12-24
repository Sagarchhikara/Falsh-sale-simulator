import { useSyncExternalStore } from 'react'
import { storage } from './storage'

export type Session = { token: string; role: 'BUYER' | 'ADMIN' }

const KEY = 'session'
const listeners = new Set<() => void>()
let session = load()

function load(): Session | null {
  const saved = storage.getItem(KEY)
  return saved ? JSON.parse(saved) : null
}

export const currentSession = () => session

export function setSession(token: string | null) {
  // The role only decides which links to show. The server checks the token on every request.
  session = token ? { token, role: JSON.parse(atob(token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).role } : null
  if (session) storage.setItem(KEY, JSON.stringify(session))
  else storage.removeItem(KEY)
  listeners.forEach((notify) => notify())
}

export function useSession() {
  return useSyncExternalStore((notify) => {
    listeners.add(notify)
    return () => listeners.delete(notify)
  }, currentSession)
}
