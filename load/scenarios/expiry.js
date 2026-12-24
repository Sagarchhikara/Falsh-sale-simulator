// 5-second holds for 60 seconds. About half the buyers pay; the other units go back on sale.
import { sleep } from 'k6'
import exec from 'k6/execution'
import { pay, reserve, trendStats, uuid } from './common.js'

export { handleSummary } from './common.js'

export const options = {
  scenarios: { expiry: { executor: 'constant-vus', vus: 50, duration: '60s' } },
  summaryTrendStats: trendStats,
}

export default function () {
  const buyer = exec.scenario.iterationInTest
  const response = reserve(buyer, uuid())
  if (response.status === 201 && Math.random() < 0.5) {
    pay(buyer, response.json('orderId'), 'SUCCESS')
  }
  sleep(0.5)
}
