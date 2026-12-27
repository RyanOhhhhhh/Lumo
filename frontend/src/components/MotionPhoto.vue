<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
const props = defineProps<{ original: string }>()
const clip = ref('')
const loading = ref(false)
const message = ref('')
const controller = new AbortController()
function stop() {
  if (clip.value) URL.revokeObjectURL(clip.value)
  clip.value = ''
}
onBeforeUnmount(() => { controller.abort(); stop() })

// Android stores the MP4 after the original JPEG. Verify the movie boxes before playback.
function movieOffset(bytes: Uint8Array) {
  if (bytes[0] !== 255 || bytes[1] !== 216) return -1
  const data = new DataView(bytes.buffer, bytes.byteOffset, bytes.length)
  let jpegEnd = false
  for (let i = 2; i + 12 <= bytes.length; i++) {
    if (bytes[i - 2] === 255 && bytes[i - 1] === 217) jpegEnd = true
    if (!jpegEnd || bytes[i + 4] !== 102 || data.getUint32(i + 4) !== 0x66747970) continue
    if (data.getUint32(i) < 16 || data.getUint32(i) > 4096) continue
    let metadata = false
    let media = false
    for (let pos = i; pos + 8 <= bytes.length;) {
      const size = data.getUint32(pos) || bytes.length - pos
      if (size < 8 || pos + size > bytes.length) break
      const type = data.getUint32(pos + 4)
      if (type === 0x6d6f6f76) metadata = true
      if (type === 0x6d646174) media = true
      if (metadata && media) return i
      pos += size
    }
  }
  return -1
}
async function play() {
  if (clip.value) return stop()
  loading.value = true
  message.value = ''
  try {
    const response = await fetch(props.original, { signal: controller.signal })
    if (!response.ok) throw Error()
    const bytes = new Uint8Array(await response.arrayBuffer())
    if (controller.signal.aborted) return
    const offset = movieOffset(bytes)
    if (offset < 0) message.value = '未检测到实况片段'
    else clip.value = URL.createObjectURL(new Blob([bytes.subarray(offset)], { type: 'video/mp4' }))
  } catch { message.value = '原图读取失败，请重试' }
  finally { loading.value = false }
}
function failed() {
  stop()
  message.value = '浏览器无法播放此格式'
}
</script>
<template>
  <video v-if="clip" :src="clip" autoplay muted playsinline controls @ended="stop" @error="failed" @click.stop />
  <button class="motion" :disabled="loading" @click.stop="play" @dblclick.stop>
    {{ loading ? '读取原图…' : clip ? '返回照片' : message || '◎ 检测实况' }}
  </button>
</template>
<style scoped>
video { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: contain; background: #191716; z-index: 1; }
.motion { position: absolute; left: 10px; top: 10px; background: #231d19c9; color: white; font-size: 13px; padding: 7px 12px; border-radius: 24px; z-index: 2; }
</style>
