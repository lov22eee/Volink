// Server calls. The access token lives only in memory; the HttpOnly refresh cookie restores it after a reload.
import { Capacitor, registerPlugin } from '@capacitor/core'
import type { Errors } from './rules'

export const preview = Boolean(window.__VOLINK_UI_DEMO__)

export type Organization = { id: number; name: string; status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'SUSPENDED'; rejectReason: string | null }
export type User = {
  id: number; email: string; name: string; role: 'USER' | 'ADMIN'; memberType: 'GENERAL' | 'INSTITUTION'
  status: string; interests: string[]; organization: Organization | null
  /** KAKAO / GOOGLE when the member signed up with them (V15). */
  providers?: string[]
}
export type LiveActivity = {
  id: number; title: string; description: string; category: string; activityType: 'GENERAL' | 'INSTITUTION'
  organizationName: string | null; placeId: number | null; placeName: string | null; placeAddress?: string | null; meetingPoint?: string | null
  date: string; startTime: string
  durationMinutes: number; capacity: number; confirmed: number; status: string; riskLevel: 'LOW' | 'REVIEW' | 'BLOCKED'
  organizerName: string; riskReasons?: string | null; reviewNote?: string | null
  /** Week 7: people on the waiting list; the organizer's real name only for the organizer, admins and confirmed people; what they have run. */
  extraMinutes?: number; extraReason?: string | null; extraAt?: string | null
  waiting?: number; organizerRealName?: string | null; organizerNicknamed?: boolean; organizerStats?: { hosted: number; finished: number }
  latitude?: number | null; longitude?: number | null; distanceKm?: number; organizerId?: number; supplies?: { name: string; provided: boolean }[]
  /** Only for the organizer: applications that lock the full edit. */
  applicants?: number
  /** Week 6 (V9): labels, one reschedule, the organizer's cancel reason; counts only in the organizer's own list. */
  difficulty?: 'EASY' | 'NORMAL' | 'HARD'; placeKind?: 'OUTDOOR' | 'INDOOR' | 'MIXED'; newcomerOk?: boolean | number; autoApprove?: boolean | number
  /** V36: the 1365 recruitment page an institution also posted (link only). */
  vmsLink?: string | null
  /** V37: false = 만 19세 이상만; the one question asked when applying; the institution (for its public page). */
  youthOk?: boolean | number; applyQuestion?: string | null; organizationId?: number | null
  rescheduleCount?: number; checkinOpenedAt?: string | null; cancelReason?: string | null; pending?: number; unanswered?: number; checkedIn?: number
  /** V18: the organizer's cancellation (organizer and applicants only). Counts are null for cancellations before V18. */
  cancellation?: { reasonCode: string; reasonLabel: string; message: string; statusBefore: string; confirmedCount: number | null; waitingCount: number | null; appliedCount: number | null; cancelledAt: string }
}
export type ParticipationStatus = 'APPLIED' | 'CONFIRMED' | 'REJECTED' | 'WAITLISTED' | 'OFFERED' | 'EXPIRED' | 'CANCELLED' | 'CHECKED_IN' | 'COMPLETED' | 'NO_SHOW' | 'HELD' | 'INVALIDATED'
export type Participation = { id: number; status: ParticipationStatus; waitOrder: number | null; offerExpiresAt: string | null; cancelCount?: number; lateMinutes?: number | null }
export type Seats = { confirmed: number; offered: number; waiting: number; pending: number }
export type ViewerInfo = Seats & { participation: Participation | null }
export type Applicant = Participation & { name: string; appliedAt: string; answer?: string | null; checkInMethod?: 'QR' | 'CODE' | 'MANUAL' | null; checkInReason?: string | null; checkedInAt?: string | null }
export type MyRecord = { id: number; activityId: number; title: string; placeName: string | null; date: string; startTime: string; durationMinutes: number; checkInMethod: 'QR' | 'MANUAL'; confirmedAt: string; appealDeadline: string; status: 'VALID' | 'HELD' | 'INVALIDATED' }
export type MyParticipation = Participation & { activityId: number; title: string; placeName: string | null; date: string; startTime: string; durationMinutes?: number; activityStatus?: string; cancelReason?: string | null; organizerId?: number; checkinOpen?: boolean | number }
export type AppNotification = { id: number; type: string; title: string; body: string; link: string | null; read: boolean | number; createdAt: string }
export type PlaceInfo = {
  id: number; name: string; area: string; addressNote?: string; meetingPoint?: string | null
  latitude: number | null; longitude: number | null; coordinateStatus?: string
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public fieldErrors: Errors) {
    super(message)
  }
}

let accessToken: string | null = null

// The Android app (Capacitor) runs its bundled pages at https://localhost, so it calls the server by its address and
// keeps the refresh token itself (the server returns it in the body only to the app's origin). The site leaves this
// empty: same-origin calls and the HttpOnly cookie.
let server = ''
const KEEP = 'volink.refresh'
export function setServer(base: string) { server = base.replace(/\/+$/, '') }
export function serverBase() { return server }
/** The public site address, for links people open outside the app (the check-in QR). */
export function siteUrl() { return server ? server + '/' : window.location.origin + window.location.pathname }
/**
 * The organizer's QR (2026-11-08): https://site/c/{id}?t=… — a real path, so a phone with the Volink app opens the app
 * (Android App Links, /.well-known/assetlinks.json) and any other phone gets the web check-in page (main.tsx).
 */
export function checkInLink(id: number, token: string) { return siteUrl() + 'c/' + id + '?t=' + encodeURIComponent(token) }
function kept() { try { return localStorage.getItem(KEEP) } catch { return null } }
// 2026-11-30 (기기 확인): the app also keeps the refresh token in its own storage, written to disk at once. The WebView's
// localStorage writes lazily, so closing the app from the recent apps right after a login or a renewal lost the new token.
const store = registerPlugin<{ get(o: { key: string }): Promise<{ value: string | null }>; set(o: { key: string; value: string }): Promise<void>; remove(o: { key: string }): Promise<void> }>('VolinkStore')
const native = () => Boolean(server) && Capacitor.isNativePlatform()
function keep(token: string | null | undefined) {
  try { if (token) localStorage.setItem(KEEP, token); else localStorage.removeItem(KEEP) } catch { /* storage blocked */ }
  if (native()) void (token ? store.set({ key: KEEP, value: token }) : store.remove({ key: KEEP })).catch(() => { /* an older app without it */ })
}
/** App start: the token in the app's own storage is the latest one written; it replaces a missing or older WebView copy. */
export async function restoreKept() {
  if (!native()) return
  try {
    const { value } = await store.get({ key: KEEP })
    if (value) localStorage.setItem(KEEP, value)
    else if (kept()) void store.set({ key: KEEP, value: kept()! }).catch(() => {})
  } catch { /* an older app without it, or storage blocked: the WebView copy as before */ }
}

export function setToken(token: string | null) {
  accessToken = token
}

async function send(path: string, method: string, body: unknown, withToken: boolean) {
  const headers: Record<string, string> = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (withToken && accessToken) headers.Authorization = 'Bearer ' + accessToken
  return fetch(server + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), credentials: server ? 'omit' : 'same-origin' })
}

async function parse(response: Response) {
  if (response.status === 204) return null
  const text = await response.text()
  const data = text ? JSON.parse(text) : null
  if (!response.ok) {
    const fieldErrors: Errors = {}
    for (const item of data?.fieldErrors ?? []) fieldErrors[item.field] = item.message
    // 1인 1계정 (V42): the app opens the phone sheet wherever 신청 · 모집글 · 글쓰기 was stopped for it.
    if (data?.code === 'PHONE_REQUIRED') window.dispatchEvent(new Event('volink:phone-required'))
    throw new ApiError(response.status, data?.code ?? 'ERROR', data?.message ?? '요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.', fieldErrors)
  }
  return data
}

/** Calls the server; an expired access token is renewed once through the refresh cookie. */
/** Week 7: a server path as a full address (the app calls the server by its own origin; images need the full URL). */
export const serverUrl = (path: string) => server + path

/** Week 7: a file the admin opens with their token (report photos have no public address). */
export async function apiBlob(path: string): Promise<Blob> {
  const go = () => fetch(server + path, { headers: accessToken ? { Authorization: 'Bearer ' + accessToken } : {}, credentials: server ? 'omit' : 'same-origin' })
  let response = await go()
  if (response.status === 401 && accessToken && await refresh()) response = await go()
  if (!response.ok) throw new Error('불러오지 못했어요')
  return response.blob()
}

/** Week 7: one photo upload (multipart); the server re-encodes it and returns its id and address. */
export async function uploadPhoto(file: Blob): Promise<{ id: number; url: string; width: number; height: number }> {
  const go = () => {
    const form = new FormData()
    form.append('file', file, 'photo.jpg')
    return fetch(server + '/api/photos', { method: 'POST', body: form, headers: accessToken ? { Authorization: 'Bearer ' + accessToken } : {}, credentials: server ? 'omit' : 'same-origin' })
  }
  let response = await go()
  if (response.status === 401 && accessToken && await refresh()) response = await go()
  return parse(response)
}

/** 기관 확인 서류 (2026-11-12): one file (PDF·JPG·PNG) sent as it is, with its own name. */
export async function uploadFile<T>(path: string, file: File): Promise<T> {
  const go = () => {
    const form = new FormData()
    form.append('file', file, file.name)
    return fetch(server + path, { method: 'POST', body: form, headers: accessToken ? { Authorization: 'Bearer ' + accessToken } : {}, credentials: server ? 'omit' : 'same-origin' })
  }
  let response = await go()
  if (response.status === 401 && accessToken && await refresh()) response = await go()
  return parse(response)
}

export async function api<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
  let response = await send(path, method, body, true)
  if (response.status === 401 && accessToken && !path.startsWith('/api/auth/')) {
    if (await refresh()) response = await send(path, method, body, true)
  }
  return parse(response)
}

type Session = { accessToken: string; user: User; refreshToken?: string }

function start(session: Session) {
  accessToken = session.accessToken
  if (server) keep(session.refreshToken)
  hint(true)
  return session.user
}

// The refresh cookie is single-use (rotated on every refresh). Two refreshes at once (React's double effect in
// development, or two requests renewing an expired token together) would send the same cookie twice, and the
// second would be refused and log the person out. So every caller shares one in-flight refresh.
let refreshing: Promise<User | null> | null = null

// Remembers only that this browser signed in (no token, no name), so a first-time visitor does not send a refresh
// request that can only fail. The session itself still lives in the HttpOnly cookie.
const SIGNED_IN = 'volink.signedIn'
function hint(on: boolean) { try { if (on) localStorage.setItem(SIGNED_IN, '1'); else localStorage.removeItem(SIGNED_IN) } catch { /* storage blocked */ } }
export function mayHaveSession() { if (server) return Boolean(kept()); try { return localStorage.getItem(SIGNED_IN) === '1' } catch { return true } }

export function refresh(): Promise<User | null> {
  refreshing ??= (async () => {
    try {
      const token = server ? kept() : null
      if (server && !token) { accessToken = null; return null }
      // 2026-11-30: right after the app opens the network may not be up yet (or the server is restarting): try again a
      // couple of times before showing the login screen. Only a refused token (401) is forgotten.
      let response: Response | null = null
      for (let attempt = 0; attempt < 3; attempt++) {
        try { response = await send('/api/auth/refresh', 'POST', server ? { refreshToken: token } : undefined, false) } catch { response = null }
        if (response && (response.ok || response.status < 500)) break
        await new Promise(done => setTimeout(done, 1200))
      }
      if (!response) { accessToken = null; return null }
      if (!response.ok) { accessToken = null; if (response.status === 401) { hint(false); keep(null) } return null }
      return start(await response.json())
    } finally {
      refreshing = null
    }
  })()
  return refreshing
}

/** memberType = the app's login tab; the server refuses a tab that does not match the account (after the password). */
export async function login(email: string, password: string, memberType?: 'GENERAL' | 'INSTITUTION'): Promise<User> {
  return start(await api<Session>('/api/auth/login', 'POST', memberType ? { email, password, memberType } : { email, password }))
}

/** Kakao / Google: after the provider sends the browser back, a one-time code becomes the session. */
export async function finishSocial(code: string): Promise<User> {
  return start(await api<Session>('/api/auth/oauth/finish', 'POST', { code }))
}

/** First Kakao / Google login: the signup form (personal member) and then the session. */
export async function completeSocial(body: { ticket: string; name: string; birthDate: string; interests: string[]; agreedNotice: boolean }): Promise<User> {
  return start(await api<Session>('/api/auth/oauth/complete', 'POST', body))
}

export async function logout() {
  try { await send('/api/auth/logout', 'POST', server ? { refreshToken: kept() } : undefined, false) } finally { accessToken = null; hint(false); keep(null) }
}
