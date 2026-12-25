import { sleep } from 'k6'
import exec from 'k6/execution'
import http from 'k6/http'
import { SharedArray } from 'k6/data'
import { Counter, Trend } from 'k6/metrics'

const API = __ENV.API_URL
const SALE = __ENV.SALE_ID

// Made by the server before the run, so no login happens during it. All virtual users share one copy.
const tokens = new SharedArray('tokens', () => JSON.parse(open(__ENV.TOKENS_FILE)))

// "Sold out" is a normal answer, so it must not count as a failed request.
http.setResponseCallback(http.expectedStatuses(200, 201, 202, 409))

const answered = new Trend('answer_ms', true)
const reserved = new Trend('reserved_ms', true)
const soldOut = new Trend('sold_out_ms', true)
export const wrongAnswers = new Counter('wrong_answers')
const resent = new Counter('resent')

export function uuid() {
  return crypto.randomUUID()
}

function headers(buyer, extra) {
  return { headers: { Authorization: `Bearer ${tokens[buyer % tokens.length]}`, 'Content-Type': 'application/json', ...extra } }
}

export function reserveRequest(buyer, key) {
  return ['POST', `${API}/api/sales/${SALE}/reserve`, null, headers(buyer, { 'Idempotency-Key': key })]
}

export function reserve(buyer, key) {
  const started = Date.now()
  return finish(send(buyer, key), buyer, key, started)
}

function send(buyer, key) {
  const [, url, body, params] = reserveRequest(buyer, key)
  return http.post(url, body, params)
}

/** No answer at all, or the load balancer says that the server behind it is gone. */
function isLost(response) {
  return response.status === 0 || response.status === 502 || response.status === 504
}

/**
 * Waits for the real answer: a QUEUE sale gives a ticket first. Records how long the buyer waited in total, with sales
 * and refusals also apart, because a refusal is much cheaper.
 */
export function finish(response, buyer, key, started) {
  let ms = response.timings.duration
  let losses = 0
  while (response.status === 202 || (isLost(response) && losses++ < 30)) {
    const lost = isLost(response)
    sleep(lost ? 0.5 : 0.1)
    if (lost) {
      resent.add(1)
    } else {
      // One name for all tickets; otherwise k6 would keep separate numbers for each address.
      response = http.get(`${API}/api/tickets/${response.json('ticketId')}`, { ...headers(buyer), tags: { name: 'ticket' } })
    }
    if (lost || response.status === 404) {
      response = send(buyer, key) // the server or the queue lost the request; the same key makes it safe to send again
    }
    ms = Date.now() - started
  }
  answered.add(ms)
  if (response.status === 201 || response.status === 200) {
    reserved.add(ms)
  } else if (response.status === 409 && response.json('code') === 'SOLD_OUT') {
    soldOut.add(ms)
  } else if (!response.body || response.json('code') !== 'ALREADY_ORDERED') {
    wrongAnswers.add(1)
  }
  return response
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
    requests: count('answer_ms'),
    requestsPerSecond: count('answer_ms') / (data.state.testRunDurationMs / 1000),
    durationMs: data.state.testRunDurationMs,
    parallelUsers: Object.values(exec.test.options.scenarios)[0].vus,
    wrongAnswers: count('wrong_answers'),
    resent: count('resent'),
    latency: latency('answer_ms'),
    reservedLatency: latency('reserved_ms'),
    soldOutLatency: latency('sold_out_ms'),
  }
  return { [__ENV.SUMMARY_FILE]: JSON.stringify(summary) }
}
