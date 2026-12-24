import { useState } from 'react'

/** Keeps its space while loading, and shows the product's first letter if the image is missing. */
export function ProductImage({ url, name, className }: { url: string; name: string; className: string }) {
  const [failed, setFailed] = useState(false)
  return (
    <div className={`flex items-center justify-center overflow-hidden rounded-xl bg-line ${className}`}>
      {failed ? (
        <span aria-hidden className="font-display text-5xl font-bold text-ink">
          {name.charAt(0)}
        </span>
      ) : (
        <img src={url} alt="" className="size-full object-cover" onError={() => setFailed(true)} />
      )}
    </div>
  )
}
