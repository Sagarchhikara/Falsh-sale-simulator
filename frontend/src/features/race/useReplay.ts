import { type RefObject, useEffect, useRef, useState } from 'react'
import type { Race } from '../../api/types'
import { END, GATHERED, LAST_LANDING, landingTime, launchTime } from './timeline'

const LANDED = 'translate(0, 0)'

const wantsLessMotion = () => matchMedia('(prefers-reduced-motion: reduce)').matches

/**
 * Animates the crowd inside `root` with the Web Animations API, and returns the current replay time.
 * "waiting" means it starts as soon as the shelves are on screen; on a phone they begin below it.
 */
export function useReplay(root: RefObject<HTMLElement | null>, race: Race, autoplay: boolean) {
  const [status, setStatus] = useState<'waiting' | 'playing' | 'paused' | 'done'>(() =>
    autoplay && !wantsLessMotion() ? 'waiting' : 'done',
  )
  const [time, setTime] = useState(status === 'done' ? END : 0)
  const animations = useRef<Animation[]>([])

  useEffect(() => () => animations.current.forEach((animation) => animation.cancel()), [])

  useEffect(() => {
    if (status === 'playing') {
      const timer = setInterval(() => setTime(Number(animations.current[0].currentTime ?? 0)), 50)
      return () => clearInterval(timer)
    }
    if (status === 'waiting') {
      const observer = new IntersectionObserver(([entry]) => entry.isIntersecting && play(), { threshold: 0.5 })
      observer.observe(firstSide())
      return () => observer.disconnect()
    }
  }, [status])

  const firstSide = () => root.current!.querySelector('.race-side')!

  function play() {
    animations.current.forEach((animation) => animation.cancel())
    const clock = new Animation(new KeyframeEffect(null, null, { duration: END }))
    clock.onfinish = finish
    clock.play()
    animations.current = [clock, ...animateCrowd(root.current!, race.buyers)]
    setStatus('playing')
  }

  function finish() {
    setTime(END)
    setStatus('done')
  }

  return {
    time,
    status,
    pause() {
      animations.current.forEach((animation) => animation.pause())
      setStatus('paused')
    },
    resume() {
      animations.current.forEach((animation) => animation.play())
      setStatus('playing')
    },
    skip() {
      animations.current.forEach((animation) => animation.finish())
      finish()
    },
    /** Scrolls to the shelves if needed, then plays from the start. */
    replay() {
      if (wantsLessMotion()) return
      setTime(0)
      setStatus('waiting')
      firstSide().scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    },
  }
}

/** Only position and opacity change, so the browser can animate without laying out the page again. */
function animateCrowd(root: HTMLElement, buyers: number) {
  const options: KeyframeAnimationOptions = { duration: END, fill: 'both' }
  return [...root.querySelectorAll<HTMLElement>('[data-buyer]')].flatMap((dot) => {
    const index = Number(dot.dataset.buyer)
    const land = landingTime(index, buyers) / END
    const gather = [
      { offset: 0, opacity: 0, transform: 'translate(0, 16px)' },
      { offset: GATHERED / END, opacity: 1, transform: LANDED },
    ]
    const target = dot.dataset.target && root.querySelector(`[data-mark="${dot.dataset.target}"]`)
    if (!target) {
      // Sold out: the filling fades and leaves a hollow ring, which goes when the verdict comes.
      return [
        dot.animate([...gather, { offset: LAST_LANDING / END, opacity: 1, transform: LANDED }, { offset: 1, opacity: 0, transform: LANDED }], options),
        dot.firstElementChild!.animate(
          [{ offset: 0, opacity: 1 }, { offset: land - 0.01, opacity: 1 }, { offset: land, opacity: 0 }, { offset: 1, opacity: 0 }],
          options,
        ),
      ]
    }
    const from = dot.getBoundingClientRect()
    const to = target.getBoundingClientRect()
    const x = to.left + to.width / 2 - from.left - from.width / 2
    const y = to.top + to.height / 2 - from.top - from.height / 2
    const launch = launchTime(index, buyers) / END
    const landed = `translate(${x}px, ${y}px)`
    return [
      dot.animate(
        [
          ...gather,
          { offset: launch, opacity: 1, transform: LANDED },
          { offset: launch + (land - launch) * 0.6, opacity: 1, transform: `translate(${x * 0.6}px, ${y - 24}px)` },
          { offset: land, opacity: 1, transform: landed },
          { offset: Math.min(1, land + 0.008), opacity: 0, transform: landed },
          { offset: 1, opacity: 0, transform: landed },
        ],
        options,
      ),
    ]
  })
}
