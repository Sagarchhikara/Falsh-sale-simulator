import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { get } from '../../api/client'
import type { Race } from '../../api/types'
import { RaceHeadline } from './RaceHeadline'
import { RaceStage } from './RaceStage'

/** The first thing on the home page. It replays the latest race once, when it comes into view. */
export function RaceBanner() {
  const latest = useQuery({ queryKey: ['race', 'latest'], queryFn: () => get<Race>('/api/races/latest'), staleTime: Infinity })
  const start = (
    <Link to="/race" state={{ start: true }} className="start-button">
      Start the race
    </Link>
  )
  return (
    <section className="bg-night text-cream">
      <div className="mx-auto max-w-6xl px-4 pt-3 pb-8">
        <RaceHeadline />
        {latest.data ? <RaceStage race={latest.data} autoplay lead={start} /> : start}
      </div>
    </section>
  )
}
