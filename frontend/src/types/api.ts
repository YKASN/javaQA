import type { UIMessage } from 'ai'
export interface User { id: string; name: string; username: string; email?: string; avatar: string; role: 'user' | 'admin'; disabled: boolean }
export interface UserSession { user?: User }
export interface ChatData { id: string; title: string; createdAt: string; updatedAt: string; weightMode: 'fast' | 'thinking' | 'auto'; visibility: 'private' | 'public'; messages: UIMessage[]; isOwner: boolean }
export interface Vote { chatId: string; messageId: string; isUpvoted: boolean }
