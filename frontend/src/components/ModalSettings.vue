<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { $fetch } from 'ofetch'
import { useColorMode } from '@vueuse/core'
import { useUserSession } from '../composables/useUserSession'
import { useCsrf } from '../composables/useCsrf'

const props = defineProps<{
  open: boolean
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
}>()

const activeTab = ref<'general' | 'model' | 'personalization' | 'account'>('general')

const colorMode = useColorMode()
const { user, clearSession, loggedIn } = useUserSession()
const toast = useToast()
const { csrf, headerName } = useCsrf()

const savingLLM = ref(false)
const llmConfig = ref({ llm_model: '', fast_model: '' })
async function loadLLMConfig() {
  try { llmConfig.value = await $fetch('/api/settings/llm') } catch { /* service may be starting */ }
}

// Local rendering cache; Java owns persisted preferences.
const styleTone = ref<string>(localStorage.getItem('sys_style_tone') || 'Default')
const customInstructions = ref<string>(localStorage.getItem('sys_custom_instructions') || '')
const userNickname = ref<string>(localStorage.getItem('sys_user_nickname') || '')
const userOccupation = ref<string>(localStorage.getItem('sys_user_occupation') || '')
const userDetails = ref<string>(localStorage.getItem('sys_user_details') || '')

async function loadPreferences() {
  try {
    const saved = await $fetch<Record<string, any>>('/api/settings')
    styleTone.value = saved.styleTone ?? 'Default'
    customInstructions.value = saved.customInstructions ?? ''
    userNickname.value = saved.nickname ?? ''
    userOccupation.value = saved.occupation ?? ''
    userDetails.value = saved.details ?? ''
    if (['system', 'light', 'dark'].includes(saved.theme)) colorMode.value = saved.theme === 'system' ? 'auto' : saved.theme
  } catch { /* Keep local appearance while the session/service is starting. */ }
}

// 8 Style & Tone Options
const styleToneOptions = [
  { label: 'Default', value: 'Default', icon: 'i-lucide-sparkles' },
  { label: 'Creative', value: 'Creative', icon: 'i-lucide-wand-2' },
  { label: 'Concise', value: 'Concise', icon: 'i-lucide-zap' },
  { label: 'Professional', value: 'Professional', icon: 'i-lucide-briefcase' },
  { label: 'Friendly', value: 'Friendly', icon: 'i-lucide-smile' },
  { label: 'Academic', value: 'Academic', icon: 'i-lucide-graduation-cap' },
  { label: 'Humorous', value: 'Humorous', icon: 'i-lucide-laugh' },
  { label: 'Direct', value: 'Direct', icon: 'i-lucide-target' },
]

const styleToneMenuItems = computed(() => [
  styleToneOptions.map(opt => ({
    label: opt.label,
    icon: opt.icon,
    onSelect: () => { styleTone.value = opt.value },
  })),
])

const themeModes = [
  { label: 'System', value: 'system', icon: 'i-lucide-monitor' },
  { label: 'Light', value: 'light', icon: 'i-lucide-sun' },
  { label: 'Dark', value: 'dark', icon: 'i-lucide-moon' },
]

function setThemeMode(val: 'system' | 'light' | 'dark') {
  colorMode.value = val === 'system' ? 'auto' : val
}

async function saveSettings() {
  savingLLM.value = true
  try {
    // 1. Save Personalization in localStorage
    localStorage.setItem('sys_style_tone', styleTone.value)
    localStorage.setItem('sys_custom_instructions', customInstructions.value)
    localStorage.setItem('sys_user_nickname', userNickname.value)
    localStorage.setItem('sys_user_occupation', userOccupation.value)
    localStorage.setItem('sys_user_details', userDetails.value)

    await $fetch('/api/settings', {
      method: 'POST', headers: { [headerName]: csrf() },
      body: { theme: colorMode.value === 'auto' ? 'system' : colorMode.value,
        styleTone: styleTone.value, customInstructions: customInstructions.value,
        nickname: userNickname.value, occupation: userOccupation.value, details: userDetails.value }
    })

    toast.add({
      title: 'Settings Saved',
      description: 'System preferences and configurations have been saved.',
      color: 'success',
    })
    emit('update:open', false)
  } catch (err: any) {
    toast.add({
      title: 'Save Failed',
      description: err?.data?.statusMessage || err?.message || 'An error occurred while saving settings.',
      color: 'error',
    })
  } finally {
    savingLLM.value = false
  }
}

function resetDefaults() {
  colorMode.value = 'auto'
  styleTone.value = 'Default'
  customInstructions.value = ''
  userNickname.value = ''
  userOccupation.value = ''
  userDetails.value = ''
  saveSettings()
}

watch(() => props.open, (isOpen) => {
  if (isOpen) {
    loadLLMConfig()
    loadPreferences()
  }
})

onMounted(() => {
  loadLLMConfig()
})

const tabs = [
  { id: 'general', label: 'General', icon: 'i-lucide-sliders-horizontal' },
  { id: 'model', label: 'Model & API', icon: 'i-lucide-cpu' },
  { id: 'personalization', label: 'Personalization', icon: 'i-lucide-sparkles' },
  { id: 'account', label: 'Account', icon: 'i-lucide-user' },
]
</script>

<template>
  <UModal
    :open="open"
    prevent-close
    :ui="{
      content: 'sm:max-w-4xl w-full rounded-3xl p-0 overflow-hidden shadow-2xl border border-zinc-200/80 dark:border-zinc-800/80 bg-white dark:bg-zinc-900 text-zinc-800 dark:text-zinc-100'
    }"
    @update:open="emit('update:open', $event)"
  >
    <template #content>
      <div class="flex flex-col md:flex-row min-h-[560px] max-h-[85vh] w-full select-none font-sans">
        
        <!-- Left Sidebar Navigation -->
        <div class="w-full md:w-60 bg-zinc-50 dark:bg-zinc-950/60 border-b md:border-b-0 md:border-r border-zinc-200/70 dark:border-zinc-800/70 p-5 flex flex-col justify-between shrink-0">
          <div class="space-y-5">
            <!-- Brand Header -->
            <div class="flex items-center gap-3 px-1.5 py-1">
              <div class="w-9 h-9 rounded-xl bg-zinc-900 dark:bg-white text-white dark:text-zinc-950 flex items-center justify-center font-medium shadow-xs">
                <UIcon name="i-lucide-settings" class="w-5 h-5" />
              </div>
              <div class="min-w-0">
                <h2 class="text-base font-bold text-zinc-900 dark:text-zinc-100 leading-tight">Settings</h2>
                <p class="text-xs text-zinc-500 dark:text-zinc-400 mt-0.5">Preferences</p>
              </div>
            </div>

            <!-- Navigation Tabs -->
            <nav class="space-y-1.5 pt-1">
              <button
                v-for="tab in tabs"
                :key="tab.id"
                type="button"
                :class="[
                  'w-full flex items-center gap-3 px-3.5 py-2.5 rounded-xl text-sm font-medium transition-all cursor-pointer text-left',
                  activeTab === tab.id
                    ? 'bg-zinc-900 text-white dark:bg-zinc-100 dark:text-zinc-900 shadow-xs font-semibold'
                    : 'text-zinc-600 dark:text-zinc-400 hover:text-zinc-950 dark:hover:text-zinc-100 hover:bg-zinc-200/60 dark:hover:bg-zinc-800/60'
                ]"
                @click="activeTab = tab.id as any"
              >
                <UIcon :name="tab.icon" class="w-4.5 h-4.5 shrink-0" />
                <span class="truncate">{{ tab.label }}</span>
              </button>
            </nav>
          </div>

          <!-- App Version Footer -->
          <div class="pt-3.5 px-2 border-t border-zinc-200/60 dark:border-zinc-800/60 hidden md:block">
            <div class="text-xs text-zinc-500 dark:text-zinc-400 flex items-center justify-between">
              <span>AI QA Assistant</span>
              <span class="font-mono font-medium text-zinc-600 dark:text-zinc-300">v2.0</span>
            </div>
          </div>
        </div>

        <!-- Right Main Content Panel -->
        <div class="flex-1 flex flex-col min-w-0 bg-transparent">
          
          <!-- Header Bar -->
          <div class="flex items-center justify-between px-7 py-4.5 border-b border-zinc-200/70 dark:border-zinc-800/70 shrink-0">
            <div>
              <h3 class="text-lg font-bold tracking-tight text-zinc-900 dark:text-zinc-100">
                {{ tabs.find(t => t.id === activeTab)?.label }}
              </h3>
              <p class="text-xs sm:text-sm text-zinc-500 dark:text-zinc-400 mt-0.5">
                Manage your {{ tabs.find(t => t.id === activeTab)?.label.toLowerCase() }} preferences
              </p>
            </div>
            <button
              type="button"
              class="w-9 h-9 rounded-xl flex items-center justify-center text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 hover:bg-zinc-100 dark:hover:bg-zinc-800 transition-colors cursor-pointer"
              @click="emit('update:open', false)"
            >
              <UIcon name="i-lucide-x" class="w-5 h-5" />
            </button>
          </div>

          <!-- Scrollable Tab Content Area -->
          <div class="flex-1 p-7 overflow-y-auto space-y-6 text-zinc-800 dark:text-zinc-200">
            
            <!-- Tab 1: General -->
            <div v-if="activeTab === 'general'" class="space-y-5">
              <!-- Appearance -->
              <div class="p-5 bg-zinc-50 dark:bg-zinc-800/40 rounded-2xl border border-zinc-200/80 dark:border-zinc-800 flex flex-col sm:flex-row sm:items-center justify-between gap-4">
                <div>
                  <div class="text-sm sm:text-base font-semibold text-zinc-900 dark:text-zinc-100">Appearance</div>
                  <div class="text-xs sm:text-sm text-zinc-500 dark:text-zinc-400 mt-1">
                    Customize the interface visual theme mode
                  </div>
                </div>

                <!-- Segmented Control -->
                <div class="inline-flex p-1.5 bg-zinc-200/70 dark:bg-zinc-800 rounded-xl gap-1.5 self-start sm:self-auto border border-zinc-300/40 dark:border-zinc-700/40">
                  <button
                    v-for="mode in themeModes"
                    :key="mode.value"
                    type="button"
                    :class="[
                      'flex items-center gap-2 px-3.5 py-2 rounded-lg text-xs sm:text-sm font-medium transition-all cursor-pointer',
                      (colorMode === mode.value || (mode.value === 'system' && colorMode === 'auto'))
                        ? 'bg-white dark:bg-zinc-700 text-zinc-950 dark:text-white shadow-xs font-semibold'
                        : 'text-zinc-600 dark:text-zinc-400 hover:text-zinc-950 dark:hover:text-zinc-100'
                    ]"
                    @click="setThemeMode(mode.value as any)"
                  >
                    <UIcon :name="mode.icon" class="w-4 h-4" />
                    <span>{{ mode.label }}</span>
                  </button>
                </div>
              </div>
            </div>

            <div v-else-if="activeTab === 'model'" class="space-y-4">
              <p class="text-sm text-muted">Models are configured by the service operator.</p>
              <p class="text-sm">Thinking: {{ llmConfig.llm_model || 'Unavailable' }}</p>
              <p class="text-sm">Fast: {{ llmConfig.fast_model || 'Unavailable' }}</p>
            </div>

            <div v-else-if="activeTab === 'personalization'" class="space-y-6">
              <!-- Base Style & Tone -->
              <div class="flex items-center justify-between p-5 bg-zinc-50 dark:bg-zinc-800/40 rounded-2xl border border-zinc-200/80 dark:border-zinc-800">
                <div>
                  <div class="text-sm sm:text-base font-semibold text-zinc-900 dark:text-zinc-100">Response Style & Tone</div>
                  <div class="text-xs sm:text-sm text-zinc-500 dark:text-zinc-400 mt-1">
                    Adjust the conversational demeanor of responses
                  </div>
                </div>
                
                <UDropdownMenu
                  :items="styleToneMenuItems"
                  :content="{ align: 'end', sideOffset: 8 }"
                  :ui="{
                    content: 'min-w-44 p-1.5 rounded-2xl bg-white dark:bg-zinc-900 shadow-xl border border-zinc-200 dark:border-zinc-800 ring-0',
                    group: 'p-0 flex flex-col gap-1',
                    item: 'rounded-xl px-3.5 py-2 text-xs sm:text-sm font-medium cursor-pointer text-zinc-700 dark:text-zinc-200 hover:bg-zinc-100 dark:hover:bg-zinc-800'
                  }"
                >
                  <button
                    type="button"
                    class="text-xs sm:text-sm font-semibold text-zinc-800 dark:text-zinc-200 px-4 py-2 rounded-xl bg-white dark:bg-zinc-800 hover:bg-zinc-100 dark:hover:bg-zinc-700/80 border border-zinc-200 dark:border-zinc-700 shadow-2xs transition-colors cursor-pointer flex items-center gap-2 shrink-0"
                  >
                    <span>{{ styleTone }}</span>
                    <UIcon name="i-lucide-chevron-down" class="w-4 h-4 text-zinc-400" />
                  </button>
                </UDropdownMenu>
              </div>

              <!-- Custom Instructions -->
              <div class="space-y-2">
                <label class="text-xs sm:text-sm font-semibold text-zinc-700 dark:text-zinc-300">Custom System Instructions</label>
                <textarea
                  v-model="customInstructions"
                  rows="3"
                  placeholder="Provide guidance on preferred formats, perspectives, or behavior constraints..."
                  class="w-full bg-zinc-50 dark:bg-zinc-800/40 border border-zinc-200 dark:border-zinc-700 rounded-xl p-3.5 text-xs sm:text-sm text-zinc-900 dark:text-zinc-100 placeholder-zinc-400 dark:placeholder-zinc-500 focus:outline-none focus:ring-2 focus:ring-zinc-400 dark:focus:ring-zinc-500 resize-none font-mono"
                />
              </div>

              <!-- About You -->
              <div class="space-y-4 pt-4 border-t border-zinc-200/60 dark:border-zinc-800/60">
                <div class="text-sm sm:text-base font-semibold text-zinc-900 dark:text-zinc-100">About You</div>

                <div class="grid grid-cols-1 sm:grid-cols-2 gap-4">
                  <div class="space-y-2">
                    <label class="text-xs sm:text-sm font-medium text-zinc-600 dark:text-zinc-400">Preferred Name</label>
                    <input
                      v-model="userNickname"
                      type="text"
                      placeholder="How should AI address you?"
                      class="w-full bg-zinc-50 dark:bg-zinc-800/40 border border-zinc-200 dark:border-zinc-700 rounded-xl px-4 py-2.5 text-xs sm:text-sm text-zinc-900 dark:text-zinc-100 placeholder-zinc-400 dark:placeholder-zinc-500 focus:outline-none focus:ring-2 focus:ring-zinc-400 dark:focus:ring-zinc-500"
                    />
                  </div>

                  <div class="space-y-2">
                    <label class="text-xs sm:text-sm font-medium text-zinc-600 dark:text-zinc-400">Role / Profession</label>
                    <input
                      v-model="userOccupation"
                      type="text"
                      placeholder="e.g. Researcher, Engineer, Student"
                      class="w-full bg-zinc-50 dark:bg-zinc-800/40 border border-zinc-200 dark:border-zinc-700 rounded-xl px-4 py-2.5 text-xs sm:text-sm text-zinc-900 dark:text-zinc-100 placeholder-zinc-400 dark:placeholder-zinc-500 focus:outline-none focus:ring-2 focus:ring-zinc-400 dark:focus:ring-zinc-500"
                    />
                  </div>
                </div>

                <div class="space-y-2">
                  <label class="text-xs sm:text-sm font-medium text-zinc-600 dark:text-zinc-400">Preferences & Background</label>
                  <textarea
                    v-model="userDetails"
                    rows="2"
                    placeholder="Specific background or preferences helpful for contextualizing answers..."
                    class="w-full bg-zinc-50 dark:bg-zinc-800/40 border border-zinc-200 dark:border-zinc-700 rounded-xl p-3.5 text-xs sm:text-sm text-zinc-900 dark:text-zinc-100 placeholder-zinc-400 dark:placeholder-zinc-500 focus:outline-none focus:ring-2 focus:ring-zinc-400 dark:focus:ring-zinc-500 resize-none"
                  />
                </div>
              </div>
            </div>

            <!-- Tab 4: Account -->
            <div v-else-if="activeTab === 'account'" class="space-y-5">
              <div class="p-5 bg-zinc-50 dark:bg-zinc-800/40 rounded-2xl border border-zinc-200/80 dark:border-zinc-800 flex items-center justify-between">
                <div class="flex items-center gap-3.5">
                  <img
                    v-if="loggedIn && user?.avatar"
                    :src="user.avatar"
                    :alt="user.name"
                    class="w-12 h-12 rounded-full border border-zinc-200 dark:border-zinc-700"
                  />
                  <div
                    v-else
                    class="w-12 h-12 rounded-full bg-zinc-200 dark:bg-zinc-800 text-zinc-700 dark:text-zinc-200 font-semibold flex items-center justify-center text-base"
                  >
                    {{ user?.name?.[0] || 'U' }}
                  </div>
                  <div>
                    <div class="text-sm sm:text-base font-semibold text-zinc-900 dark:text-zinc-100">
                      {{ user?.name || user?.username || 'Current Session' }}
                    </div>
                    <div class="text-xs sm:text-sm text-zinc-500 dark:text-zinc-400 mt-0.5">
                      {{ loggedIn ? ((user as any)?.email || user?.username || 'Authenticated User') : 'Local Mode' }}
                    </div>
                  </div>
                </div>

                <span
                  class="px-3 py-1 text-xs font-semibold rounded-full"
                  :class="loggedIn
                    ? 'bg-emerald-500/10 text-emerald-600 dark:text-emerald-400 border border-emerald-500/20'
                    : 'bg-zinc-200/70 dark:bg-zinc-800 text-zinc-600 dark:text-zinc-400'"
                >
                  {{ loggedIn ? 'Active' : 'Local' }}
                </span>
              </div>

              <!-- Logout Button if logged in -->
              <div v-if="loggedIn" class="pt-2">
                <button
                  type="button"
                  class="w-full py-2.5 px-4 rounded-xl text-xs sm:text-sm font-semibold text-rose-600 dark:text-rose-400 hover:bg-rose-500/10 border border-rose-500/20 transition-colors cursor-pointer flex items-center justify-center gap-2"
                  @click="clearSession(); emit('update:open', false);"
                >
                  <UIcon name="i-lucide-log-out" class="w-4.5 h-4.5" />
                  <span>Log out</span>
                </button>
              </div>
            </div>

          </div>

          <!-- Bottom Actions Bar -->
          <div class="p-4 px-7 border-t border-zinc-200/70 dark:border-zinc-800/70 flex items-center justify-between bg-zinc-50/70 dark:bg-zinc-900/70 shrink-0">
            <button
              type="button"
              class="text-xs sm:text-sm font-medium text-zinc-500 hover:text-zinc-900 dark:hover:text-zinc-200 transition-colors cursor-pointer flex items-center gap-2"
              @click="resetDefaults"
            >
              <UIcon name="i-lucide-rotate-ccw" class="w-4 h-4" />
              <span>Reset Defaults</span>
            </button>
            <div class="flex items-center gap-2.5">
              <button
                type="button"
                class="px-4 py-2.5 rounded-xl text-xs sm:text-sm font-medium text-zinc-600 dark:text-zinc-300 hover:bg-zinc-100 dark:hover:bg-zinc-800 transition-colors cursor-pointer"
                @click="emit('update:open', false)"
              >
                Cancel
              </button>
              <button
                type="button"
                :disabled="savingLLM"
                class="px-5 py-2.5 rounded-xl text-xs sm:text-sm font-semibold bg-zinc-900 dark:bg-zinc-100 text-white dark:text-zinc-950 hover:bg-zinc-800 dark:hover:bg-zinc-200 transition-colors cursor-pointer flex items-center gap-2 shadow-xs disabled:opacity-50"
                @click="saveSettings"
              >
                <UIcon :name="savingLLM ? 'i-lucide-loader-2' : 'i-lucide-check'" class="w-4 h-4" :class="{ 'animate-spin': savingLLM }" />
                <span>Save Settings</span>
              </button>
            </div>
          </div>

        </div>

      </div>
    </template>
  </UModal>
</template>
