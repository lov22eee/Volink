import { test, expect } from '@playwright/test'
import type { Locator, Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'

// Local dev only: the ignored ../.env holds the database user and the demo admin password.
const env = Object.fromEntries(readFileSync(new URL('../../.env', import.meta.url), 'utf8').split('\n').filter(row => row.includes('=') && !row.startsWith('#')).map(row => [row.slice(0, row.indexOf('=')), row.slice(row.indexOf('=') + 1).trim()]))
/** Moves an activity's start so check-in is open now (the API never allows this; dev database only). */
function moveActivity(id: string, startMinutesFromNow: number) {
  const korea = (minutes: number) => new Date(Date.now() + 9 * 3_600_000 + minutes * 60_000).toISOString().slice(0, 19).replace('T', ' ')
  const sql = `UPDATE activities SET starts_at = '${korea(startMinutesFromNow)}', ends_at = '${korea(startMinutesFromNow + 60)}' WHERE id = ${Number(id)}`
  execFileSync('docker', ['compose', 'exec', '-T', '-e', 'MYSQL_PWD=' + env.MYSQL_PASSWORD, 'db', 'mysql', '-u', env.MYSQL_USER, process.env.E2E_MYSQL_DATABASE ?? env.MYSQL_DATABASE, '-e', sql], { cwd: '..' })
}

// Android app screens (vite --mode app). Login first, five bottom tabs, state-based detail, organizer dashboard.
const password = 'example123'
const unique = (prefix: string) => `${prefix}-${Date.now()}-${Math.floor(Math.random() * 1e6)}@example.com`
const inDays = (n: number) => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date(Date.now() + n * 86_400_000))

async function signupByApi(page: Page, name: string) {
  const email = unique('app')
  const response = await page.request.post('/api/auth/signup', { data: { memberType: 'GENERAL', name, email, password, birthDate: '2000-01-01', interests: ['환경'], agreedNotice: true } })
  expect(response.ok()).toBeTruthy()
  return email
}

/** Our own calendar sheet (2026-11-06): open the field, go to the month, tap the day. */
/** A 1365 연결 card: the consent sheet comes first (2026-11-07), then the page (on the web: the paste box). */
async function labCard(page: Page, name: RegExp) {
  await page.getByRole('button', { name }).click()
  // After the first connection the card asks 1365에서 가져오기 / 직접 추가하기 instead (2026-11-07).
  const consent = page.getByRole('dialog', { name: '연결 전에 확인해 주세요' }).getByRole('button', { name: '동의하고 계속하기' })
  const from1365 = page.getByRole('button', { name: /^1365에서 가져오기/ })
  // 2026-11-30: after one agreement the consent sheet is skipped and the page (here: the paste box) opens at once.
  const paste = page.getByPlaceholder(/1365 신청 현황/)
  await expect(consent.or(from1365).or(paste).first()).toBeVisible()
  if (await from1365.isVisible()) await from1365.click()
  await expect(consent.or(paste).first()).toBeVisible()
  if (await consent.isVisible()) await consent.click()
  await expect(paste).toBeVisible()
}

async function pickDay(page: Page, field: string | RegExp, date: string) {
  await page.getByRole('button', { name: field }).last().click()
  const sheet = page.getByRole('dialog', { name: '날짜' })
  const [y, m, d] = date.split('-').map(Number)
  for (let i = 0; i < 14 && !(await sheet.getByText(`${y}년 ${m}월`).count()); i++) await sheet.getByRole('button', { name: '다음 달' }).click()
  await sheet.locator('button.m-day').filter({ hasText: new RegExp(`^${d}$`) }).click()
  await expect(sheet).toHaveCount(0)
}

/** The time sheet's three wheels (오전/오후 · 시 · 분), 2026-11-26. */
async function pickTime(scope: Locator, label: string, half: '오전' | '오후', hour: number, minute: number) {
  await scope.getByRole('listbox', { name: label + ' 오전/오후' }).getByRole('option', { name: half, exact: true }).click()
  await scope.getByRole('listbox', { name: label + ' 시' }).getByRole('option', { name: hour + '시', exact: true }).click()
  await scope.getByRole('listbox', { name: label + ' 분' }).getByRole('option', { name: String(minute).padStart(2, '0') + '분', exact: true }).click()
}

/** The suggested nickname is random and may already be taken in a busy test database: ask for another one. */
async function agreeNickname(page: Page) {
  const sheet = page.getByRole('dialog', { name: '모집글에 보일 닉네임' })
  for (let i = 0; i < 5; i++) {
    await sheet.getByRole('button', { name: '동의하고 이 닉네임으로 시작' }).click()
    if (await sheet.waitFor({ state: 'hidden', timeout: 3000 }).then(() => true, () => false)) return
    await sheet.getByRole('button', { name: '닉네임 새로 추천받기' }).click()
  }
  throw new Error('no free nickname')
}

async function login(page: Page, email: string) {
  await page.goto('/#/login')
  await page.getByLabel('이메일').fill(email)
  await page.getByLabel('비밀번호', { exact: true }).fill(password)
  await page.getByRole('button', { name: '로그인', exact: true }).click()
  await expect(page).toHaveURL(/#\/home$/)
}

test('login tabs: 기관회원 signs up with e-mail only, waits for 기관 확인, and a wrong tab is pointed to the right one', async ({ page }) => {
  // Personal tab shows Kakao / Google; the institution tab hides them and says e-mail only.
  await page.goto('/#/login')
  await expect(page.getByRole('button', { name: '카카오로 로그인' })).toBeVisible()
  await page.getByRole('tab', { name: '기관회원' }).click()
  await expect(page.getByRole('button', { name: '카카오로 로그인' })).toHaveCount(0)
  await expect(page.getByText('기관회원은 이메일로만 로그인할 수 있어요')).toBeVisible()
  // A personal account on the institution tab: the right password, no session, a pointer to the other tab.
  const personal = await signupByApi(page, '개인 탭 확인')
  await page.getByLabel('이메일').fill(personal)
  await page.getByLabel('비밀번호', { exact: true }).fill(password)
  await page.getByRole('button', { name: '로그인', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('개인 회원 계정이에요. 개인회원 탭에서 로그인해 주세요.')
  await expect(page).toHaveURL(/#\/login/)

  // 기관회원 가입: agreements first, the manager (e-mail, password, name — no birth date), then the organization.
  await page.getByRole('link', { name: '기관회원 가입' }).click()
  await expect(page.getByRole('heading', { name: '시작하기 전에 확인해 주세요' })).toBeVisible()
  const next = page.getByRole('button', { name: '다음' })
  await expect(next).toBeDisabled()
  await page.getByText('모두 동의').click()
  await next.click()
  await expect(page.getByRole('heading', { name: '담당자 이메일을 알려 주세요' })).toBeVisible()
  const email = unique('org')
  await page.getByPlaceholder('example@email.com').fill(email)
  await next.click()
  await page.getByLabel('비밀번호', { exact: true }).fill(password)
  await page.getByLabel('비밀번호 확인').fill(password)
  await next.click()
  await page.getByPlaceholder('이름').fill('기관 담당자')
  await next.click()
  await expect(page.getByRole('heading', { name: '어떤 기관인가요?' })).toBeVisible()
  await page.getByRole('button', { name: '자원봉사센터' }).click()
  await next.click()
  const orgName = '앱 시험 기관 ' + Date.now()
  await page.getByLabel('기관명').fill(orgName)
  await next.click()
  await expect(page.getByRole('heading', { name: '기관 주소를 알려 주세요' })).toBeVisible()
  await page.getByRole('button', { name: /직접 입력/ }).click()
  await page.getByLabel('기관 주소').fill('경기 양주시 부흥로 1533')
  await next.click()
  await page.getByLabel('기관 연락처').fill('031-000-0000')
  await next.click()
  await expect(page.getByRole('heading', { name: '1365 수요처인가요?' })).toBeVisible()
  await page.getByRole('button', { name: '네, 등록돼 있어요' }).click()
  await page.getByLabel('1365 수요처 번호').fill('VMS-77')
  await page.getByRole('button', { name: '제출하기' }).click()
  // Right after: may we tell you when it is done? (the phone prompt is not available in the browser test)
  const ask = page.getByRole('dialog', { name: '기관 확인이 끝나면 알려 드릴까요?' })
  await expect(ask).toBeVisible()
  await ask.getByRole('button', { name: '허용하지 않기' }).click()
  // Before 기관 확인: only the review status (no tabs).
  await expect(page.getByRole('heading', { name: '기관 확인을 기다리고 있어요' })).toBeVisible()
  await expect(page.getByText(orgName)).toBeVisible()
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0)
  await page.getByRole('button', { name: '다시 확인하기' }).click()
  await expect(page.getByText('아직 확인 중이에요')).toBeVisible()

  // The admin confirms it (with a reason) → 다시 확인하기 opens the app.
  const adminLogin = await page.request.post('/api/auth/login', { data: { email: 'admin-01@demo.volink.kr', password: env.DEMO_ACCOUNT_PASSWORD } })
  const admin = 'Bearer ' + (await adminLogin.json()).accessToken
  const pending = await (await page.request.get('/api/admin/organizations?status=PENDING', { headers: { Authorization: admin } })).json() as { id: number; name: string }[]
  const org = pending.find(o => o.name === orgName)!
  expect((await page.request.post(`/api/admin/organizations/${org.id}/approve`, { headers: { Authorization: admin }, data: { reason: '앱 시험 기관 확인' } })).ok()).toBeTruthy()
  await page.getByRole('button', { name: '다시 확인하기' }).click()
  await expect(page).toHaveURL(/#\/home$/)
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible()

  // The institution account on the personal tab is pointed back.
  const other = await browserLogin(page, email, 'GENERAL')
  expect(other.code).toBe('MEMBER_TYPE_MISMATCH')
})

async function browserLogin(page: Page, email: string, memberType: string) {
  return (await page.request.post('/api/auth/login', { data: { email, password, memberType } })).json() as Promise<{ code?: string }>
}

async function tokenFor(page: Page, email: string) {
  const response = await page.request.post('/api/auth/login', { data: { email, password } })
  return 'Bearer ' + (await response.json()).accessToken
}

test('nothing is shown before signing in, and the personal tab signs up a personal member one question at a time', async ({ page }) => {
  await page.goto('/#/find')
  await expect(page.getByRole('button', { name: '로그인', exact: true })).toBeVisible()
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '개인회원' })).toHaveAttribute('aria-selected', 'true')
  await page.getByRole('link', { name: '회원가입' }).click()
  // Agreements first; one question per screen; no answers piled up below.
  await expect(page.getByRole('heading', { name: '시작하기 전에 확인해 주세요' })).toBeVisible()
  const next = page.getByRole('button', { name: '다음' })
  await expect(next).toBeDisabled()
  await page.getByText('모두 동의').click()
  await next.click()
  await expect(page.getByRole('heading', { name: '이메일을 알려 주세요' })).toBeVisible()
  await expect(next).toBeDisabled()
  await page.getByPlaceholder('example@email.com').fill(unique('signup'))
  await next.click()
  await expect(page.getByRole('heading', { name: '비밀번호를 정해 주세요' })).toBeVisible()
  await page.getByLabel('비밀번호', { exact: true }).fill('abcdefgh')
  await expect(page.getByLabel('비밀번호 확인')).toHaveCount(0)
  await page.getByLabel('비밀번호', { exact: true }).fill('abcd1234')
  await page.getByLabel('비밀번호 확인').fill('abcd1234')
  await next.click()
  await expect(page.getByRole('button', { name: '이메일 고치기' })).toHaveCount(0)
  await page.getByPlaceholder('이름').fill('앱 회원')
  await next.click()
  // The birth wheel is on the page; under 14 cannot go on.
  await page.getByRole('option', { name: `${new Date().getFullYear() - 10}년` }).click()
  await expect(next).toBeDisabled()
  await page.getByRole('option', { name: '2003년' }).click()
  await next.click()
  // Interests are optional: pick up to 3 or leave them for later.
  await expect(page.getByRole('heading', { name: '관심 있는 봉사를 골라 주세요' })).toBeVisible()
  await expect(page.getByRole('button', { name: '나중에 고르고 가입하기' })).toBeVisible()
  await page.getByRole('button', { name: '환경' }).click()
  await expect(page.getByText('기관 회원', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '가입하고 시작하기' }).click()
  // Right after signup: why location, then why notifications; both can wait.
  await expect(page).toHaveURL(/#\/welcome$/)
  await expect(page.getByRole('heading', { name: '위치를 허용해 주세요' })).toBeVisible()
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await expect(page.getByRole('heading', { name: '알림을 받을까요?' })).toBeVisible()
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await expect(page.getByRole('heading', { name: '1365를 연결할까요?' })).toBeVisible()
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await expect(page).toHaveURL(/#\/home$/)
  await expect(page.getByRole('heading', { name: /앱 회원님/ })).toBeVisible()
  await expect(page.getByRole('navigation', { name: '주요 메뉴' }).getByRole('link')).toHaveCount(5)
})

test('signing up again with the same e-mail: the same password just logs in, another password stays on the e-mail step with a clear note', async ({ page }) => {
  const email = await signupByApi(page, '다시 가입')
  const go = async (pw: string) => {
    await page.goto('/#/login')
    await page.getByRole('link', { name: '회원가입' }).click()
    await page.getByText('모두 동의').click()
    await page.getByRole('button', { name: '다음' }).click()
    await page.getByPlaceholder('example@email.com').fill(email)
    await page.getByRole('button', { name: '다음' }).click()
    await page.getByLabel('비밀번호', { exact: true }).fill(pw)
    await page.getByLabel('비밀번호 확인').fill(pw)
    await page.getByRole('button', { name: '다음' }).click()
    await page.getByPlaceholder('이름').fill('다시 가입')
    await page.getByRole('button', { name: '다음' }).click()
    await page.getByRole('button', { name: '다음' }).click()
    await page.getByRole('button', { name: /가입하기|가입하고 시작하기/ }).click()
  }
  await go('other12345')
  await expect(page.getByRole('heading', { name: '이메일을 알려 주세요' })).toBeVisible()
  await expect(page.getByText('이미 가입한 이메일이에요')).toBeVisible()
  await expect(page.getByRole('button', { name: '다음' })).toBeDisabled()
  await expect(page.getByRole('link', { name: '로그인하러 가기' })).toBeVisible()
  await go(password)
  await expect(page).not.toHaveURL(/#\/signup/)
})

test('빠른 모집: a template fills the post, the organizer picks the place and posts it from one page', async ({ page }) => {
  const organizer = await signupByApi(page, '앱 빠른 모집')
  await login(page, organizer)
  await page.getByRole('navigation', { name: '주요 메뉴' }).getByRole('link', { name: '찾기' }).click()
  await page.getByRole('link', { name: '모집하기' }).click()
  await agreeNickname(page)
  await page.getByRole('link', { name: '새 활동 만들기' }).click()
  await page.getByRole('button', { name: /공원 플로깅/ }).click()
  await expect(page.getByText('공원 산책로 플로깅 함께해요')).toBeVisible()
  await expect(page.getByRole('button', { name: '집게', pressed: true })).toBeVisible()
  await expect(page.getByRole('switch', { name: /신청 바로 확정/ })).toBeChecked()
  // Nothing typed: without a place it says what is missing.
  await page.getByRole('button', { name: '모집 올리기' }).click()
  await expect(page.getByText('장소를 골라 주세요.')).toBeVisible()
  // The time sheet: an end only within 30 min ~ 3 h of the start; a start after sunset says it goes to review.
  await page.getByRole('button', { name: /^시간/ }).click()
  const sheet = page.getByRole('dialog', { name: '시간' })
  await sheet.getByRole('tab', { name: /활동 종료/ }).click()
  // From a 10:00 start the end only goes to 13:00: 오후 has 12시 and 1시, and 1시 only 00분.
  await pickTime(sheet, '활동 종료', '오후', 1, 0)
  await expect(sheet.getByRole('listbox', { name: '활동 종료 시' }).getByRole('option')).toHaveText(['12시', '1시'])
  await expect(sheet.getByRole('listbox', { name: '활동 종료 분' }).getByRole('option')).toHaveText(['00분'])
  await expect(sheet.getByText('활동 시간 3시간')).toBeVisible()
  await sheet.getByRole('tab', { name: /활동 시작/ }).click()
  await pickTime(sheet, '활동 시작', '오후', 8, 0)
  await expect(sheet.getByText(/이후 활동으로 관리자 검토 후 승인될 예정이에요/)).toBeVisible()
  await pickTime(sheet, '활동 시작', '오후', 2, 0)
  await expect(sheet.getByText(/전에 시작해요/)).toBeVisible()
  await sheet.getByRole('button', { name: '이 시간으로 할게요' }).click()
  await page.getByRole('button', { name: /장소를 골라/ }).click()
  const dialog = page.getByRole('dialog', { name: '장소 고르기' })
  await dialog.getByLabel('장소 이름이나 주소').fill('옥정')
  await dialog.getByRole('list', { name: '추천 장소' }).getByRole('button', { name: /옥정중앙공원/ }).click()
  await dialog.getByRole('button', { name: '옥정중앙공원으로 정하기' }).click()
  // The full-screen picker must be gone before the tick (a click during its exit landed on it in CI, 2026-11-28).
  await expect(dialog).toHaveCount(0)
  // Scrolled to the middle first: at the bottom edge the fixed button bar covers it and the tick lands on the bar (CI).
  await page.locator('input[name=safety]').evaluate(el => el.scrollIntoView({ block: 'center' }))
  await page.locator('input[name=safety]').check({ force: true })
  await expect(page.locator('input[name=safety]')).toBeChecked()
  await page.getByRole('button', { name: '모집 올리기' }).click()
  await expect(page.getByRole('heading', { name: '모집을 시작했어요!' })).toBeVisible()
  await expect(page.getByText(/14:00 · 3시간/)).toBeVisible()
  // 지난 활동 다시 모집: the post is listed on the first screen and opens the one-page form filled in (2026-11-29).
  await page.goto('/#/home')
  await page.goto('/#/create')
  await page.getByRole('link', { name: /공원 산책로 플로깅 함께해요/ }).click()
  await expect(page.getByRole('heading', { name: '다시 모집하기' })).toBeVisible()
  await expect(page.getByText('공원 산책로 플로깅 함께해요')).toBeVisible()
  await expect(page.getByRole('button', { name: /옥정중앙공원.*바꾸기/ })).toBeVisible()
})

test('모집글 날짜·시간: tomorrow only offers the starts 24 hours from now, late at night tomorrow cannot be picked, 활동 소개 is optional', async ({ page }) => {
  const organizer = await signupByApi(page, '앱 시간모집자')
  await login(page, organizer)
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date())
  // 15:00 in Korea: tomorrow from 15:10 on (24 hours and 10 minutes to fill in the form).
  await page.clock.setFixedTime(new Date(today + 'T15:00:00+09:00'))
  await page.getByRole('navigation', { name: '주요 메뉴' }).getByRole('link', { name: '찾기' }).click()
  await page.getByRole('link', { name: '모집하기' }).click()
  await agreeNickname(page)
  await page.getByRole('link', { name: '새 활동 만들기' }).click()
  await page.getByRole('button', { name: /직접 만들기/ }).click()
  await page.locator('input[name=title]').fill('시간 확인용 공원 정리 모임')
  await page.getByRole('button', { name: '다음' }).click()
  await expect(page.getByText('활동 소개 선택')).toBeVisible()
  await page.locator('[name=date]').click()
  await page.getByRole('dialog', { name: '날짜' }).getByRole('button', { name: /^내일/ }).click()
  await expect(page.locator('[name=time]')).toContainText('15:10')
  await page.locator('[name=time]').click()
  const half = page.getByRole('listbox', { name: '활동 시작 오전/오후' })
  await expect(half.getByText('오후')).toBeVisible()
  await expect(half.getByText('오전')).toHaveCount(0)
  await page.getByRole('button', { name: '이 시간으로 할게요' }).click()
  // 22:30: nothing is left tomorrow (the last start is 21:30), so the calendar starts the day after.
  await page.clock.setFixedTime(new Date(today + 'T22:30:00+09:00'))
  await page.locator('[name=date]').click()
  await expect(page.getByRole('dialog', { name: '날짜' }).getByRole('button', { name: /^내일/ })).toBeDisabled()
  await expect(page.getByRole('dialog', { name: '날짜' }).getByRole('button', { name: /^모레/ })).toBeEnabled()
})

test('an organizer creates in three steps, a member applies, the organizer approves, and moves the date, and the member is told', async ({ page, browser }) => {
  const organizer = await signupByApi(page, '앱 모집자')
  await login(page, organizer)
  await page.getByRole('navigation', { name: '주요 메뉴' }).getByRole('link', { name: '찾기' }).click()
  await page.getByRole('link', { name: '모집하기' }).click()
  // Week 7 (공개 이름 통일): without a community nickname, one is chosen first; it is shown instead of the name.
  await agreeNickname(page)
  await page.getByRole('link', { name: '새 활동 만들기' }).click()
  // 2026-11-26: a new post starts from 빠른 모집 templates; 직접 만들기 opens the three steps.
  await expect(page.getByRole('button', { name: /공원 플로깅/ })).toBeVisible()
  await page.getByRole('button', { name: /직접 만들기/ }).click()
  await page.getByRole('button', { name: '다음' }).click()
  await expect(page.getByText(/활동 이름은 5~100자/)).toBeVisible()
  // 2026-11-26: a risk word shows in the field itself; the (!) opens a bubble with why.
  await page.locator('input[name=title]').fill('공원 사다리 청소 모임')
  await expect(page.getByText('이 내용으로는 등록할 수 없어요')).toBeVisible()
  await page.getByRole('button', { name: /등록할 수 없는 이유/ }).click()
  await expect(page.getByRole('tooltip')).toContainText('사다리')
  await expect(page.getByRole('button', { name: '다음' })).toBeDisabled()
  await expect(page.getByRole('button', { name: /고칠 곳이 1개 있어요/ })).toBeVisible()
  await page.locator('input[name=title]').fill('앱에서 만든 공원 정리 모임')
  await expect(page.getByText('이 내용으로는 등록할 수 없어요')).toHaveCount(0)
  await page.getByRole('button', { name: '보통' }).click()
  await page.getByRole('button', { name: '다음' }).click()
  await page.getByRole('button', { name: /장소를 골라/ }).click()
  // Full-screen 장소 고르기: the choice and its button stay fixed at the bottom; 만나는 곳 stays on the form.
  const dialog = page.getByRole('dialog', { name: '장소 고르기' })
  await expect(dialog.getByRole('button', { name: '장소를 골라 주세요' })).toBeDisabled()
  // Typing shows suggestions with their badge right under the search box.
  await dialog.getByLabel('장소 이름이나 주소').fill('옥정')
  const suggest = dialog.getByRole('list', { name: '추천 장소' })
  await expect(suggest.getByRole('button', { name: /옥정중앙공원.*바로 공개/ })).toBeVisible()
  await suggest.getByRole('button', { name: /옥정중앙공원/ }).click()
  await expect(suggest).toHaveCount(0)
  await dialog.getByRole('button', { name: '옥정중앙공원으로 정하기' }).click()
  await expect(dialog).toHaveCount(0)
  await expect(page.getByRole('button', { name: /옥정중앙공원.*바꾸기/ })).toBeVisible()
  await page.locator('textarea[name=description]').fill('공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.')
  await page.getByRole('button', { name: '다음' }).click()
  await page.getByRole('button', { name: '한 명 줄이기' }).click()
  await page.getByRole('button', { name: '모집 시작하기' }).click()
  await expect(page.getByText(/안전 안내를 확인/)).toBeVisible()
  await page.locator('input[name=safety]').check({ force: true })
  await page.getByRole('button', { name: '모집 시작하기' }).click()
  await expect(page.getByRole('heading', { name: '모집을 시작했어요!' })).toBeVisible()
  // Once after a new recruitment: put it in the phone calendar? (a file download, skipped here)
  await expect(page.getByRole('dialog', { name: '내 캘린더에도 넣어 둘까요?' })).toBeVisible()
  await page.getByRole('button', { name: '괜찮아요' }).click()
  await page.getByRole('link', { name: '모집 관리로 가기' }).click()
  const id = page.url().match(/manage\/(\d+)/)![1]

  const memberPage = await browser.newPage({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 } })
  const member = await signupByApi(memberPage, '앱 참가자')
  await login(memberPage, member)
  await memberPage.goto('/#/activity/' + id)
  await memberPage.getByRole('button', { name: '신청하기' }).click()
  await memberPage.getByRole('dialog').getByRole('button', { name: '신청하기' }).click()
  await expect(memberPage.getByText('모집자 확인을 기다리고 있어요')).toBeVisible()

  await page.reload()
  await page.getByRole('button', { name: '승인', exact: true }).click()
  await expect(page.getByText('참가 확정').first()).toBeVisible()
  await page.getByRole('button', { name: '활동 메뉴' }).click()
  await page.getByRole('dialog', { name: '활동 관리' }).getByRole('button', { name: /일정 바꾸기/ }).click()
  // One sheet with 활동 시작 / 활동 종료 (2026-11-26): the start keeps the length.
  await page.getByRole('button', { name: /^새 시간/ }).click()
  await pickTime(page.getByRole('dialog', { name: '시간' }), '활동 시작', '오후', 2, 0)
  await expect(page.getByRole('tab', { name: /활동 시작 14:00/ })).toBeVisible()
  await page.getByRole('button', { name: '이 시간으로 할게요' }).click()
  await page.getByPlaceholder(/장소 사정/).fill('오전에 행사가 있어 오후로 옮겨요')
  await page.getByRole('button', { name: '바꾸고 알리기' }).click()
  await expect(page.getByText(/14:00/).first()).toBeVisible()

  await memberPage.reload()
  await expect(memberPage.getByText('참가가 확정됐어요')).toBeVisible()
  await expect(memberPage.getByRole('button', { name: '신청 취소' })).toBeVisible()
  // 신청 취소 (confirmed) needs a reason before it can be sent.
  await memberPage.getByRole('button', { name: '신청 취소' }).click()
  await expect(memberPage.getByRole('button', { name: '못 간다고 알리기' })).toBeDisabled()
  await memberPage.getByRole('button', { name: '몸이 좋지 않아요' }).click()
  await expect(memberPage.getByRole('button', { name: '못 간다고 알리기' })).toBeEnabled()
  await memberPage.keyboard.press('Escape')
  await memberPage.goto('/#/notifications')
  await expect(memberPage.getByText('활동 일정이 바뀌었어요')).toBeVisible()
  await memberPage.close()
})

test('the organizer cancels with a reason and the member sees it', async ({ page, browser }) => {
  const organizer = await signupByApi(page, '취소 모집자')
  const auth = await tokenFor(page, organizer)
  const created = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '취소될 공원 정리 모임', category: '환경', placeId: 1, date: inDays(3), time: '10:00', capacity: 3, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true } })
  const id = (await created.json()).id
  const memberPage = await browser.newPage({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 } })
  const member = await signupByApi(memberPage, '취소 참가자')
  await memberPage.request.post(`/api/activities/${id}/participations`, { headers: { Authorization: await tokenFor(memberPage, member) } })

  await login(page, organizer)
  await page.goto('/#/manage/' + id)
  // 운영 탭 → 취소 시트: 사유·안내 필수, 확인 체크, 미리보기, 최종 확인.
  await page.getByRole('tab', { name: '운영' }).click()
  await page.getByRole('region', { name: '운영' }).getByRole('button', { name: /활동 취소하기/ }).click()
  const sheet = page.getByRole('dialog', { name: '활동을 취소하시겠어요?' })
  await expect(sheet).toContainText('확정 0명 · 대기 0명 · 승인 대기 1명')
  await expect(sheet.getByRole('button', { name: '취소 사유를 골라 주세요' })).toBeDisabled()
  await sheet.getByText('기상 악화 및 안전 문제').click()
  await expect(sheet.getByRole('textbox')).toHaveValue(/기상 악화로 안전하게 활동하기 어려워/)
  await sheet.getByRole('textbox').fill('내일 강풍 예보가 있어 안전을 위해 취소해요.')
  await expect(sheet.getByLabel('취소 안내 미리보기')).toContainText('기상 악화 및 안전 문제(으)로 취소되었습니다')
  await sheet.getByText('취소로 인해 참가자에게 영향이 생긴다는 점을 확인했어요.').click()
  await sheet.getByRole('button', { name: '다음' }).click()
  const confirm = page.getByRole('dialog', { name: '정말 취소할까요?' })
  await expect(confirm).toContainText('되돌릴 수 없어요')
  await confirm.getByRole('button', { name: '활동 취소 확정' }).click()
  await expect(page.getByText('활동 취소 안내')).toBeVisible()
  await expect(page.getByText('취소 당시 확정 0명 · 대기 0명 · 승인 대기 1명')).toBeVisible()
  await expect(page.getByRole('button', { name: /활동 취소하기/ })).toHaveCount(0)

  await login(memberPage, member)
  await memberPage.goto('/#/notifications')
  await memberPage.getByText('봉사활동이 취소되었어요').click()
  await expect(memberPage).toHaveURL(new RegExp('#/activity/' + id))
  await expect(memberPage.getByText('모집자에 의해 취소됨')).toBeVisible()
  await expect(memberPage.getByText('내일 강풍 예보가 있어 안전을 위해 취소해요.')).toBeVisible()
  await expect(memberPage.getByRole('link', { name: '다른 봉사활동 찾아보기' })).toBeVisible()
  await memberPage.close()
})

test('community: a question, a like and a comment, and a review only after completing an activity', async ({ page, browser }) => {
  const writer = await signupByApi(page, '글쓴 회원')
  await login(page, writer)
  await page.getByRole('navigation', { name: '주요 메뉴' }).getByRole('link', { name: '커뮤니티' }).click()
  // First visit: a nickname and the rules before the board opens.
  await expect(page.getByRole('heading', { name: '커뮤니티를 시작할게요!' })).toBeVisible()
  const nickname = '테스트' + Date.now() % 10000
  await page.getByLabel('닉네임', { exact: true }).fill(nickname)
  await page.getByRole('button', { name: '다음' }).click()
  const rules = page.getByRole('dialog', { name: '커뮤니티 이용 규칙' })
  const start = rules.getByRole('button', { name: '시작하기' })
  await expect(start).toBeDisabled()
  await rules.getByText('이용 규칙을 읽었고 지킬게요').click()
  await start.click()
  await expect(page.getByText('함께하는 봉사 이야기')).toBeVisible()
  await expect(page.getByText('나는 ' + nickname)).toHaveCount(0)
  await page.getByRole('radio', { name: '인기순' }).click()
  await expect(page.getByRole('radio', { name: '인기순' })).toHaveAttribute('aria-checked', 'true')
  await page.getByRole('link', { name: '글쓰기' }).first().click()
  // Week 7 (칩 안내): 봉사후기 without a finished activity opens a sheet saying why and what to do.
  await page.getByRole('button', { name: '봉사후기' }).click()
  await expect(page.getByText('끝낸 봉사가 있어야 후기를 쓸 수 있어요')).toBeVisible()
  await page.getByRole('button', { name: '자유 글로 쓸게요' }).click()
  await page.getByRole('button', { name: '질문' }).click()
  await page.locator('input[name=title]').fill('주말에 같이 하실 분 구해요')
  await expect(page.getByText('같이 할 사람을 찾고 있나요?')).toBeVisible()
  const title = '첫 봉사 준비물 질문 ' + Date.now() % 100000
  await page.locator('input[name=title]').fill(title)
  await page.locator('textarea[name=body]').fill('연락 주세요 010-1234-5678')
  await page.getByRole('button', { name: '게시글 등록하기' }).click()
  await expect(page.getByText(/연락처는 올릴 수 없어요/).first()).toBeVisible()
  await page.locator('textarea[name=body]').fill('이번 주말 처음 참여하는데 무엇을 챙기면 좋을까요?')
  await page.getByRole('button', { name: '게시글 등록하기' }).click()
  await expect(page).toHaveURL(/#\/post\/\d+$/)
  const postUrl = page.url()

  const reader = await browser.newPage({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 } })
  const readerEmail = await signupByApi(reader, '읽는 회원')
  await reader.request.put('/api/community/me', { headers: { Authorization: await tokenFor(reader, readerEmail) }, data: { nickname: '읽는이' + Date.now() % 10000, agree: true } })
  await login(reader, readerEmail)
  await reader.goto(postUrl.slice(postUrl.indexOf('#')).replace(/^/, '/'))
  await reader.getByRole('button', { name: /좋아요 0/ }).click()
  await expect(reader.getByRole('button', { name: /좋아요 1/ })).toBeVisible()
  await reader.getByLabel('댓글 내용').fill('장갑이랑 물 챙기세요!')
  await reader.getByRole('button', { name: '댓글 보내기' }).click()
  await expect(reader.getByText('장갑이랑 물 챙기세요!')).toBeVisible()
  // Someone else's post: the menu offers 신고, not edit or delete. Week 7: a reason, then 신고를 받았어요; a second report is refused.
  await reader.getByRole('button', { name: '글 메뉴', exact: true }).click()
  await expect(reader.getByRole('button', { name: '글 수정' })).toHaveCount(0)
  await reader.getByRole('button', { name: '신고하기' }).click()
  await expect(reader.getByRole('button', { name: '신고 보내기' })).toBeDisabled()
  await reader.getByRole('button', { name: '광고·도배' }).click()
  await reader.getByRole('button', { name: '신고 보내기' }).click()
  await expect(reader.getByText('신고를 받았어요')).toBeVisible()
  await reader.getByRole('button', { name: '확인' }).click()
  await reader.getByRole('button', { name: '글 메뉴', exact: true }).click()
  await reader.getByRole('button', { name: '신고하기' }).click()
  await reader.getByRole('button', { name: '광고·도배' }).click()
  await reader.getByRole('button', { name: '신고 보내기' }).click()
  await expect(reader.getByText(/이미 신고했어요/)).toBeVisible()
  await reader.close()

  // The writer fixes the title; the post says 수정됨.
  await page.goto(postUrl.slice(postUrl.indexOf('#')).replace(/^/, '/'))
  await page.getByRole('button', { name: '글 메뉴', exact: true }).click()
  await page.getByRole('button', { name: '글 수정' }).click()
  await page.locator('input[name=title]').fill(title + ' (수정)')
  await page.getByRole('button', { name: '수정 저장하기' }).click()
  await expect(page.getByRole('heading', { name: title + ' (수정)' })).toBeVisible()
  await expect(page.getByText(/수정됨/)).toBeVisible()

  await page.goto('/#/notifications')
  await expect(page.getByText('내 글에 댓글이 달렸어요')).toBeVisible()
  await page.goto('/#/community')
  // The shared dev database keeps posts from earlier runs, so the title is unique.
  await expect(page.getByText(title + ' (수정)')).toBeVisible()
})

test('activity news: the organizer posts a notice from a template, a member asks privately, the organizer answers and sees who read it', async ({ page, browser }) => {
  const organizer = await signupByApi(page, '소식 모집자')
  const auth = await tokenFor(page, organizer)
  const created = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '소식 확인용 공원 정리', category: '환경', placeId: 1, date: inDays(3), time: '10:00', capacity: 3, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true, meetingPoint: '정문 안내판 앞' } })
  const id = (await created.json()).id
  const memberPage = await browser.newPage({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 } })
  const member = await signupByApi(memberPage, '소식 참가자')
  const joined = await (await memberPage.request.post(`/api/activities/${id}/participations`, { headers: { Authorization: await tokenFor(memberPage, member) } })).json()
  await page.request.post(`/api/participations/${joined.participation.id}/approve`, { headers: { Authorization: auth } })

  await login(page, organizer)
  await page.goto('/#/manage/' + id)
  // 소식 tab = the same chat room as 활동 소식, inside 모집 관리.
  await page.getByRole('tab', { name: /소식/ }).click()
  await page.getByRole('button', { name: '집결 장소' }).click()
  await expect(page.getByLabel('공지 내용')).toHaveValue(/정문 안내판 앞에서 10:00에 만나요/)
  await page.getByRole('button', { name: '보내기' }).click()
  await expect(page.getByText('확정 1명 중 0명 읽음')).toBeVisible()

  await login(memberPage, member)
  await memberPage.goto('/#/activity/' + id)
  await expect(memberPage.getByRole('link', { name: /활동 소식.*새 공지 1/ })).toBeVisible()
  await memberPage.getByRole('link', { name: /활동 소식/ }).click()
  await expect(memberPage.getByText('최신 공지')).toBeVisible()
  await memberPage.getByRole('button', { name: '모집자에게만 보이기' }).click()
  await memberPage.getByLabel('질문 내용').fill('무릎이 조금 안 좋은데 천천히 걸어도 될까요?')
  await memberPage.getByRole('button', { name: '보내기' }).click()
  await expect(memberPage.getByText('모집자에게만').first()).toBeVisible()
  await expect(memberPage.getByText('답변을 기다리고 있어요')).toBeVisible()

  await page.reload()
  await page.getByRole('tab', { name: /소식/ }).click()
  // With an unanswered question the organizer lands on the 질문 tab; the read count is under 공지.
  await expect(page.getByRole('tab', { name: /질문/ })).toHaveAttribute('aria-selected', 'true')
  await page.getByRole('tab', { name: '공지' }).click()
  await expect(page.getByText('확정 1명 중 1명 읽음')).toBeVisible()
  await page.getByRole('tab', { name: /질문/ }).click()
  await page.getByRole('button', { name: '답변하기' }).click()
  await page.getByRole('button', { name: '네, 괜찮아요!' }).click()
  await page.getByRole('button', { name: '보내기' }).click()
  await expect(page.getByText('내 답변')).toBeVisible()

  await memberPage.goto('/#/notifications')
  await memberPage.getByText('질문에 답변이 달렸어요').click()
  await expect(memberPage).toHaveURL(new RegExp('#/news/' + id))
  await expect(memberPage.getByText('네, 괜찮아요!')).toBeVisible()
  await memberPage.close()
})

test('roll call: a member checks in with the 4-digit code, the organizer checks two others in by hand with one reason', async ({ page, browser }) => {
  const organizer = await signupByApi(page, '출석 모집자')
  const auth = await tokenFor(page, organizer)
  // The admin gives place 1 a coordinate so the location check can pass; the test browser is placed there.
  const adminLogin = await page.request.post('/api/auth/login', { data: { email: 'admin-01@demo.volink.kr', password: env.DEMO_ACCOUNT_PASSWORD } })
  expect(adminLogin.ok()).toBeTruthy()
  const admin = 'Bearer ' + (await adminLogin.json()).accessToken
  await page.request.put('/api/admin/places/1', { headers: { Authorization: admin }, data: { latitude: 37.8156, longitude: 127.0937 } })
  const created = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '출석부 확인용 공원 정리', category: '환경', placeId: 1, date: inDays(3), time: '10:00', capacity: 5, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true } })
  const id = String((await created.json()).id)
  const members: { email: string; token: string }[] = []
  for (const name of ['코드 참가자', '폰 없는 참가자', 'PC 참가자']) {
    const email = await signupByApi(page, name)
    const token = await tokenFor(page, email)
    const joined = await (await page.request.post(`/api/activities/${id}/participations`, { headers: { Authorization: token } })).json()
    await page.request.post(`/api/participations/${joined.participation.id}/approve`, { headers: { Authorization: auth } })
    members.push({ email, token })
  }
  moveActivity(id, 10)

  // Before the organizer opens attendance, the participant waits ("출석 시작 전이에요").
  const early = await browser.newContext({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 } })
  const waiting = await early.newPage()
  await login(waiting, members[0].email)
  await waiting.goto('/#/activity/' + id)
  await expect(waiting.getByRole('button', { name: '출석 시작 전이에요' })).toBeDisabled()
  await expect(waiting.getByText('모집자가 출석을 시작하면 알림으로 알려 드려요', { exact: false })).toBeVisible()

  await login(page, organizer)
  await page.goto('/#/manage/' + id + '?tab=attendance')
  await expect(page.getByText('아직 출석을 시작하지 않았어요')).toBeVisible()
  await page.getByRole('button', { name: '출석 시작' }).click()
  await expect(page.getByText('참가자 3명에게 알렸어요')).toBeVisible()
  await expect(page.getByText('출석 코드')).toBeVisible()

  // 2026-11-28: the participant on the activity screen (no push here) is told within the next look (10 s).
  await expect(waiting.getByText('출석이 시작됐어요')).toBeVisible({ timeout: 15_000 })
  await expect(waiting.getByRole('button', { name: 'QR 찍고 체크인' })).toBeEnabled()
  // The participant hears it, and the push opens the camera straight away (here: the QR sheet).
  const told = await (await page.request.get('/api/me/notifications', { headers: { Authorization: members[0].token } })).json()
  expect(told.items[0].title).toBe('출석이 시작됐어요')
  expect(told.items[0].link).toBe('#/activity/' + id + '?scan=1')
  await waiting.goto('/#/activity/' + id + '?scan=1')
  await expect(waiting.getByRole('dialog', { name: '출석 QR 찍기' })).toBeVisible()
  await early.close()
  const code = (await page.locator('.r-code').textContent())!.trim()
  expect(code).toMatch(/^\d{4}$/)

  const phone = await browser.newContext({ baseURL: 'http://127.0.0.1:5174', viewport: { width: 390, height: 844 }, geolocation: { latitude: 37.8156, longitude: 127.0937 }, permissions: ['geolocation'] })
  const memberPage = await phone.newPage()
  await login(memberPage, members[0].email)
  await memberPage.goto('/#/checkin/' + id)
  await memberPage.getByLabel('출석 코드').fill(code)
  await memberPage.getByRole('button', { name: '코드로 체크인' }).click()
  // 2026-11-28: checked in → 홈 with a toast (back does not open the 200 m step again).
  await expect(memberPage).toHaveURL(/#\/home$/)
  await expect(memberPage.getByText(/체크인했어요/)).toBeVisible()
  await phone.close()

  await page.reload()
  await expect(page.locator('.r-tag', { hasText: '코드' })).toBeVisible()
  await page.getByRole('button', { name: '여러 명 선택' }).click()
  const boxes = page.getByRole('checkbox', { name: /선택$/ })
  await expect(boxes).toHaveCount(2)
  await boxes.nth(0).click()
  await boxes.nth(1).click()
  await page.getByRole('button', { name: '2명 출석 처리' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '휴대폰 없음' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '출석 확인' }).click()
  await expect(page.getByText('모두 출석했어요')).toBeVisible()
  await expect(page.locator('.r-tag.man')).toHaveCount(2)
})

test('notification center: chips, three new applications as one card, read on open, then all read', async ({ page }) => {
  const organizer = await signupByApi(page, '알림 모집자')
  const auth = await tokenFor(page, organizer)
  const created = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '알림센터 확인용 공원 정리', category: '환경', placeId: 1, date: inDays(3), time: '10:00', capacity: 5, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true } })
  expect(created.ok()).toBeTruthy()
  const id = (await created.json()).id
  for (let i = 0; i < 3; i++) {
    const member = await tokenFor(page, await signupByApi(page, '알림 참가자' + i))
    expect((await page.request.post('/api/activities/' + id + '/participations', { headers: { Authorization: member } })).ok()).toBeTruthy()
  }
  await login(page, organizer)
  await page.goto('/#/notifications')
  const card = page.locator('.m-center-card').filter({ hasText: '새 참가 신청 3건' })
  await expect(card).toBeVisible()
  await expect(card).toContainText('알림센터 확인용 공원 정리')
  await expect(card).toContainText('NEW')
  await expect(page.getByRole('heading', { name: '오늘' })).toBeVisible()
  await expect(page.getByRole('tab', { name: /신청·참여/ })).toContainText('3')
  await page.getByRole('tab', { name: /공지·소통/ }).click()
  await expect(page.getByText('이 종류의 알림이 없어요')).toBeVisible()
  await page.getByRole('tab', { name: /전체/ }).click()
  await card.click()
  await expect(page).toHaveURL(new RegExp('#/manage/' + id))
  await page.goto('/#/notifications')
  await expect(page.locator('.m-center-card').filter({ hasText: '새 참가 신청 3건' })).not.toContainText('NEW')
  await expect(page.getByRole('button', { name: '모두 읽음' })).toBeDisabled()
})

test('after signup: notifications, then night choice; settings: all off, own quiet hours', async ({ page }) => {
  const email = await signupByApi(page, '밤 알림')
  await login(page, email)
  await page.goto('/#/welcome')
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await page.getByRole('button', { name: '알림 받기' }).click()
  await expect(page.getByRole('heading', { name: /밤에도 알림을/ })).toBeVisible()
  await page.getByRole('button', { name: '밤에도 받을게요' }).click()
  // Last step (V29): how to keep 1365 activities; 직접 남기기 goes home.
  await expect(page.getByRole('heading', { name: '1365를 연결할까요?' })).toBeVisible()
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await expect(page).toHaveURL(/#\/home$/)
  await page.goto('/#/my?view=notice-settings')
  const quiet = page.getByRole('switch', { name: /방해 금지/ })
  await expect(quiet).not.toBeChecked()
  await quiet.check({ force: true })
  await expect(page.getByText('오후 10시 ~ 오전 8시에는 알림을 보내지 않아요')).toBeVisible()
  await page.getByRole('button', { name: /시작/ }).click()
  await page.getByRole('option', { name: '오후 11시' }).click()
  await page.getByRole('button', { name: /로 정하기/ }).click()
  await expect(page.getByText('오후 11시 ~ 오전 8시에는 알림을 보내지 않아요')).toBeVisible()
  await page.getByRole('switch', { name: /휴대폰 알림 받기/ }).uncheck({ force: true })
  await expect(page.getByRole('switch', { name: /신청·참여/ })).toBeDisabled()
  await page.reload()
  await expect(page.getByRole('switch', { name: /휴대폰 알림 받기/ })).not.toBeChecked()
  await expect(page.getByText('오후 11시 ~ 오전 8시에는 알림을 보내지 않아요')).toBeVisible()
})

test('find: detail filter with categories, status, source and dates; applied chips; list and map share it', async ({ page }) => {
  const host = await signupByApi(page, '필터 모집자')
  const auth = await tokenFor(page, host)
  const make = async (title: string, category: string) => {
    const response = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title, category, placeId: 1, date: inDays(4), time: '10:00', capacity: 4, durationMinutes: 60, description: '상세 필터로 찾을 수 있는지 확인하는 활동이에요.', safetyConfirmed: true } })
    expect(response.ok()).toBeTruthy()
  }
  const stamp = Date.now() % 100000
  await make(`필터 환경 ${stamp}`, '환경')
  await make(`필터 교육 ${stamp}`, '교육')
  await make(`필터 문화 ${stamp}`, '문화·예술')
  await login(page, host)
  await page.goto('/#/find')
  await page.getByRole('searchbox', { name: '검색어' }).fill(`필터 `)
  await page.getByRole('searchbox', { name: '검색어' }).press('Enter')

  await page.getByRole('button', { name: /^상세 필터/ }).click()
  const sheet = page.getByRole('dialog', { name: '상세 필터' })
  await sheet.getByRole('button', { name: '환경' }).click()
  await sheet.getByRole('button', { name: '교육' }).click()
  await expect(sheet.getByRole('region', { name: /활동 카테고리/ }).getByRole('button', { name: '전체', exact: true })).toHaveAttribute('aria-pressed', 'false')
  await sheet.getByRole('radio', { name: 'Volink' }).click()
  // Volink only: the server counts exactly.
  await expect(sheet.getByRole('button', { name: /개 활동 보기$/ })).toBeVisible()
  // Dates come from our calendar sheet; the end cannot be picked before the start.
  await sheet.getByRole('button', { name: '날짜 직접 선택' }).click()
  await pickDay(page, /^시작일/, inDays(1))
  await pickDay(page, /^종료일/, inDays(6))
  await sheet.getByRole('button', { name: /활동 보기$/ }).click()

  await expect(page.getByText(`필터 환경 ${stamp}`)).toBeVisible()
  await expect(page.getByText(`필터 교육 ${stamp}`)).toBeVisible()
  await expect(page.getByText(`필터 문화 ${stamp}`)).toHaveCount(0)
  const applied = page.getByRole('group', { name: '적용된 조건' })
  await expect(applied.getByRole('button', { name: '환경 조건 지우기' })).toBeVisible()
  await expect(page.getByRole('button', { name: /상세 필터 \(\d+개 적용 중\)/ })).toBeVisible()

  // Same filters on the map; back to the list unchanged.
  await page.getByRole('tab', { name: '지도' }).click()
  // The shared dev database may keep the same activities from earlier runs: same filters, at least these two.
  await expect(page.locator('.m-map-legend')).toContainText(/동네 활동 \d+개/)
  await page.getByRole('tab', { name: '목록' }).click()
  await expect(page.getByText(`필터 환경 ${stamp}`)).toBeVisible()

  // One chip off: only that condition goes.
  await applied.getByRole('button', { name: '환경 조건 지우기' }).click()
  await expect(page.getByText(`필터 환경 ${stamp}`)).toHaveCount(0)
  await expect(page.getByText(`필터 교육 ${stamp}`)).toBeVisible()

  // Closing without applying keeps the applied filters; 초기화 only changes the draft.
  await page.getByRole('button', { name: /^상세 필터/ }).click()
  await sheet.getByRole('button', { name: '초기화' }).click()
  await sheet.getByRole('button', { name: '닫기' }).click()
  await expect(page.getByText(`필터 교육 ${stamp}`)).toBeVisible()
  await expect(applied.getByRole('button', { name: '교육 조건 지우기' })).toBeVisible()

  // Nothing found.
  await page.getByRole('button', { name: /^상세 필터/ }).click()
  await sheet.getByRole('button', { name: '교육' }).click()
  await sheet.getByRole('button', { name: '기타' }).click()
  await sheet.getByRole('button', { name: /활동 보기$/ }).click()
  await expect(page.getByText('조건에 맞는 활동이 없어요')).toBeVisible()
})

test('my → gear: settings, linked account, withdrawal blocked while hosting with applicants, then done', async ({ page }) => {
  const email = await signupByApi(page, '설정 회원')
  const auth = await tokenFor(page, email)
  const hosted = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '탈퇴 전 취소할 활동', category: '환경', placeId: 1, date: inDays(5), time: '10:00', capacity: 3, durationMinutes: 60, description: '탈퇴 전에 먼저 취소해야 하는 활동이에요.', safetyConfirmed: true } })
  const activityId = (await hosted.json()).id
  const guest = await signupByApi(page, '신청한 이웃')
  await page.request.post(`/api/activities/${activityId}/participations`, { headers: { Authorization: await tokenFor(page, guest) }, data: {} })

  await login(page, email)
  await page.goto('/#/my')
  await expect(page.getByText(email)).toBeVisible()
  await page.getByRole('link', { name: '설정' }).click()
  await expect(page.getByRole('heading', { name: '설정', exact: true })).toBeVisible()
  await page.getByRole('switch', { name: /글자 크게 보기/ }).click()
  await expect(page.locator('html')).toHaveClass(/m-big/)
  await page.getByRole('switch', { name: /글자 크게 보기/ }).click()
  await page.getByRole('link', { name: /연결된 로그인 계정/ }).click()
  await expect(page.getByLabel('로그인 계정').getByText(email)).toBeVisible()
  await page.getByRole('button', { name: '회원 탈퇴' }).click()
  await expect(page.getByText('신청자가 있는 모집 활동이 있어요')).toBeVisible()
  await page.getByText('위 내용을 확인했고 탈퇴할게요.').click()
  await expect(page.getByRole('button', { name: '탈퇴하기' })).toBeDisabled()

  await page.request.post(`/api/activities/${activityId}/cancel`, { headers: { Authorization: auth }, data: { reasonCode: 'PERSONAL', message: '탈퇴하려고 취소합니다.' } })
  await page.getByRole('button', { name: '돌아가기' }).click()
  await page.getByRole('button', { name: '회원 탈퇴' }).click()
  await expect(page.getByText('신청자가 있는 모집 활동이 있어요')).toHaveCount(0)
  await page.getByText('위 내용을 확인했고 탈퇴할게요.').click()
  await page.getByRole('button', { name: '탈퇴하기' }).click()
  await expect(page).toHaveURL(/#\/login$/)
  const again = await page.request.post('/api/auth/login', { data: { email, password } })
  expect(again.status()).toBe(401)
})

test('1365: a marked activity → went → review; the lab reads a pasted 1365 list', async ({ page }) => {
  const member = await signupByApi(page, '1365 참가자')
  const auth = await tokenFor(page, member)
  const yesterday = inDays(-1)
  const created = await page.request.post('/api/me/external', { headers: { Authorization: auth }, data: { programNo: 'P123456', title: '노인복지관 배식 지원', organization: '양주시자원봉사센터', place: '양주시 옥정동', date: yesterday, startTime: '11:00', endTime: '13:00' } })
  expect(created.status()).toBe(201)
  const id = (await created.json()).id
  await login(page, member)

  // 내 활동 → the 1365 row asks "다녀왔어요?"; the record screen marks it.
  await page.goto('/#/mine')
  await expect(page.getByRole('link', { name: /노인복지관 배식 지원.*다녀왔어요\?/ })).toBeVisible()
  await page.goto('/#/record/' + id)
  await page.getByRole('button', { name: '다녀왔어요', exact: true }).click()
  await expect(page.getByText('다녀왔다고 남겼어요')).toBeVisible()

  // Review about it: the 1365 record is picked, the post says 본인 기록 (never 참여 확인).
  await page.request.put('/api/community/me', { headers: { Authorization: auth }, data: { nickname: '배식' + Math.floor(Math.random() * 9000 + 1000), agree: true } })
  await page.getByRole('link', { name: /사진과 함께 후기 쓰기/ }).click()
  await expect(page.getByRole('button', { name: /노인복지관 배식 지원/ })).toHaveAttribute('aria-pressed', 'true')
  await page.locator('input[name=title]').fill('배식 봉사 다녀왔어요')
  await page.locator('textarea[name=body]').fill('어르신들이 반겨 주셔서 좋았어요.')
  await page.getByRole('button', { name: '게시글 등록하기' }).click()
  await expect(page.getByText('함께한 1365 봉사')).toBeVisible()
  await expect(page.getByText('Volink가 확인한 기록은 아니에요')).toBeVisible()

  // Lab (off by default): on in 설정 › 실험실; without the app the 1365 list text can be pasted.
  await page.goto('/#/settings')
  await page.getByRole('switch', { name: /1365 연결/ }).click()
  await page.getByRole('link', { name: /1365 신청 내역 가져오기/ }).click()
  await labCard(page, /^신청 현황/)
  await page.getByPlaceholder(/1365 신청 현황/).fill(`나의 봉사 신청 현황\n하천 정화 활동\n${inDays(5).replaceAll('-', '.')} 09:00~11:00 승인완료\n도서관 정리 도우미 ${inDays(-3).replaceAll('-', '.')} 10:00~12:00 활동완료`)
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await expect(page.getByRole('heading', { name: '신청 내역 2개를 찾았어요' })).toBeVisible()
  await expect(page.getByText(/하천 정화 활동/)).toBeVisible()
  await page.getByRole('button', { name: '2개 내 활동에 넣기' }).click()
  await expect(page).toHaveURL(/#\/mine/)
  await expect(page.getByRole('link', { name: /하천 정화 활동/ })).toBeVisible()

  // The 1365 봉사참여 실적 page: total time, count and time per field (the name on that page is not kept).
  await page.goto('/#/lab1365')
  await labCard(page, /^신청 현황/)
  await page.getByPlaceholder(/1365 신청 현황/).fill('봉사참여 실적\n실적확인서 발행 내역\n시간인증형\n활동인증형\n홍길동 님의 시간인증형 봉사시간\n총 57시간 30분\n시간인증형 자원봉사 참여\n총 14건\n분야별 봉사시간 조회\n봉사분야\t봉사시간\n기타\t57시간 30분')
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await expect(page.getByRole('heading', { name: '1365 봉사 실적을 찾았어요' })).toBeVisible()
  await expect(page.getByText('봉사 실적 총 57시간 30분 · 14건')).toBeVisible()
  await expect(page.getByText('기타 57시간 30분')).toBeVisible()
  await page.getByRole('button', { name: '실적 가져오기' }).click()
  // 2026-11-28: 실적 → 마이 (함께한 시간 counts up by what came in); 함께한 시간 = 1365 + Volink and the refresh row on 마이.
  await expect(page).toHaveURL(/#\/my$/)
  const total = page.getByRole('region', { name: '함께한 시간' })
  await expect(total).toContainText('1365 57시간 30분 + Volink')
  await expect(total).not.toContainText('홍길동')
  await expect(page.getByRole('button', { name: /1365 연결됨.*갱신하기/ })).toBeVisible()
  await page.goto('/#/records')
  await page.getByRole('radio', { name: /^Volink/ }).click()
  await expect(page.getByRole('link', { name: /하천 정화 활동/ })).toHaveCount(0)
  await page.getByRole('radio', { name: /^1365/ }).click()
  await expect(page.getByRole('link', { name: /도서관 정리 도우미/ })).toBeVisible()
})

test('활동 기록 ＋: 1365에서 가져오기 / 실적확인서 올리기 menu opens and closes; an empty list offers both', async ({ page }) => {
  const member = await signupByApi(page, '기록 추가')
  await login(page, member)
  await page.goto('/#/records')
  await expect(page.getByText('아직 활동 기록이 없어요')).toBeVisible()
  await expect(page.getByRole('button', { name: '실적확인서 올리기', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '봉사 찾아보기' })).toBeVisible()
  // No ＋ while the list is empty: the three in the middle are enough. One record later, ＋ shows.
  await expect(page.getByRole('button', { name: '기록 추가' })).toHaveCount(0)
  await page.getByRole('button', { name: '실적확인서 올리기', exact: true }).click()
  await expect(page.getByRole('dialog')).toContainText(/PDF/)
  await page.getByRole('dialog').getByRole('button', { name: '닫기' }).click()
  const made = await page.request.post('/api/me/external', { headers: { Authorization: await tokenFor(page, member) }, data: { title: '어린이 독서 지도', date: '2025-08-14' } })
  expect(made.ok()).toBeTruthy()
  const auth = await tokenFor(page, member)
  expect((await page.request.put('/api/me/external/' + (await made.json()).id + '/certificate', { headers: { Authorization: auth }, data: { title: '어린이 독서 지도', date: '2025-08-14', minutes: 240 } })).ok()).toBeTruthy()
  await page.reload()
  await expect(page.getByRole('link', { name: /어린이 독서 지도/ })).toBeVisible()
  const plus = page.getByRole('button', { name: '기록 추가' })
  await plus.click()
  const menu = page.getByRole('menu')
  await expect(menu.getByRole('menuitem', { name: /1365에서 가져오기/ })).toBeVisible()
  await expect(plus).toHaveAttribute('aria-expanded', 'true')
  // Escape closes it after the fade.
  await page.keyboard.press('Escape')
  await expect(menu).toHaveCount(0)
  await plus.click()
  await page.getByRole('menuitem', { name: /실적확인서 올리기/ }).click()
  await expect(page.getByRole('menu')).toHaveCount(0)
  await expect(page.getByRole('dialog')).toContainText(/PDF/)
})

test('1365 connect: an empty 완료 기록 offers it, a consent sheet first, then the 3-step guide; 마이 shows Volink + 1365', async ({ page }) => {
  const member = await signupByApi(page, '연결 확인')
  await login(page, member)
  await page.goto('/#/records')
  await expect(page.getByText('아직 활동 기록이 없어요')).toBeVisible()
  // 2026-11-07: 활동 기록 [1365 가져오기] → 1365에서 가져오기 only (확인서 PDF·사진 in week 7): the consent sheet right away.
  await page.getByRole('button', { name: '1365 가져오기', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '연결 전에 확인해 주세요' })).toBeVisible()
  await page.getByRole('dialog', { name: '연결 전에 확인해 주세요' }).getByRole('button', { name: '다음에 할게요' }).click()
  // 참여 예정 [가져오기] → 1365에서 가져오기 / 1365 활동 찾기 → consent → that 1365 page (on the web: the paste box).
  await page.goto('/#/mine')
  await page.getByRole('tab', { name: '일정' }).click()
  // 2026-11-08: every 1365 가져오기 = consent → 실적 first, then 신청 현황 (on the web: the 실적 paste box).
  await page.getByRole('button', { name: '1365 가져오기', exact: true }).click()
  const sheet = page.getByRole('dialog', { name: '연결 전에 확인해 주세요' })
  await expect(sheet).toContainText('봉사참여 실적·신청 현황을 함께 가져와요')
  await expect(sheet).toContainText('비밀번호는 Volink로 오지 않아요')
  await sheet.getByRole('button', { name: '동의하고 계속하기' }).click()
  await expect(page).toHaveURL(/#\/lab1365$/)
  await expect(page.getByText(/봉사참여 실적 화면 글자를 붙여 넣기/)).toBeVisible()
  // Before any 1365 total, 마이 offers the connection; after one, the total adds both.
  await page.goto('/#/my')
  await expect(page.getByRole('button', { name: /1365 연결하기/ })).toBeVisible()
  await expect(page.getByRole('region', { name: '함께한 시간' })).toContainText('연결 전')
  await page.request.put('/api/me/external/summary', { headers: { Authorization: await tokenFor(page, member) }, data: { totalMinutes: 3450, count: 14, fields: [{ name: '기타', minutes: 3450 }] } })
  await page.reload()
  const total = page.getByRole('region', { name: '함께한 시간' })
  await expect(total).toContainText('57시간 30분')
  await expect(total).toContainText('1365 57시간 30분 + Volink 0시간')
  await expect(total).toContainText('1365 공식 실적')
  await expect(page.getByRole('button', { name: /1365 연결됨/ })).toBeVisible()
})

test('1365 가져오기: chosen after signup; a past 1365 activity waits, a larger 1365 count marks it 실적 반영됨(추정); 마이 adds both', async ({ page }) => {
  const member = await signupByApi(page, '가져오기')
  await login(page, member)
  await page.goto('/#/welcome')
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await page.getByRole('button', { name: '나중에 할게요' }).click()
  await page.getByRole('button', { name: '1365 연결하기' }).click()
  await page.getByRole('button', { name: '동의하고 계속하기' }).click()
  await expect(page).toHaveURL(/#\/lab1365/)
  // Straight to the 실적 page (on the web: its paste box), no '무엇을 가져올까요?' step.
  await expect(page.getByText('앱이 아니면: 1365 봉사참여 실적 화면 글자를 붙여 넣기')).toBeVisible()
  const auth = await tokenFor(page, member)
  await page.request.put('/api/me/external/summary', { headers: { Authorization: auth }, data: { totalMinutes: 3450, count: 14 } })
  const created = await page.request.post('/api/me/external', { headers: { Authorization: auth }, data: { title: '노인복지관 배식 지원', date: inDays(-4), startTime: '11:00', endTime: '13:00' } })
  const id = (await created.json()).id
  await page.goto('/#/mine')
  await expect(page.getByRole('link', { name: /노인복지관 배식 지원.*실적 확인 대기/ })).toBeVisible()
  await page.goto('/#/record/' + id)
  await expect(page.getByText('실적 확인 대기').first()).toBeVisible()
  await page.getByRole('button', { name: '실적 새로고침' }).click()
  await page.getByRole('dialog', { name: '연결 전에 확인해 주세요' }).getByRole('button', { name: '동의하고 계속하기' }).click()
  await expect(page).toHaveURL(/#\/lab1365/)
  await labCard(page, /^신청 현황/)
  await page.getByPlaceholder(/1365 신청 현황/).fill('봉사참여 실적\n시간인증형\n총 59시간 30분\n총 15건')
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await page.getByRole('button', { name: '실적 가져오기' }).click()
  await expect(page.getByText('실적이 늘었어요 14→15건')).toBeVisible()
  await page.goto('/#/record/' + id)
  await expect(page.getByText('1365 실적 건수가 늘어서')).toBeVisible()
  await page.goto('/#/my')
  await expect(page.getByRole('region', { name: '함께한 시간' })).toContainText('1365 59시간 30분 + Volink 0시간')
  await page.goto('/#/settings')
  await expect(page.getByRole('button', { name: /1365 기록 방식.*가져오기/ })).toBeVisible()
})

test('실적확인서 photo: misread labels (활통·내욕·8획) and a header-row table still give 활동명·날짜·시간', async ({ page }) => {
  await page.goto('/#/login')
  const got = await page.evaluate(async () => {
    const { readProof } = await import('/src/app/proof.tsx' as string)
    const total = readProof('자원봉사활동 확인서\n활통기간 2025.03.01 ~ 2025,10.31\n활동시갑 총 46시간 30분\n촬통횟수 총 8획\n황통내욕 양주 하천 환경정화 의 7건\n2026년 11월 12일')
    const w = (s: string, x: number) => ({ text: s, x0: x - 20, x1: x + 20 })
    const lines = ['봉사활동 실적확인서', '번호 활동입자 붕사기관 활동내용 인정시간', '1 2025.08.14 양주시자원봉사센터 어린이 독서 지도 4시간', '위와 같이 확인합니다.']
    const words = [undefined, [w('번호', 244), w('활동입자', 400), w('붕', 646), w('사', 671), w('기', 693), w('관', 717), w('활동내용', 990), w('인정시간', 1240)],
      [w('1', 243), w('2025.08.14', 386), w('양주시자원봉사센터', 700), w('어린이', 946), w('독서', 1000), w('지도', 1063), w('4시간', 1250)], undefined]
    const one = readProof(lines.join('\n'), lines, words)
    // 2026-11-12 sample forms: a label read letter by letter, the value a line apart, (4)시간, a second day without its year, ?월 for 7월.
    const school = readProof('봉사활동 확인서\n2025년 ?월 12일 ~ 2025년 ?월 12일\n봉사활동 일자 (1)회(4)시간\n봉 사 활 동 내 용 어르신 말벗 및 점심 배식 보조\n위와 같이 봉사활동을 하였음을 증명합니다.\n2025년 7월 14일')
    const personal = readProof('개인 봉사활동 확인서\n활동일시 기 간: 2025년 9월 10일 ~ 9월 10일 1회\n총 활동 시간: 총 5시간\n활동내용\n장애인 시설 식사 보조 및 청소\n위와 같이 확인합니다.\n2025년 9월 12일')
    return { total: [total.kind, total.title, total.from, total.to, total.minutes, total.count], one: [one.kind, one.title, one.to, one.minutes],
      school: [school.title, school.to, school.minutes], personal: [personal.title, personal.to, personal.minutes] }
  })
  expect(got.total).toEqual(['total', '양주 하천 환경정화 외 7건', '2025-03-01', '2025-10-31', 46 * 60 + 30, 8])
  expect(got.one).toEqual(['one', '어린이 독서 지도', '2025-08-14', 240])
  expect(got.school).toEqual(['어르신 말벗 및 점심 배식 보조', '2025-07-12', 240])
  expect(got.personal).toEqual(['장애인 시설 식사 보조 및 청소', '2025-09-10', 300])
})

test('경고 시트: an accepted report shows one sheet on the next screen; 확인 needs the tick; 자세히 보기 shows the post; 마이 says 경고 1회', async ({ page }) => {
  const writer = await signupByApi(page, '경고 받는 회원')
  const reporter = await signupByApi(page, '신고한 회원')
  const w = await tokenFor(page, writer), r = await tokenFor(page, reporter)
  for (const [t, nick] of [[w, '경고확인' + Math.floor(Math.random() * 9000)], [r, '신고확인' + Math.floor(Math.random() * 9000)]]) await page.request.put('/api/community/me', { headers: { Authorization: t }, data: { nickname: nick, agree: true } })
  const post = await (await page.request.post('/api/community/posts', { headers: { Authorization: w }, data: { category: 'FREE', title: '경고 시트 확인용 글', body: '봉사 끝나고 다 같이 모여서 이야기해요.' } })).json()
  expect((await page.request.post('/api/reports', { headers: { Authorization: r }, data: { targetType: 'POST', targetId: post.id, reason: 'SPAM' } })).ok()).toBeTruthy()
  const admin = 'Bearer ' + (await (await page.request.post('/api/auth/login', { data: { email: 'admin-01@demo.volink.kr', password: env.DEMO_ACCOUNT_PASSWORD } })).json()).accessToken
  const list = await (await page.request.get('/api/admin/reports', { headers: { Authorization: admin } })).json() as { id: number; targetId: number; targetType: string }[]
  const report = list.find(x => x.targetType === 'POST' && x.targetId === post.id)!
  expect((await page.request.post(`/api/admin/reports/${report.id}/decision`, { headers: { Authorization: admin }, data: { decision: 'ACCEPT', hide: true, reason: '봉사와 관계없는 글이라 숨깁니다.' } })).ok()).toBeTruthy()

  await login(page, writer)
  const sheet = page.getByRole('alertdialog', { name: '경고를 받았어요' })
  await expect(sheet).toBeVisible()
  await expect(sheet).toContainText('신고가 누적되면 커뮤니티 이용이 제한돼요')
  const ok = sheet.getByRole('button', { name: '확인', exact: true })
  await expect(ok).toBeDisabled()
  // Tapping outside or Escape does not close it.
  await page.keyboard.press('Escape')
  await expect(sheet).toBeVisible()
  await sheet.getByRole('button', { name: '자세히 보기' }).click()
  await expect(sheet).toContainText('경고 시트 확인용 글')
  await expect(sheet).toContainText('한 번 더 인정되면 24시간 동안 글을 쓸 수 없어요')
  await sheet.getByText('확인했어요').click()
  await ok.click()
  await expect(sheet).toHaveCount(0)
  await page.reload()
  await page.goto('/#/my')
  await expect(page.getByRole('link', { name: /내 이용 상태.*경고 1회/ })).toBeVisible()
  await expect(page.getByRole('alertdialog')).toHaveCount(0)
})

test('1365 step guide: the words on the page tell which step the person is on (① 로그인 … ④ 이 화면 가져오기)', async ({ page }) => {
  await page.goto('/#/login')
  const steps = await page.evaluate(async () => {
    const { labStep } = await import('/src/app/lab.tsx' as string)
    const sum = '로그아웃 봉사참여 실적 홍길동 님 총 57시간 30분 총 14건', app = '로그아웃 나의 봉사 신청 현황 하천 정화 2026.11.12 승인완료'
    return [
      labStep('1365 로그인 아이디 비밀번호', true), labStep('봉사찾기 로그인 회원가입', false), labStep('홈 로그아웃 봉사찾기 공지사항', false),
      labStep('로그아웃 나의 봉사 봉사참여 실적 신청 현황 실적확인서', false), labStep(sum, false), labStep(app, false),
      // 2026-11-06 device: the 실적 page wins over a (hidden) login form; one page per visit, the other page points back.
      labStep(sum, true, false, false, '', false, 'S'), labStep(sum, false, false, false, '', false, 'A'), labStep(app, false, false, false, '', false, 'S'),
      // '로그아웃' only in the closed ☰ menu (textContent), or the login page was just left.
      labStep('1365 자원봉사포털 검색어를 입력하세요 청소년 성인', false, false, false, '메뉴 홍길동님 로그아웃 나의 봉사'), labStep('1365 자원봉사포털 검색어', false, false, false, '', true),
      // 2026-11-12 device: the 활동인증형 tab (0건) with a login form 1365 keeps on the page, logged in → not ① 로그인.
      labStep('나의 봉사 봉사참여 실적 시간인증형 활동인증형 활동인증형 자원봉사 실적 활동건수 총 0건 조회된 내용이 없습니다', true, true, false, '메뉴 홍길동님 로그아웃 나의 봉사'),
      // Logged out on the same page (no 로그아웃 anywhere): still ①.
      labStep('나의 봉사 봉사참여 실적 활동인증형 로그인', true, false, false, '로그인 회원가입'),
    ].map(x => x.step + x.kind)
  })
  expect(steps).toEqual(['1-', '1-', '2-', '2-', '4S', '4A', '4S', '3-', '3-', '2-', '2-', '2-', '1-'])
})

test('1365 신청 현황 as the page shows it: titles are not 봉사기간, 모집기간 is skipped, a period asks for the day, no time = 시간 미정', async ({ page }) => {
  const member = await signupByApi(page, '기간 확인')
  await login(page, member)
  const dot = (n: number) => inDays(n).replaceAll('-', '.')
  await page.goto('/#/settings')
  await page.getByRole('switch', { name: /1365 연결/ }).click()
  await page.goto('/#/lab1365')
  await labCard(page, /^신청 현황/)
  await page.getByPlaceholder(/1365 신청 현황/).fill(`나의 봉사 신청 현황\n어르신 말벗 봉사\n봉사기간 ${dot(3)} ~ ${dot(20)}\n모집기간 ${dot(-5)} ~ ${dot(2)}\n승인완료\n하천 정화 활동\n봉사기간 ${dot(6)} ~ ${dot(6)}\n신청완료`)
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await expect(page.getByRole('heading', { name: '신청 내역 2개를 찾았어요' })).toBeVisible()
  await expect(page.getByText('봉사기간', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '참여하는 날을 골라 주세요 (1개)' })).toBeDisabled()
  await pickDay(page, /어르신 말벗 봉사 · 참여하는 날/, inDays(10))
  await page.getByRole('button', { name: '2개 내 활동에 넣기' }).click()
  await expect(page).toHaveURL(/#\/mine/)
  // 일정 달력 (2026-11-08): the picked day lists it (no time on 1365 = 시간 미정).
  const day10 = inDays(10)
  if (day10.slice(0, 7) !== inDays(6).slice(0, 7)) await page.getByRole('button', { name: '다음 달' }).click()
  await page.getByRole('button', { name: new RegExp('^' + Number(day10.slice(5, 7)) + '월 ' + Number(day10.slice(8, 10)) + '일') }).click()
  await expect(page.getByRole('link', { name: /어르신 말벗 봉사.*시간 미정/ })).toBeVisible()
})

test('a bottom sheet closes when dragged down like ✕, and springs back on a short drag', async ({ page }) => {
  const member = await signupByApi(page, '쓸어내리기')
  await login(page, member)
  await page.goto('/#/settings')
  const cdp = await page.context().newCDPSession(page)
  const drag = async (from: number, to: number) => {
    const box = (await page.locator('.m-sheet-head').boundingBox())!
    const x = box.x + box.width / 2, y = box.y + box.height / 2
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y: y + from }] })
    for (let i = 1; i <= 8; i++) await cdp.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x, y: y + from + (to - from) * i / 8 }] })
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
  }
  await page.getByRole('button', { name: '로그아웃' }).click()
  const sheet = page.getByRole('dialog', { name: '로그아웃할까요?' })
  await expect(sheet).toBeVisible()
  await drag(0, 40)
  await page.waitForTimeout(400)
  await expect(sheet).toBeVisible()
  await drag(0, 260)
  await expect(sheet).toHaveCount(0)
  await expect(page).toHaveURL(/#\/settings/)
})

test('글쓰기 •••: 임시 저장, 미리보기, 처음부터 다시 쓰기, 이용 규칙', async ({ page }) => {
  const member = await signupByApi(page, '메뉴 확인')
  const auth = await tokenFor(page, member)
  await page.request.put('/api/community/me', { headers: { Authorization: auth }, data: { nickname: '메뉴' + Math.floor(Math.random() * 9000 + 1000), agree: true } })
  await login(page, member)
  await page.goto('/#/write')
  await expect(page.getByRole('button', { name: '등록', exact: true })).toHaveCount(0)
  await page.locator('input[name=title]').fill('같이 하실 분 구해요')
  await page.locator('textarea[name=body]').fill('주말에 하천 정화 같이 해요.')
  await page.getByRole('button', { name: '글쓰기 메뉴' }).click()
  await page.getByRole('dialog', { name: '글쓰기 메뉴' }).getByRole('button', { name: /^임시 저장/ }).click()
  await expect(page.getByText('임시 저장했어요')).toBeVisible()
  await page.getByRole('button', { name: '글쓰기 메뉴' }).click()
  await page.getByRole('button', { name: /미리보기/ }).click()
  const preview = page.getByRole('dialog', { name: '미리보기' })
  await expect(preview.getByRole('heading', { name: '같이 하실 분 구해요' })).toBeVisible()
  await expect(preview.getByRole('button', { name: '이대로 올리기' })).toBeEnabled()
  await preview.getByRole('button', { name: '닫기' }).click()
  await page.reload()
  await expect(page.locator('input[name=title]')).toHaveValue('같이 하실 분 구해요')
  await page.getByRole('button', { name: '글쓰기 메뉴' }).click()
  await page.getByRole('button', { name: /커뮤니티 이용 규칙/ }).click()
  await expect(page.getByText('연락처는 올릴 수 없어요.')).toBeVisible()
  await page.getByRole('dialog', { name: '커뮤니티 이용 규칙' }).getByRole('button', { name: '닫기' }).click()
  await page.getByRole('button', { name: '글쓰기 메뉴' }).click()
  await page.getByRole('button', { name: /처음부터 다시 쓰기/ }).click()
  await page.getByRole('button', { name: '비우기' }).click()
  await expect(page.locator('input[name=title]')).toHaveValue('')
})

test('search: a 1365 result opens that program, not the 찾기 list', async ({ page }) => {
  const member = await signupByApi(page, '검색 상세')
  await login(page, member)
  await page.route('**/api/volunteer-programs**', route => route.fulfill({ json: { enabled: true, items: [{ programNo: 'S-1', title: '유기견 보호소 산책 도우미', organization: '인천 보호소', place: '인천광역시 연수구', field: '동물', periodStart: inDays(2), periodEnd: inDays(20), beginTime: '10:00', endTime: '12:00', weekdays: null, recruitStatus: '모집중', recruitEnd: null, capacity: 5, youthOk: true, latitude: null, longitude: null, distanceKm: null, link: 'https://www.1365.go.kr', category: '동물', categoryBasis: 'OFFICIAL' }] } }))
  await page.goto('/#/search?q=' + encodeURIComponent('유기견'))
  await page.getByRole('tab', { name: '봉사활동' }).click()
  await page.getByRole('button', { name: /유기견 보호소 산책 도우미/ }).click()
  const sheet = page.getByRole('dialog', { name: '1365 활동' })
  await expect(sheet.getByRole('heading', { name: '유기견 보호소 산책 도우미' })).toBeVisible()
  await expect(sheet.getByRole('link', { name: /1365에서 신청하기/ })).toBeVisible()
  await expect(page).toHaveURL(/#\/search/)
  await page.unroute('**/api/volunteer-programs**')
})

test('1365 after a first connection: 실적 goes to 1365 (consent) only; 신청 offers 1365 or finding a 1365 activity (no typed names)', async ({ page }) => {
  const member = await signupByApi(page, '직접 추가')
  await login(page, member)
  const auth = await tokenFor(page, member)
  await page.request.put('/api/me/external/summary', { headers: { Authorization: auth }, data: { totalMinutes: 3450, count: 14 } })
  await page.goto('/#/lab1365')
  await page.getByRole('button', { name: /^봉사참여 실적/ }).click()
  await expect(page.getByRole('dialog', { name: '연결 전에 확인해 주세요' })).toBeVisible()
  await expect(page.getByText(/실적확인서로 넣기/)).toHaveCount(0)
  await page.getByRole('dialog', { name: '연결 전에 확인해 주세요' }).getByRole('button', { name: '다음에 할게요' }).click()
  await page.getByRole('button', { name: /^신청 현황/ }).click()
  const ways = page.getByRole('dialog', { name: '신청 현황' })
  await expect(ways.getByRole('button', { name: /^1365에서 가져오기/ })).toBeVisible()
  await ways.getByRole('button', { name: /^1365 활동 찾아서 넣기/ }).click()
  await expect(page.getByRole('dialog', { name: '1365 활동 찾아서 넣기' })).toBeVisible()
  await expect(page.getByText(/이름·날짜 직접 적기/)).toHaveCount(0)
})

test('1365 실적 list (V32): every row with its hours and kind goes to 완료 기록; a waiting 신청 of the same name and day becomes 실적 반영됨', async ({ page }) => {
  const member = await signupByApi(page, '실적 목록')
  await login(page, member)
  const auth = await tokenFor(page, member)
  const past = inDays(-3)
  await page.request.post('/api/me/external', { headers: { Authorization: auth }, data: { title: '하천 쓰레기 줍기 플로깅', date: past, startTime: '10:00', endTime: '12:00' } })
  const d = (s: string) => s.replaceAll('-', '.')
  const text = `봉사참여 실적\n실적확인서 발행 내역\n시간인증형\n활동인증형\n홍길동 님의 시간인증형 봉사시간\n총 10시간 0분\n시간인증형 자원봉사 참여\n총 3건\n시간인증형 자원봉사 실적 3건 (10시간 0분)\n※ 기간 선택 후 검색 하시기 바랍니다.\n[전체 3건, 현재페이지 1/1]\n현재 페이지 모두선택\n` +
    `시간인증\n[적십자사] 헌혈실적연계\n봉사일자\n2023.12.14\n봉사시간\n05:01~05:02 (4시간 0분)\n인증기관\nVMS\n모집기관\n대한적십자사혈액관리본부\n중복여부\n해당없음\n` +
    `시간인증 [적십자사] 헌혈실적연계\n봉사일자 2023.11.30 봉사시간 05:01~05:02 (4시간 0분) 인증기관 VMS\n모집기관 대한적십자사혈액관리본부 중복여부 해당없음\n` +
    `시간인증\n하천 쓰레기 줍기 플로깅\n봉사일자 ${d(past)}\n봉사시간 10:00~12:00 (2시간 0분)\n모집기관 양주시자원봉사센터`
  await page.goto('/#/lab1365')
  await labCard(page, /^봉사참여 실적/)
  await page.getByPlaceholder(/1365 신청 현황/).fill(text)
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await expect(page.getByRole('heading', { name: '1365 실적 3건을 찾았어요' })).toBeVisible()
  await expect(page.getByText('10시간 · 3건')).toBeVisible()
  await expect(page.getByText(/2023\.12\.14 · 4시간/)).toBeVisible()
  await expect(page.getByText(/참여 예정과 같아 실적 반영됨으로 바꿔요/)).toBeVisible()
  await page.getByRole('button', { name: '3건 완료 기록에 넣기' }).click()
  await expect(page).toHaveURL(/#\/my$/)
  await page.goto('/#/records')
  await expect(page.getByRole('link', { name: /헌혈실적연계.*2023\.12\.14 · 4시간 · 시간인증/ })).toBeVisible()
  await expect(page.getByRole('link', { name: /하천 쓰레기 줍기 플로깅.*2시간 · 시간인증.*반영됨/ })).toBeVisible()
  // Again: all three are already in.
  await page.goto('/#/lab1365')
  await labCard(page, /^봉사참여 실적/)
  await page.getByPlaceholder(/1365 신청 현황/).fill(text)
  await page.getByRole('button', { name: '붙여 넣은 글자 읽기' }).click()
  await expect(page.getByText('이미 넣었어요').first()).toBeVisible()
  await expect(page.getByRole('button', { name: /새로 넣을 실적이 없어요/ })).toBeVisible()
})

test('홈 추천: a post opens a summary sheet over 홈, and 신청하기 goes straight to the 신청할까요? sheet', async ({ page }) => {
  const organizer = await signupByApi(page, '홈 시트 모집자')
  const auth = await tokenFor(page, organizer)
  const created = await page.request.post('/api/activities', { headers: { Authorization: auth }, data: { activityType: 'GENERAL', title: '홈 시트 확인 공원 정리', category: '환경', placeId: 1, date: inDays(2), time: '10:00', capacity: 3, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true } })
  expect(created.ok(), await created.text()).toBeTruthy()
  // The member's 관심 분야 is 환경, so 홈 shows at least this one — as a card in 나에게 맞는 봉사, or in 곧 마감 when it starts within
  // 48 hours (2026-11-22 홈 개편: the two never repeat a post).
  await login(page, await signupByApi(page, '홈 시트 회원'))
  const row = page.locator('[aria-label="나에게 맞는 봉사"] .hb-weekend a, [aria-label="곧 마감"] .hb-list a').first()
  const title = (await row.locator('b').textContent())!.trim()
  await row.click()
  await expect(page).toHaveURL(/#\/home$/)
  const sheet = page.getByRole('dialog')
  await expect(sheet.getByRole('heading', { name: title })).toBeVisible()
  await expect(sheet.getByRole('link', { name: '자세히 보기' })).toBeVisible()
  await sheet.getByRole('link', { name: '신청하기' }).click()
  await expect(page.getByRole('dialog', { name: '신청할까요?' })).toBeVisible()
  await expect(page).toHaveURL(/#\/activity\/\d+$/)
})

test('신청 질문: the 신청할까요? sheet asks the organizer question and applies only with an answer; 19+ posts show it', async ({ page }) => {
  const organizer = await tokenFor(page, await signupByApi(page, '질문 모집자'))
  const title = '질문 확인 공원 정리 ' + Math.floor(Math.random() * 1e5)
  const created = await page.request.post('/api/activities', { headers: { Authorization: organizer }, data: { activityType: 'GENERAL', title, category: '환경', placeId: 1, date: inDays(3), time: '10:00', capacity: 3, durationMinutes: 60, description: '공원 산책로를 천천히 걸으며 쓰레기를 함께 줍는 가벼운 활동이에요.', safetyConfirmed: true, youthOk: false, applyQuestion: '장갑을 챙겨 오실 수 있나요?' } })
  expect(created.ok()).toBeTruthy()
  const id = (await created.json()).id
  await login(page, await signupByApi(page, '질문 답변 회원'))
  await page.goto('/#/activity/' + id)
  await expect(page.getByText('만 19세 이상')).toBeVisible()
  await page.getByRole('button', { name: '신청하기' }).click()
  const sheet = page.getByRole('dialog', { name: '신청할까요?' })
  await expect(sheet.getByText('장갑을 챙겨 오실 수 있나요?')).toBeVisible()
  await expect(sheet.getByRole('button', { name: '신청하기' })).toBeDisabled()
  await sheet.getByRole('textbox').fill('네 챙겨 갈게요')
  await sheet.getByRole('button', { name: '신청하기' }).click()
  await expect(page.getByText('신청했어요').first()).toBeVisible()
})
