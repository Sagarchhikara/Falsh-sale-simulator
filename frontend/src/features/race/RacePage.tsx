import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router'
import { ApiError, get, post } from '../../api/client'
import type { Race } from '../../api/types'
import { RaceHeadline } from './RaceHeadline'
import { RaceStage } from './RaceStage'
import { WhyItHappens } from './WhyItHappens'

export function RacePage() {
  const { id } = useParams()
  const { state } = useLocation()
  const navigate = useNavigate()
  const queries = useQueryClient()
  const race = useQuery({
    queryKey: ['race', id ?? 'latest'],
    queryFn: () => get<Race>(`/api/races/${id ?? 'latest'}`),
    staleTime: Infinity,
  })

  function show(result: Race, busy: boolean) {
    queries.setQueryData(['race', result.id], result)
    queries.setQueryData(['race', 'latest'], result)
    navigate(`/race/${result.id}`, { state: { busy, follow: true } })
  }
  const start = useMutation({
    mutationFn: async () => {
      try {
        return { result: await post<Race>('/api/races'), busy: false }
      } catch (error) {
        if (!(error instanceof ApiError) || error.code !== 'RACE_BUSY') throw error
        return { result: await get<Race>('/api/races/latest'), busy: true }
      }
    },
    onSuccess: ({ result, busy }) => show(result, busy),
  })

  // The Start button on the home page leads here and starts the race straight away, once.
  const started = useRef(false)
  useEffect(() => {
    if (state?.start && !started.current) {
      started.current = true
      navigate('/race', { replace: true })
      start.mutate()
    }
  }, [state, navigate, start])

  const button = (
    <button className="start-button" disabled={start.isPending} onClick={() => start.mutate()}>
      {start.isPending ? 'Racing on the server...' : 'Start the race'}
    </button>
  )
  const nothingYet = race.error instanceof ApiError && race.error.code === 'NOT_FOUND'
  return (
    <main className="min-h-screen bg-night text-cream">
      <title>Can two people buy the same unit?</title>
      <div className="mx-auto max-w-[1300px] px-4 pt-3 pb-12">
        <RaceHeadline />
        {start.error && <p role="alert" className="mb-3 font-semibold">{start.error.message}</p>}
        {state?.busy && <p role="status" className="mb-3 font-semibold">Someone else is racing. Here is the latest result</p>}
        {race.data ? (
          // A link to one race plays by itself. The plain page shows the latest race already finished.
          <RaceStage key={race.data.id + (id ?? '')} race={race.data} autoplay={!!id} follow={state?.follow} lead={button} />
        ) : (
          <>
            {button}
            <p role="status" className="mt-4 text-soft">
              {race.isPending ? 'Loading the latest race...'
                : nothingYet ? (id ? "This race doesn't exist. Start a new one." : 'No race has been run yet. Start the first one.')
                : race.error?.message}
            </p>
          </>
        )}
        <WhyItHappens />
      </div>
    </main>
  )
}
