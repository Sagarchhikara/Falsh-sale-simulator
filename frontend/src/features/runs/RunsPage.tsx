import { useQuery } from '@tanstack/react-query'
import { Bar, BarChart, CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { ApiError, get } from '../../api/client'
import type { Live, Sample, Strategy, TestRun } from '../../api/types'
import { ErrorNote, Loading, Page } from '../../components/Status'
import { formatDateTime } from '../../lib/time'

const INK = '#4a5270'
const GRID = '#e6e6e6'
// One hue from light to dark, because p50, p95 and p99 are steps of the same thing
const PERCENTILES = [['p50', '#84b9f3'], ['p95', '#338ced'], ['p99', '#1757ac']] as const
const STRATEGIES: Strategy[] = ['NAIVE', 'ROW_LOCK', 'ATOMIC', 'REDIS', 'QUEUE']

export default function RunsPage() {
  const live = useQuery({
    queryKey: ['live'],
    queryFn: () => get<Live>('/api/admin/metrics/live'),
    // Also while idle: a run started in the terminal lasts about 2 seconds and must appear without a reload.
    refetchInterval: 1000,
  })
  const activeId = live.data?.activeRun?.id
  const runs = useQuery({
    // A new key when a run starts or ends, so the list below is read again.
    queryKey: ['runs', activeId ?? 'idle'],
    queryFn: () => get<TestRun[]>('/api/admin/test-runs'),
    placeholderData: (previous) => previous,
  })
  const toolsOff = runs.error instanceof ApiError && runs.error.status === 404
  const finished = runs.data?.filter((run) => run.finishedAt) ?? []

  return (
    <Page title="Load tests" wide>
      {live.isPending && <Loading what="live numbers" />}
      {live.error && <ErrorNote error={live.error} retry={live.refetch} />}
      {live.data && <LiveView live={live.data} lastRun={finished[0]} />}
      {toolsOff ? (
        <p className="mt-8">Load-test tools are off on this server. They need SPRING_PROFILES_ACTIVE=loadtest.</p>
      ) : (
        <>
          {runs.isPending && <Loading what="saved runs" />}
          {runs.error && <ErrorNote error={runs.error} retry={runs.refetch} />}
          {runs.data && <Comparison runs={finished} />}
          {runs.data && <SavedRuns runs={runs.data} />}
        </>
      )}
    </Page>
  )
}

function LiveView({ live, lastRun }: { live: Live; lastRun?: TestRun }) {
  const { activeRun, samples } = live
  const latest = samples.at(-1)
  const total = (field: 'reserved' | 'soldOut' | 'errors') => samples.reduce((sum, sample) => sum + sample[field], 0)
  const oversoldBy = activeRun ? latest?.oversoldBy : lastRun?.oversoldBy
  return (
    <section aria-label="Live view">
      <p className="mb-4 font-semibold">
        {activeRun ? `Running now: ${activeRun.scenario} with ${activeRun.strategy}`
          : lastRun ? `No run is active. Last run: ${lastRun.config.scenario} with ${lastRun.strategy}`
          : 'No run is active.'}
      </p>
      <div className="grid gap-4 sm:grid-cols-3 lg:grid-cols-6">
        <Tile name="Requests per second" value={latest?.requests ?? 0} />
        <Tile name="Successful holds, last minute" value={total('reserved')} />
        <Tile name="Sold-out replies, last minute" value={total('soldOut')} />
        <Tile name="Errors, last minute" value={total('errors')} />
        <Tile name="Remaining stock" value={latest?.availableStock ?? '-'} />
        <div className="card">
          <p className="text-sm text-ink">Oversold by</p>
          <p className={`font-display text-5xl font-bold tabular-nums ${!oversoldBy ? 'text-success' : 'text-danger'}`}>
            {oversoldBy ?? '-'}
          </p>
          {oversoldBy != null && <p className="text-sm font-semibold">{oversoldBy === 0 ? 'Correct' : 'Broken'}</p>}
        </div>
      </div>
      <div className="mt-4 grid gap-4 lg:grid-cols-2">
        <LiveChart title="Requests per second" samples={samples} field="requests" />
        <LiveChart title="p95 latency (ms)" samples={samples} field="p95Ms" />
      </div>
    </section>
  )
}

const Tile = ({ name, value }: { name: string; value: number | string }) => (
  <div className="card">
    <p className="text-sm text-ink">{name}</p>
    <p className="font-display text-3xl font-bold">{typeof value === 'number' ? value.toLocaleString() : value}</p>
  </div>
)

const axis = { stroke: INK, tick: { fill: INK, fontSize: 12 }, tickLine: false, axisLine: false }

function LiveChart({ title, samples, field }: { title: string; samples: Sample[]; field: 'requests' | 'p95Ms' }) {
  const data = samples.map((sample) => ({
    time: new Date(sample.time).toLocaleTimeString(undefined, { hour12: false }),
    value: Math.round(sample[field] * 10) / 10,
  }))
  return (
    <figure className="card">
      <figcaption className="mb-2 font-semibold">{title}, last 60 seconds</figcaption>
      <ResponsiveContainer width="100%" height={200}>
        <LineChart data={data} margin={{ right: 12 }}>
          <CartesianGrid vertical={false} stroke={GRID} />
          <XAxis dataKey="time" minTickGap={60} {...axis} />
          <YAxis width={52} {...axis} />
          <Tooltip formatter={(value) => [value, title]} />
          <Line dataKey="value" stroke="#257de0" strokeWidth={2} dot={false} isAnimationActive={false} />
        </LineChart>
      </ResponsiveContainer>
    </figure>
  )
}

const median = (values: number[]) => values.sort((a, b) => a - b)[Math.floor(values.length / 2)]

/** Median of the last 3 rush runs of each strategy with the standard pool of 10 connections. */
function compare(runs: TestRun[]) {
  return STRATEGIES.flatMap((strategy) => {
    const last = runs
      .filter((run) => run.strategy === strategy && run.config.scenario === 'rush' && run.summary?.latency && run.summary.machine?.dbPoolSize === 10)
      .slice(0, 3)
    if (last.length === 0) return []
    const of = (pick: (run: TestRun) => number) => median(last.map(pick))
    return [{
      strategy,
      runs: last.length,
      oversoldBy: of((run) => run.oversoldBy!),
      requestsPerSecond: Math.round(of((run) => run.summary!.requestsPerSecond!)),
      p50: Math.round(of((run) => run.summary!.latency!.p50)),
      p95: Math.round(of((run) => run.summary!.latency!.p95)),
      p99: Math.round(of((run) => run.summary!.latency!.p99)),
    }]
  })
}

function Comparison({ runs }: { runs: TestRun[] }) {
  const rows = compare(runs)
  if (rows.length === 0) return null
  return (
    <section className="mt-10">
      <h2 className="font-display text-2xl font-bold">Strategies compared</h2>
      <p className="mb-4 text-ink">Rush test, median of the last 3 runs with 10 database connections, measured by k6</p>
      <div className="grid gap-4 lg:grid-cols-2">
        <figure className="card">
          <figcaption className="mb-2 font-semibold">Latency (ms), lower is better</figcaption>
          <ResponsiveContainer width="100%" height={260}>
            <BarChart data={rows} barGap={2} barCategoryGap="25%">
              <CartesianGrid vertical={false} stroke={GRID} />
              <XAxis dataKey="strategy" {...axis} />
              <YAxis width={52} {...axis} />
              <Tooltip cursor={{ fill: '#f4f4f4' }} />
              <Legend iconType="circle" formatter={(name) => <span style={{ color: INK }}>{name}</span>} itemSorter={null} />
              {PERCENTILES.map(([name, color]) => (
                <Bar key={name} dataKey={name} fill={color} radius={[4, 4, 0, 0]} maxBarSize={36} isAnimationActive={false} />
              ))}
            </BarChart>
          </ResponsiveContainer>
        </figure>
        <Table
          caption="Strategy comparison"
          head={['Strategy', 'Oversold by', 'Requests/s', 'p50', 'p95', 'p99', 'Runs']}
          rows={rows.map((row) => [row.strategy, [row.strategy, row.oversoldBy, row.requestsPerSecond, row.p50, row.p95, row.p99, row.runs]])}
        />
      </div>
    </section>
  )
}

function SavedRuns({ runs }: { runs: TestRun[] }) {
  if (runs.length === 0) return <p className="mt-8">No saved runs yet. Start one with load/run.sh rush ATOMIC</p>
  const ms = (value?: number) => (value === undefined ? '-' : Math.round(value))
  return (
    <section className="mt-10">
      <h2 className="mb-4 font-display text-2xl font-bold">Saved runs</h2>
      <Table
        caption="Saved runs"
        head={['Started', 'Scenario', 'Strategy', 'Pool', 'Oversold by', 'Requests/s', 'p95 (ms)']}
        rows={runs.map((run) => [run.id, [
          formatDateTime(run.startedAt), run.config.scenario, run.strategy, run.summary?.machine?.dbPoolSize ?? '-',
          run.oversoldBy ?? 'Not finished', ms(run.summary?.requestsPerSecond), ms(run.summary?.latency?.p95),
        ]])}
      />
    </section>
  )
}

function Table({ caption, head, rows }: { caption: string; head: string[]; rows: [string, (string | number)[]][] }) {
  return (
    <div className="card relative overflow-x-auto" tabIndex={0}>
      <table className="w-full text-left tabular-nums">
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>{head.map((name) => <th key={name} scope="col" className="pr-4 pb-2 text-sm font-medium whitespace-nowrap text-ink">{name}</th>)}</tr>
        </thead>
        <tbody>
          {rows.map(([key, cells]) => (
            <tr key={key} className="border-t border-line">
              {cells.map((cell, index) => <td key={index} className="py-2 pr-4 whitespace-nowrap">{typeof cell === 'number' ? cell.toLocaleString() : cell}</td>)}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
