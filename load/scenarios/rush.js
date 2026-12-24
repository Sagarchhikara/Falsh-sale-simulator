// 10,000 buyers try once each for 100 units, 500 at a time.
import exec from 'k6/execution'
import { reserve, trendStats, uuid } from './common.js'

export { handleSummary } from './common.js'

export const options = {
  scenarios: { rush: { executor: 'shared-iterations', vus: 500, iterations: Number(__ENV.BUYERS), maxDuration: '5m' } },
  summaryTrendStats: trendStats,
}

export default function () {
  reserve(exec.scenario.iterationInTest, uuid())
}
