<script setup lang="ts">
import { ref, onBeforeUnmount } from 'vue'
const props = defineProps<{ title: string; text: string; photo?: string }>()
const dialog = ref<HTMLDialogElement>()
const url = ref('')
const includePhoto = ref(false)
const notice = ref('')
const busy = ref(false)
let generation = 0
function release() {
  generation++
  if (url.value) URL.revokeObjectURL(url.value)
  url.value = ''
  busy.value = false
}
onBeforeUnmount(release)
async function render() {
  release()
  const current = generation
  busy.value = true
  notice.value = ''
  try {
    const canvas = document.createElement('canvas')
    canvas.width = 960
    canvas.height = 1320
    const ctx = canvas.getContext('2d')!
    ctx.fillStyle = '#fcf6eb'
    ctx.fillRect(0, 0, 960, 1320)
    ctx.fillStyle = '#ac5738'
    ctx.font = 'bold 38px sans-serif'
    ctx.fillText('留光', 72, 100)
    ctx.fillStyle = '#4a382e'
    ctx.font = 'bold 48px serif'
    ctx.fillText(props.title, 72, 200, 810)
    let y = 300
    if (includePhoto.value && props.photo) {
      const photo = new Image()
      photo.src = props.photo
      await photo.decode()
      if (generation !== current) return
      const scale = Math.max(816 / photo.width, 440 / photo.height)
      const w = 816 / scale, h = 440 / scale
      ctx.drawImage(photo, (photo.width - w) / 2, (photo.height - h) / 2, w, h, 72, 250, 816, 440)
      y = 766
    }
    ctx.font = '34px sans-serif'
    const body = props.text.replace(/!\[[^\]]*\]\([^)]*\)/g, '').replace(/[#*]+/g, '').trim()
    let line = ''
    for (const char of body) {
      if (char === '\n' || ctx.measureText(line + char).width > 810) {
        if (y >= 1160) { line = line.slice(0, -1) + '…'; break }
        ctx.fillText(line, 72, y)
        y += 56
        line = ''
      }
      if (char !== '\n') line += char
    }
    ctx.fillText(line, 72, y)
    ctx.fillStyle = '#ac5738'
    ctx.fillRect(72, 1250, 100, 4)
    const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve))
    if (!blob) throw Error()
    if (generation === current) url.value = URL.createObjectURL(blob)
  } catch { notice.value = '生成失败，请尝试纯文字海报' }
  finally { if (generation === current) busy.value = false }
}
function preview() {
  dialog.value?.showModal()
  void render()
}
</script>
<template>
  <button @click="preview">生成海报</button>
  <dialog ref="dialog" @close="release" aria-label="海报预览">
    <p>分享前请检查摘录中的隐私信息</p>
    <img v-if="url" :src="url" alt="海报预览" />
    <p v-if="busy">生成中…</p>
    <p v-if="notice">{{ notice }}</p>
    <label v-if="photo"><input type="checkbox" v-model="includePhoto" @change="render" />包含照片</label>
    <a v-if="url" :href="url" download="留光回忆.png">保存海报</a>
    <button @click="dialog?.close()">关闭</button>
  </dialog>
</template>
<style scoped>
dialog { background:#fffaf2; color:#523c31; border:0; border-radius:18px; max-width:92vw; text-align:center; }
dialog::backdrop { background:#281a14aa; }
img { display:block; max-width:76vw; max-height:62vh; margin:12px auto; }
button, a { padding:6px 10px; border:1px solid #b69d8377; border-radius:16px; font-size:13px; color:inherit; margin:4px; }
</style>
