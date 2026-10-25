import { describe, expect, it } from 'vitest'
import { attachmentHasExpired } from '../server/utils/attachmentAccess'

describe('attachment expiration', () => {
  it('expires only temporary draft/chat attachments', () => {
    const past = new Date('2026-08-12T00:00:00Z')
    const now = new Date('2026-08-13T00:00:00Z')
    expect(attachmentHasExpired({ scope: 'chat', expiresAt: past }, now)).toBe(true)
    expect(attachmentHasExpired({ scope: 'draft', expiresAt: past }, now)).toBe(true)
    expect(attachmentHasExpired({ scope: 'topic', expiresAt: past }, now)).toBe(true)
    expect(attachmentHasExpired({ scope: 'chat', expiresAt: null }, now)).toBe(false)
  })

})
