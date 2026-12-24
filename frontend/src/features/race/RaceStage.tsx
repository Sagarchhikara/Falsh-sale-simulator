import { memo, type ReactNode, useEffect, useRef, useState } from 'react'
import type { Race, RaceSide } from '../../api/types'
import { LAST_LANDING, landingTime } from './timeline'
import { useReplay } from './useReplay'

/** Taller piles show a count instead of running off the page. */
const MAX_PILE = 12

type Landed = { buyer: number; index: number }
type Selection = { side: number; unit: number }

type StageProps = {
  race: Race
  autoplay: boolean
  /** Scrolls to the shelves first. Used after a visitor pressed Start. */
  follow?: boolean
  lead?: ReactNode
}

/** Plays back one saved race. Every number comes from the server's result. */
export function RaceStage({ race, autoplay, follow, lead }: StageProps) {
  const root = useRef<HTMLDivElement>(null)
  const replay = useReplay(root, race, autoplay)
  const [selected, setSelected] = useState<Selection>()
  const sold = race.sides.map((side) => countSold(side, replay.time, race.buyers))
  const settled = replay.time >= LAST_LANDING

  useEffect(() => {
    if (follow) replay.replay()
  }, [])

  return (
    <div ref={root}>
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        {lead}
        {/* Fixed widths and a place for both buttons in every state, so nothing moves when the race ends. */}
        {replay.status === 'playing' ? (
          <Control className="w-32" onClick={replay.pause}>Pause</Control>
        ) : replay.status === 'done' ? (
          <Control className="w-32" onClick={replay.replay}>Play again</Control>
        ) : (
          <Control className="w-32" onClick={replay.status === 'paused' ? replay.resume : replay.replay}>Play</Control>
        )}
        {replay.status === 'done' ? (
          <CopyLink raceId={race.id} />
        ) : (
          <Control className="w-40" onClick={replay.skip}>Skip to the end</Control>
        )}
        <p className="flex-1 basis-80 text-sm text-soft">
          Slowed down so you can follow it. Real time: {race.sides[0].durationMs} ms (broken), then {race.sides[1].durationMs}{' '}
          ms (fixed). The page replays them together.
        </p>
      </div>

      <div aria-hidden className="sticky top-0 z-10 -mx-4 mt-2 flex justify-around bg-night px-4 py-2 font-semibold tabular-nums md:hidden">
        <span>Broken <b className="text-coral">{sold[0]}</b></span>
        <span>Fixed <b className="text-mint">{sold[1]}</b></span>
      </div>

      <div className="mt-1 grid gap-4 md:mt-3 md:grid-cols-2 md:gap-7">
        {race.sides.map((side, index) => (
          <Side
            key={side.strategy}
            side={side}
            sideIndex={index}
            race={race}
            time={replay.time}
            sold={sold[index]}
            settled={settled}
            selected={selected?.side === index ? selected.unit : undefined}
            onSelect={(unit) => setSelected({ side: index, unit })}
          />
        ))}
      </div>
      <p className="sr-only" role="status">
        {settled ? race.sides.map((side, i) => `${i ? 'Fixed' : 'Broken'} checkout: ${side.orders} orders for ${race.units} units. ${verdict(side)}.`).join(' ') : ''}
      </p>
      <div aria-live="polite">
        {settled && selected && <ShelfDetails race={race} selected={selected} />}
      </div>
    </div>
  )
}

const Control = ({ className, onClick, children }: { className: string; onClick: () => void; children: ReactNode }) => (
  <button onClick={onClick} className={`min-h-11 rounded-full border border-soft font-semibold ${className}`}>
    {children}
  </button>
)

function CopyLink({ raceId }: { raceId: string }) {
  const [label, setLabel] = useState('Copy link')
  async function copy() {
    const link = `${location.origin}/race/${raceId}`
    try {
      await navigator.clipboard.writeText(link)
      setLabel('Link copied')
    } catch {
      // Browsers allow copying only on https and localhost, so show the link instead.
      prompt('Copy this link:', link)
    }
  }
  return (
    <>
      <Control className="w-40" onClick={copy}>{label}</Control>
      <span role="status" className="sr-only">{label === 'Link copied' ? label : ''}</span>
    </>
  )
}

function countSold(side: RaceSide, time: number, buyers: number) {
  return side.attempts.filter((attempt, index) => attempt.unit !== null && landingTime(index, buyers) <= time).length
}

function verdict(side: RaceSide) {
  if (side.strategy !== 'NAIVE') return 'Every unit has one owner'
  return side.oversoldBy > 0
    ? `Oversold by ${side.oversoldBy}`
    : 'No overselling this time. This bug depends on timing, so run it again'
}

function shelvesOf(side: RaceSide, units: number): Landed[][] {
  const shelves: Landed[][] = Array.from({ length: units }, () => [])
  side.attempts.forEach(({ unit, buyer }, index) => unit !== null && shelves[unit - 1].push({ buyer, index }))
  return shelves
}

type SideProps = {
  side: RaceSide
  sideIndex: number
  race: Race
  time: number
  sold: number
  settled: boolean
  selected?: number
  onSelect: (unit: number) => void
}

function Side({ side, sideIndex, race, time, sold, settled, selected, onSelect }: SideProps) {
  const broken = side.strategy === 'NAIVE'
  const bad = broken && side.oversoldBy > 0
  const shelves = shelvesOf(side, race.units)
  return (
    <section aria-label={broken ? 'Broken checkout' : 'Fixed checkout'} className="race-side rounded-3xl bg-panel">
      <h2 className="text-lg font-semibold">{broken ? 'Broken checkout' : 'Fixed checkout'}</h2>
      <p className={`race-total font-display font-bold tabular-nums ${broken ? 'text-coral' : 'text-mint'}`}>{sold}</p>
      <p className="text-soft">orders for {race.units} units</p>

      <div className="mt-2 grid grid-cols-10 gap-1 md:gap-2">
        {shelves.map((buyers, shelf) => {
          const unit = shelf + 1
          const landed = buyers.filter(({ index }) => landingTime(index, race.buyers) <= time).length
          return (
            <button
              key={unit}
              disabled={!settled}
              aria-pressed={selected === unit}
              aria-label={`Unit ${unit}, sold to ${buyers.length} ${buyers.length === 1 ? 'buyer' : 'buyers'}. Show details`}
              onClick={() => onSelect(unit)}
              className={`race-shelf rounded-md text-center ${selected === unit ? 'bg-night' : ''}`}
            >
              <span className={`text-[11px] leading-none font-semibold whitespace-nowrap ${landed > MAX_PILE ? '' : 'opacity-0'}`}>
                {buyers.length}
                <br />
                buyers
              </span>
              <span className="race-pile">
                {buyers.slice(0, MAX_PILE).map(({ buyer }, position) => (
                  <span
                    key={buyer}
                    data-mark={`${sideIndex}-${unit}-${position}`}
                    className={`race-token ${position === 0 ? 'rounded-full bg-mint' : 'rounded-[25%] bg-coral'} ${position < landed ? '' : 'opacity-0'}`}
                  />
                ))}
              </span>
              <span className={`h-1 w-full rounded-full ${landed > 1 ? 'bg-coral' : 'bg-marigold'}`} />
              <span className="text-sm leading-tight text-soft">{unit}</span>
            </button>
          )
        })}
      </div>

      <div className="relative mt-2 grid">
        <p
          aria-hidden
          className={`col-start-1 row-start-1 flex min-h-12 items-center rounded-xl px-4 py-2 font-semibold text-night transition-opacity duration-300 ${bad || !broken ? '' : 'text-sm'} ${bad ? 'bg-coral' : broken ? 'bg-soft' : 'bg-mint'} ${settled ? '' : 'opacity-0'}`}
        >
          {verdict(side)}
        </p>
        <Crowd side={side} sideIndex={sideIndex} />
      </div>
    </section>
  )
}

/** 100 waiting buyers in 4 rows. They are invisible unless the replay is animating them. */
const Crowd = memo(function Crowd({ side, sideIndex }: { side: RaceSide; sideIndex: number }) {
  const positions = new Map<number, number>()
  return (
    <div aria-hidden className="pointer-events-none absolute inset-0">
      {side.attempts.map(({ buyer, unit }, index) => {
        let target
        if (unit !== null) {
          const position = positions.get(unit) ?? 0
          positions.set(unit, position + 1)
          target = `${sideIndex}-${unit}-${Math.min(position, MAX_PILE - 1)}`
        }
        // The buyer's number decides the place, so both sides start from the same crowd.
        const column = (buyer - 1) % 25
        const row = Math.floor((buyer - 1) / 25)
        return (
          <span
            key={buyer}
            data-buyer={index}
            data-target={target}
            className="absolute size-2.5 rounded-full border border-cream opacity-0"
            style={{ left: `${1 + column * 3.95}%`, top: `${row * 26}%` }}
          >
            <span className="block size-full rounded-full bg-cream" />
          </span>
        )
      })}
    </div>
  )
})

function ShelfDetails({ race, selected }: { race: Race; selected: Selection }) {
  const side = race.sides[selected.side]
  const buyers = shelvesOf(side, race.units)[selected.unit - 1].map(({ buyer }) => buyer)
  const { unit } = selected
  if (buyers.length === 0) return <p className="mt-4 rounded-2xl bg-panel p-4">Nobody was sold unit {unit}.</p>
  return (
    <div className="mt-4 rounded-2xl bg-panel p-4">
      <h3 className="font-semibold">{side.strategy === 'NAIVE' ? 'Broken' : 'Fixed'} side, unit {unit}</h3>
      {buyers.length === 1 ? (
        <p>Buyer {buyers[0]} took unit {unit}, and nobody else was sold it.</p>
      ) : (
        <p>
          Buyers {buyers.slice(0, -1).join(', ')} and {buyers.at(-1)} all read stock as {unit}, so each was sold unit {unit}.
          None of them could see that the others were buying too.
        </p>
      )}
    </div>
  )
}
