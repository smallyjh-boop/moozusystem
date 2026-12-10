<template>
  <view class="container">
    <view v-if="error" class="error">{{ error }}</view>
    <view v-if="!sessionId && !loading" class="card muted">{{ t('karaoke.noSession') }}</view>
    <view v-else-if="caps && !can('QUEUE_ADD') && can('REDIRECT')" class="card muted">{{ t('karaoke.redirectOnly') }}</view>
    <template v-else-if="caps">
      <view class="muted provider">{{ t('karaoke.provider', { name: caps.providerName }) }}</view>
      <view class="tabs">
        <view :class="['tab', { active: tab === 'search' }]" @click="tab = 'search'">{{ t('karaoke.search') }}</view>
        <view :class="['tab', { active: tab === 'queue' }]" data-testid="tab-queue" @click="tab = 'queue'">
          {{ t('karaoke.queued', { n: queueItems.length }) }}
        </view>
      </view>

      <!-- 正在播放 + 播放控制（按包房能力显示按钮） -->
      <view class="card now">
        <text class="muted">{{ t('karaoke.nowPlaying') }}</text>
        <text class="now-title" data-testid="now-playing">
          {{ nowPlaying ? nowPlaying.title + ' - ' + nowPlaying.artist : t('karaoke.nothing') }}
        </text>
        <view v-if="!canControl" class="muted no-control" data-testid="karaoke-no-control">{{ t('karaoke.noControl') }}</view>
        <view v-else class="controls" data-testid="karaoke-controls">
          <view v-if="can('PLAY') && paused" class="btn btn-small" @click="control('PLAY')">{{ t('karaoke.play') }}</view>
          <view v-if="can('PAUSE') && !paused" class="btn btn-small btn-ghost" @click="control('PAUSE')">
            {{ t('karaoke.pause') }}
          </view>
          <view v-if="can('NEXT')" class="btn btn-small" data-testid="btn-next" @click="control('NEXT')">
            {{ t('karaoke.next') }}
          </view>
          <view v-if="can('REPLAY')" class="btn btn-small btn-ghost" @click="control('REPLAY')">{{ t('karaoke.replay') }}</view>
          <view
            v-if="can('ACCOMPANIMENT')"
            class="btn btn-small btn-ghost"
            @click="control(vocal === 'ORIGINAL' ? 'VOCAL_ACCOMPANIMENT' : 'VOCAL_ORIGINAL')"
          >
            {{ vocal === 'ORIGINAL' ? t('karaoke.accompaniment') : t('karaoke.original') }}
          </view>
          <view v-if="can('PITCH')" class="btn btn-small btn-ghost" @click="control('PITCH_DOWN')">♭</view>
          <view v-if="can('PITCH')" class="btn btn-small btn-ghost" @click="control('PITCH_UP')">♯</view>
        </view>
      </view>

      <view v-if="tab === 'search'">
        <view class="search">
          <input
            v-model="keyword"
            class="input search-input"
            :placeholder="t('karaoke.searchPlaceholder')"
            data-testid="song-keyword"
            @confirm="search"
          />
          <view class="btn btn-small" data-testid="song-search" @click="search">{{ t('karaoke.search') }}</view>
        </view>
        <view class="card">
          <view v-for="s in songs" :key="s.songId" class="row song" :data-song-id="s.songId">
            <view>
              <text class="song-title">{{ s.title }}</text>
              <text class="muted"> {{ s.artist }}</text>
            </view>
            <view class="btn btn-small song-add" @click="add(s)">{{ t('karaoke.add') }}</view>
          </view>
          <view v-if="!songs.length" class="muted">{{ t('karaoke.noResult') }}</view>
        </view>
      </view>

      <view v-else class="card" data-testid="queue-list">
        <view v-for="(e, i) in queueItems" :key="e.entryId" class="row queue-item">
          <view>
            <text class="muted">{{ i + 1 }}. </text>
            <text class="song-title">{{ e.title }}</text>
            <text class="muted"> {{ e.artist }}</text>
          </view>
          <view>
            <text v-if="canControl && can('QUEUE_TOP') && i > 0" class="btn btn-small btn-ghost" @click="top(e.entryId)">
              {{ t('karaoke.top') }}
            </text>
            <text v-if="canControl && can('QUEUE_REMOVE')" class="btn btn-small btn-danger" @click="remove(e.entryId)">
              {{ t('karaoke.remove') }}
            </text>
          </view>
        </view>
        <view v-if="!queueItems.length" class="muted">{{ t('karaoke.emptyQueue') }}</view>
        <view v-if="pending > 0" class="muted">{{ t('karaoke.pending', { n: pending }) }}</view>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import {
  addSong,
  getQueue,
  karaokeCapabilities,
  karaokeControlPermission,
  playbackControl,
  removeSong,
  searchSongs,
  topSong,
  type PlaybackAction,
  type QueueView,
  type RoomCapabilities,
  type SongInfo
} from '@/api/customer'
import type { Id } from '@/api/request'
import { t } from '@/locale'
import { errorText } from '@/utils/errors'
import { currentRoom } from './room-cache'

const caps = ref<RoomCapabilities | null>(null)
/** 切歌 / 删歌 / 置顶 / 播放控制权限（门店配置 BOUND_MEMBER 时只有本单绑定的会员有）；查询失败按无权限处理 */
const canControl = ref(false)
const sessionId = ref<Id | undefined>()
const tab = ref<'search' | 'queue'>('search')
const keyword = ref('')
const songs = ref<SongInfo[]>([])
const queue = ref<QueueView | null>(null)
const error = ref('')
const loading = ref(true)
let timer: ReturnType<typeof setInterval> | null = null

const can = (c: string) => !!caps.value?.capabilities.includes(c)
const queueItems = computed(() => queue.value?.state?.items || [])
const nowPlaying = computed(() => queue.value?.state?.nowPlaying || null)
const paused = computed(() => !!queue.value?.state?.paused)
const vocal = computed(() => queue.value?.state?.vocal || 'ACCOMPANIMENT')
const pending = computed(() => queue.value?.pendingCount || 0)

function fail(e: unknown) {
  error.value = errorText(e)
}

onLoad(async () => {
  try {
    const room = await currentRoom(true)
    sessionId.value = room.sessionId
    caps.value = await karaokeCapabilities()
    await refreshPermission()
    await search()
    await refreshQueue()
  } catch (e) {
    fail(e)
  } finally {
    loading.value = false
  }
})

// TODO 改为订阅 WebSocket 推送（点歌层接 NATS 后）；当前 3 秒轮询，页面隐藏时停
onShow(() => {
  // 从会员中心绑定会员回来后重新判断权限
  if (caps.value) refreshPermission()
  if (!timer) timer = setInterval(() => refreshQueue().catch(() => undefined), 3000)
})
const stop = () => {
  if (timer) clearInterval(timer)
  timer = null
}
onHide(stop)
onUnload(stop)

async function refreshPermission() {
  try {
    canControl.value = await karaokeControlPermission()
  } catch {
    canControl.value = false
  }
}

async function refreshQueue() {
  if (!sessionId.value) return
  queue.value = await getQueue()
}

async function search() {
  if (!sessionId.value) return
  try {
    songs.value = (await searchSongs(keyword.value.trim())).list
  } catch (e) {
    fail(e)
  }
}

async function act(fn: () => Promise<unknown>, okMsg: string) {
  try {
    await fn()
    uni.showToast({ title: okMsg, icon: 'none' })
    await refreshQueue()
  } catch (e) {
    fail(e)
  }
}

const add = (s: SongInfo) => act(() => addSong(s.songId), t('karaoke.added', { title: s.title }))
const top = (entryId: string) => act(() => topSong(entryId), t('karaoke.topped'))
const remove = (entryId: string) => act(() => removeSong(entryId), t('karaoke.removed'))
const control = (a: PlaybackAction) => act(() => playbackControl(a), t('karaoke.sent'))
</script>

<style scoped>
.provider {
  margin-bottom: 8px;
}
.now-title {
  display: block;
  font-size: 16px;
  font-weight: 600;
  margin: 4px 0 8px;
}
.controls {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.controls .btn-small {
  margin: 0;
}
.no-control {
  font-size: 12px;
  line-height: 1.5;
}
.search {
  display: flex;
  align-items: center;
  margin-bottom: 8px;
}
.search-input {
  flex: 1;
}
.song {
  border-bottom: 1px solid #f0eef5;
}
.song-title {
  font-weight: 500;
}
</style>
