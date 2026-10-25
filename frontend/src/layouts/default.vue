<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import type { DropdownMenuItem } from '@nuxt/ui'
import { defineShortcuts } from '@nuxt/ui/composables'
import { useChats } from '../composables/useChats'
import { useUserSession } from '../composables/useUserSession'
import { useChatActions } from '../composables/useChatActions'
import ModalSettings from '../components/ModalSettings.vue'
const router = useRouter()
const route = useRoute()
const { loggedIn, fetchSession } = useUserSession()
const { chats, groups, fetchChats } = useChats()
const { renameChat, deleteChat } = useChatActions()
const showSettingsModal = ref(false)
const sidebarOpen = ref(false)
const sidebarCollapsed = ref(true)
const searchOpen = ref(false)
fetchSession().catch(() => {})
fetchChats().catch(() => {})
watch(() => route.path, () => { sidebarOpen.value = false; searchOpen.value = false })
watch(loggedIn, () => { void fetchChats(); sidebarOpen.value = false })
function getChatActions(item: { id: string, label: string }): DropdownMenuItem[][] {
  return [[{ label: 'Rename', icon: 'i-lucide-pencil', onSelect: () => renameChat(item.id, item.label) }],
    [{ label: 'Delete', icon: 'i-lucide-trash', color: 'error', onSelect: () => deleteChat(item.id) }]]
}
const chatMenuUi = { content: 'min-w-44 p-1 rounded-xl bg-white dark:bg-zinc-900 shadow-lg',
  item: 'rounded-lg px-2.5 py-2 text-[13px] cursor-pointer', itemLeadingIcon: 'size-4 shrink-0' }
const searchGroups = computed(() => groups.value)
defineShortcuts({ meta_o: () => { router.push('/') } })
</script>

<template>
  <UDashboardGroup unit="rem">
    <UDashboardSidebar
      id="default"
      v-model:open="sidebarOpen"
      v-model:collapsed="sidebarCollapsed"
      :min-size="14"
      collapsible
      resizable
      :menu="{ title: 'Navigation', description: 'Open your chats and favorites.' }"
      class="border-r-0 py-4"
    >
      <template #header="{ collapsed }">
        <div class="flex items-center justify-between w-full h-8 min-h-[32px]">
          <ULink
            v-if="!collapsed"
            to="/"
            class="flex items-center gap-1 min-w-0"
          >
            <span class="text-xl font-bold tracking-tight text-highlighted leading-none select-none">Chat</span>
          </ULink>

          <div :class="[collapsed ? 'w-full flex items-center justify-center' : 'ms-auto flex items-center shrink-0']">
            <UDashboardSidebarCollapse class="shrink-0" />
          </div>
        </div>
      </template>

      <template #default="{ collapsed }">
        <UNavigationMenu
          :items="[{
            label: 'New chat',
            to: '/',
            kbds: ['meta', 'o'],
            icon: 'i-lucide-circle-plus'
          }, {
            label: 'Search',
            icon: 'i-lucide-search',
            kbds: ['meta', 'k'],
            onSelect: () => { searchOpen = true }
          }, {
            label: 'Favorites',
            to: '/favorites',
            icon: 'i-lucide-star'
          }]"
          :collapsed="collapsed"
          :ui="{
            link: collapsed
              ? 'py-2.5 px-0 justify-center rounded-xl'
              : 'text-[15px] sm:text-base py-2.5 px-3 gap-3.5 font-medium rounded-xl',
            linkLeadingIcon: 'size-5.5 min-w-[22px] min-h-[22px]'
          }"
          orientation="vertical"
        >
          <template #item-trailing="{ item }">
            <div
              v-if="item.kbds?.length"
              class="flex items-center gap-px opacity-0 group-hover:opacity-100 transition-opacity"
            >
              <UKbd
                v-for="kbd in item.kbds"
                :key="kbd"
                :value="kbd"
                size="md"
                variant="soft"
                class="bg-accented/50 text-xs"
              />
            </div>
          </template>
        </UNavigationMenu>

        <!-- Sidebar chat list (custom, not UNavigationMenu) -->
        <div v-if="!collapsed" class="flex-1 overflow-y-auto min-h-0 mt-2 px-1.5 space-y-1">

          <!-- Standalone Chats (no topic, Draggable & Drop target to remove from topic) -->
          <template v-if="chats.length">
            <p
              class="text-xs font-semibold text-muted uppercase tracking-wider px-2.5 pt-4 pb-1.5 rounded-xl transition-all"
            >
              Chats
            </p>
            <div
              v-for="chat in chats"
              :key="chat.id"
              class="group relative flex items-center rounded-xl pl-3 pr-9 py-2 hover:bg-accented/50 cursor-pointer transition-colors select-none active:opacity-60"
              :class="{ 'bg-accented font-medium text-highlighted shadow-xs': route.path === `/chat/${chat.id}` }"
              @click="router.push(`/chat/${chat.id}`)"
            >
              <span class="flex-1 truncate text-[14.5px] sm:text-[15px] leading-relaxed" :class="chat.label === 'Untitled' ? 'text-muted' : ''">
                {{ chat.label?.replace(/^🌱\s*/, '') || 'Untitled' }}
              </span>
              <!-- Chat actions "..." -->
              <div class="absolute right-1.5 opacity-0 group-hover:opacity-100 group-focus-within:opacity-100 group-has-data-[state=open]:opacity-100 transition-opacity" @click.stop>
                <UDropdownMenu :items="getChatActions({ id: chat.id, label: chat.label })" :content="{ align: 'start', side: 'right', sideOffset: 8 }" :ui="chatMenuUi">
                  <UButton
                    icon="i-lucide-ellipsis"
                    color="neutral"
                    variant="ghost"
                    size="sm"
                    class="rounded-lg hover:bg-accented/50 focus-visible:bg-accented/50 data-[state=open]:bg-accented/50 cursor-pointer p-1.5"
                    aria-label="Chat actions"
                    @click.stop
                  />
                </UDropdownMenu>
              </div>
            </div>
          </template>

        </div>
      </template>

      <template #footer="{ collapsed }">
        <div :class="['flex items-center w-full', collapsed ? 'justify-center px-0' : 'px-1']">
          <!-- Settings Circle Button -->
          <UButton
            icon="i-lucide-settings"
            color="neutral"
            variant="ghost"
            class="w-10 h-10 rounded-full flex items-center justify-center bg-zinc-100 dark:bg-zinc-900 border border-zinc-200 dark:border-zinc-800 text-zinc-700 dark:text-zinc-300 hover:bg-zinc-200 dark:hover:bg-zinc-800 hover:text-zinc-900 dark:hover:text-zinc-100 transition-all cursor-pointer shadow-xs active:scale-95 shrink-0"
            aria-label="Settings"
            :ui="{ leadingIcon: 'w-5.5 h-5.5' }"
            @click="showSettingsModal = true"
          />
        </div>
      </template>
    </UDashboardSidebar>

    <UDashboardSearch
      v-model:open="searchOpen"
      title="Search"
      description="Find a chat or open a workspace."
      :search-delay="0"
      placeholder="Search chats..."
      :groups="[{
        id: 'links',
        items: [{
          label: 'New chat',
          to: '/',
          icon: 'i-lucide-circle-plus'
        }]
      }, ...searchGroups]"
    />

    <div class="flex-1 flex my-3.5 mr-3.5 ml-2.5 rounded-2xl ring-1 ring-zinc-200/80 dark:ring-zinc-800/80 bg-white dark:bg-zinc-900 shadow-sm min-w-0 overflow-hidden">
      <RouterView :key="route.path" />
    </div>

    <!-- Modal for System Settings -->
    <ModalSettings
      v-if="showSettingsModal"
      v-model:open="showSettingsModal"
    />
  </UDashboardGroup>
</template>
