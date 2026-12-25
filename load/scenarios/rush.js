// 10,000 buyers try once each, 500 at a time. "rush" has 100 units, and "big-rush" has one for everybody.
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
