// 2,000 buyers send the same request 5 times in parallel.
import http from 'k6/http'
import exec from 'k6/execution'
import { finish, reserveRequest, trendStats, uuid, wrongAnswers } from './common.js'

export { handleSummary } from './common.js'

export const options = {
  scenarios: { retry: { executor: 'shared-iterations', vus: 100, iterations: Number(__ENV.BUYERS), maxDuration: '5m' } },
  summaryTrendStats: trendStats,
}

export default function () {
  const buyer = exec.scenario.iterationInTest
  const key = uuid()
  const started = Date.now()
  const answers = http.batch(Array(5).fill(reserveRequest(buyer, key))).map((r) => finish(r, buyer, key, started))
  const orders = new Set(answers.filter((r) => r.status < 300).map((r) => r.json('orderId')))
  if (orders.size > 1) {
    wrongAnswers.add(1)
  }
}
