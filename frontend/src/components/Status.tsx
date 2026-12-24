import type { ReactNode } from 'react'

export const Loading = ({ what }: { what: string }) => <p role="status">Loading {what}...</p>

export function ErrorNote({ error, retry }: { error: Error; retry?: () => void }) {
  return (
    <div role="alert" className="flex flex-wrap items-center gap-3 font-medium text-danger">
      <p>{error.message}</p>
      {retry && (
        <button className="btn-quiet" onClick={retry}>
          Try again
        </button>
      )}
    </div>
  )
}

export function Page({ title, children, wide }: { title: string; children: ReactNode; wide?: boolean }) {
  return (
    <main className={`mx-auto w-full px-4 py-8 ${wide ? 'max-w-6xl' : 'max-w-3xl'}`}>
      <title>{`${title} - Flash sale`}</title>
      <h1 className="mb-6 font-display text-3xl font-bold">{title}</h1>
      {children}
    </main>
  )
}
