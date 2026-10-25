import { randomUUID } from 'node:crypto'
import { defineHandler, HTTPError } from 'nitro'
import { readValidatedBody } from 'nitro/h3'
import { z } from 'zod'
import { requireCsrf, requirePrincipal } from '../../../utils/attachmentAuth'
import { eq, tables, useDrizzle } from '../../../utils/drizzle'
import { isAnonymousAttachmentPrincipal, validBatchReferences } from '../../../../shared/utils/attachmentScope'

export default defineHandler(async (event) => {
  requireCsrf(event)
  const userId = await requirePrincipal(event)
  const body = await readValidatedBody(event, z.object({
    scope: z.enum(['draft', 'chat']),
    chat_id: z.string().nullable().optional(),
    topic_id: z.string().nullable().optional()
  }).parse)
  if (!validBatchReferences(body.scope, body.chat_id, body.topic_id)) {
    throw new HTTPError({ statusCode: 422, statusMessage: 'invalid_batch_scope_references' })
  }
  if (body.topic_id) throw new HTTPError({ statusCode: 422, statusMessage: 'topic_removed' })
  if (body.scope === 'chat' && body.chat_id) {
    const { requireOwnedChat } = await import('../../../utils/chatAccess')
    await requireOwnedChat(event, body.chat_id, 'editor')
  }
  const expiresAt = new Date(Date.now() + 24 * 60 * 60 * 1000)
  const [batch] = await useDrizzle().insert(tables.attachmentBatches).values({
    id: `atb_${randomUUID().replace(/-/g, '')}`,
    ownerId: userId,
    scope: body.scope,
    chatId: body.chat_id || null,
    topicId: null,
    expiresAt,
  }).returning()
  return batch
})
