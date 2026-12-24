const BROKEN = `-- 1. Read the stock
SELECT available_stock
FROM sales WHERE id = :sale;

-- 2. Java checks: is it above 0?

-- 3. Write back that number minus 1
UPDATE sales
SET available_stock = :read - 1
WHERE id = :sale;`

const FIXED = `-- Check and take in one step
UPDATE sales
SET available_stock = available_stock - 1
WHERE id = :sale
  AND available_stock > 0
RETURNING available_stock + 1;`

export function WhyItHappens() {
  return (
    <section className="mt-12">
      <h2 className="font-display text-3xl font-bold">Why did this happen?</h2>
      <div className="mt-5 grid gap-7 md:grid-cols-2">
        <Code title="Broken: read, then write" code={BROKEN}>
          Between steps 1 and 3, other buyers read the same number. All of them pass the check, and all of them are sold the
          same unit.
        </Code>
        <Code title="Fixed: one UPDATE" code={FIXED}>
          PostgreSQL lets one buyer at a time change the row. The next buyer waits, then the condition is checked again on
          the new number. At 0, no row changes and the buyer hears "sold out".
        </Code>
      </div>
    </section>
  )
}

const Code = ({ title, code, children }: { title: string; code: string; children: string }) => (
  <div className="min-w-0">
    <h3 className="mb-2 text-lg font-semibold">{title}</h3>
    <pre tabIndex={0} className="overflow-x-auto rounded-2xl bg-panel p-3 text-xs leading-relaxed sm:p-4 lg:text-sm">
      <code>{code}</code>
    </pre>
    <p className="mt-3 max-w-prose text-soft">{children}</p>
  </div>
)
