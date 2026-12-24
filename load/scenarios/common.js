import http from 'k6/http'
import { SharedArray } from 'k6/data'
import { Counter, Trend } from 'k6/metrics'

const API = __ENV.API_URL
const SALE = __ENV.SALE_ID

// Made by the server before the run, so no login happens during it. All virtual users share one copy.
const tokens = new SharedArray('tokens', () => JSON.parse(open(__ENV.TOKENS_FILE)))

// "Sold out" is a normal answer, so it must not count as a failed request.
http.setResponseCallback(http.expectedStatuses(200, 201, 202, 409))

const reserved = new Trend('reserved_ms', true)
const soldOut = new Trend('sold_out_ms', true)
export const wrongAnswers = new Counter('wrong_answers')

export function uuid() {
  return crypto.randomUUID()
}

function headers(buyer, extra) {
  return { headers: { Authorization: `Bearer ${tokens[buyer % tokens.length]}`, 'Content-Type': 'application/json', ...extra } }
}

export function reserveRequest(buyer, key) {
  return ['POST', `${API}/api/sales/${SALE}/reserve`, null, headers(buyer, { 'Idempotency-Key': key })]
}

/** Measures sales and refusals separately, because a refusal is much cheaper. */
export function record(response) {
  if (response.status === 201 || response.status === 200) {
    reserved.add(response.timings.duration)
  } else if (response.status === 409 && response.json('code') === 'SOLD_OUT') {
    soldOut.add(response.timings.duration)
  } else if (response.json('code') !== 'ALREADY_ORDERED') {
    wrongAnswers.add(1)
  }
  return response
}

export function reserve(buyer, key) {
  const [, url, body, params] = reserveRequest(buyer, key)
  return record(http.post(url, body, params))
}

export function pay(buyer, orderId, outcome) {
  const response = http.post(`${API}/api/orders/${orderId}/payments`, JSON.stringify({ outcome }), headers(buyer))
  if (response.status !== 202 && response.status !== 409) {
    wrongAnswers.add(1)
  }
}

export const trendStats = ['med', 'p(95)', 'p(99)', 'max', 'count']

export function handleSummary(data) {
  const latency = (name) => {
    const values = data.metrics[name] && data.metrics[name].values
    return values && values.count
      ? { count: values.count, p50: values.med, p95: values['p(95)'], p99: values['p(99)'], max: values.max }
      : null
  }
  const count = (name) => (data.metrics[name] ? data.metrics[name].values.count : 0)
  const summary = {
    requests: count('http_reqs'),
    requestsPerSecond: data.metrics.http_reqs.values.rate,
    durationMs: data.state.testRunDurationMs,
    wrongAnswers: count('wrong_answers'),
    latency: latency('http_req_duration'),
    reservedLatency: latency('reserved_ms'),
    soldOutLatency: latency('sold_out_ms'),
  }
  return { [__ENV.SUMMARY_FILE]: JSON.stringify(summary) }
}
