import { useMutation } from '@tanstack/react-query'
import type { FormEvent } from 'react'
import { Link, Navigate, useLocation } from 'react-router'
import { ApiError, post } from '../../api/client'
import { ErrorNote, Page } from '../../components/Status'
import { setSession, useSession } from '../../lib/session'

export const LoginPage = () => <AuthPage register={false} />
export const RegisterPage = () => <AuthPage register />

function AuthPage({ register }: { register: boolean }) {
  const session = useSession()
  const { state } = useLocation()
  const submit = useMutation({
    mutationFn: async (account: { email: string; password: string }) => {
      if (register) await post('/api/auth/register', account)
      return post<{ token: string }>('/api/auth/login', account)
    },
    onSuccess: ({ token }) => setSession(token),
  })

  // Runs right after login too, and returns to the page the visitor came from.
  if (session) return <Navigate to={state?.from ?? '/'} replace />

  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    submit.mutate({ email: String(form.get('email')), password: String(form.get('password')) })
  }

  const fields = submit.error instanceof ApiError ? submit.error.body.errors : undefined
  return (
    <Page title={register ? 'Create an account' : 'Log in'}>
      <form onSubmit={onSubmit} className="grid max-w-sm gap-4">
        <label className="grid gap-1 font-medium">
          Email
          <input className="field" name="email" type="email" autoComplete="email" required />
          {fields?.email && <span className="text-danger">Email {fields.email}</span>}
        </label>
        <label className="grid gap-1 font-medium">
          Password
          <input
            className="field"
            name="password"
            type="password"
            autoComplete={register ? 'new-password' : 'current-password'}
            minLength={register ? 8 : undefined}
            required
          />
          {register && <span className="text-sm font-normal text-ink">At least 8 characters</span>}
          {fields?.password && <span className="text-danger">Password {fields.password}</span>}
        </label>
        {submit.error && !fields && <ErrorNote error={submit.error} />}
        <button className="btn" disabled={submit.isPending}>
          {submit.isPending ? 'One moment...' : register ? 'Create account' : 'Log in'}
        </button>
      </form>
      <p className="mt-6">
        {register ? 'Already have an account? ' : 'New here? '}
        <Link className="underline" to={register ? '/login' : '/register'} state={state} replace>
          {register ? 'Log in' : 'Create an account'}
        </Link>
      </p>
    </Page>
  )
}
