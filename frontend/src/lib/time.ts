import { useEffect, useState } from 'react'

// Server clock minus device clock. Every answer with a serverTime updates it.
let offsetMs = 0

export function noteServerTime(serverTime: unknown) {
  if (typeof serverTime === 'string') {
    offsetMs = Date.parse(serverTime) - Date.now()
  }
}

export const serverNow = () => Date.now() + offsetMs

/** The current server time in milliseconds, updated four times a second. */
export function useServerNow() {
  const [now, setNow] = useState(serverNow)
  useEffect(() => {
    const timer = setInterval(() => setNow(serverNow()), 250)
    return () => clearInterval(timer)
  }, [])
  return now
}

/** 134000 becomes "02:14", and a day or more becomes "1 d 02:14:00". */
export function formatCountdown(ms: number) {
  const seconds = Math.max(0, Math.ceil(ms / 1000))
  const two = (n: number) => String(Math.floor(n)).padStart(2, '0')
  const clock = `${two((seconds / 60) % 60)}:${two(seconds % 60)}`
  if (seconds < 3600) return clock
  const withHours = `${two((seconds / 3600) % 24)}:${clock}`
  return seconds < 86400 ? withHours : `${Math.floor(seconds / 86400)} d ${withHours}`
}

export const formatTime = (iso: string) =>
  new Date(iso).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' })

export const formatDateTime = (iso: string) =>
  new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })
