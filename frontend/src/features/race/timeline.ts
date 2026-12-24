/** The replay's schedule in milliseconds, from the spec's motion table. */
export const GATHERED = 600
export const LAST_LANDING = 5600
export const END = 6200
const FLIGHT = 350

/** When buyer number `index` (in the order the server recorded) reaches a shelf or hears "sold out". */
export function landingTime(index: number, buyers: number) {
  const first = GATHERED + FLIGHT
  return first + (index / (buyers - 1)) * (LAST_LANDING - first)
}

export const launchTime = (index: number, buyers: number) => landingTime(index, buyers) - FLIGHT
