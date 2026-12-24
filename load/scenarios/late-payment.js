// 5-second holds, but every payment takes 10 seconds, so all of them arrive too late.
import exec from 'k6/execution'
import { pay, reserve, trendStats, uuid } from './common.js'

export { handleSummary } from './common.js'

export const options = {
  scenarios: { late: { executor: 'shared-iterations', vus: 50, iterations: Number(__ENV.BUYERS) } },
  summaryTrendStats: trendStats,
}

export default function () {
  const buyer = exec.scenario.iterationInTest
  const response = reserve(buyer, uuid())
  if (response.status === 201) {
    pay(buyer, response.json('orderId'), 'SLOW_SUCCESS')
  }
}
