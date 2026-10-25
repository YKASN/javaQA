import { createHash, timingSafeEqual } from 'node:crypto'
import { HTTPError } from 'nitro'
import { getCookie, type HTTPEvent } from 'nitro/h3'
import { requireEnabledActor } from './sourceAccess'

export async function requirePrincipal(event: HTTPEvent): Promise<string> {
  return requireEnabledActor(event)
}

export function requireCsrf(event: HTTPEvent): void {
  const cookie = getCookie(event, 'csrf-token')
  const header = event.req.headers.get('x-csrf-token')
  if (!cookie || !header) throw new HTTPError({ statusCode: 403, statusMessage: 'csrf_failed' })
  const left = Buffer.from(cookie)
  const right = Buffer.from(header)
  if (left.length !== right.length || !timingSafeEqual(left, right)) {
    throw new HTTPError({ statusCode: 403, statusMessage: 'csrf_failed' })
  }
}

export function attachmentPrincipalHash(userId: string): string {
  return createHash('sha256').update(userId).digest('hex').slice(0, 12)
}
