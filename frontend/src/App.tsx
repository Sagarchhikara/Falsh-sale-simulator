import { useEffect, useState } from 'react'

const API_URL = import.meta.env.VITE_API_URL ?? 'http://localhost:8080'

export function App() {
  const [message, setMessage] = useState('Checking the backend...')

  useEffect(() => {
    // Liveness doesn't query the database, so it answers fast even when PostgreSQL is down.
    fetch(`${API_URL}/actuator/health/liveness`, { signal: AbortSignal.timeout(5000) })
      .then((response) => setMessage(response.ok ? 'Backend is reachable' : `Backend answered with error ${response.status}`))
      .catch(() => setMessage('Backend is not reachable'))
  }, [])

  return (
    <main>
      <h1>Flash sale</h1>
      <p role="status">{message}</p>
    </main>
  )
}
