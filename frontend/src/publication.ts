// 每次发布独立持有请求标识。局域网 HTTP 页面可能没有 crypto.randomUUID。
function requestKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  return Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('')
}

export function startPublication(payload: Record<string, unknown>, files: File[], photoLocation = true) {
  return {
    payload,
    photoLocation,
    key: requestKey(),
    entryId: null as number | null,
    photos: files.map(file => ({ file, key: requestKey() })),
    uploaded: 0
  }
}

export type Publication = ReturnType<typeof startPublication>

export async function publish(
  state: Publication,
  client: {
    createEntry(payload: Record<string, unknown>, key: string): Promise<{ id: number }>
    uploadMedia(id: number, file: File, key: string, photoLocation?: boolean): Promise<unknown>
  },
  onCreated: () => void,
  checkpoint: () => Promise<void> = async () => {}
) {
  if (state.entryId === null) {
    const entry = await client.createEntry(state.payload, state.key)
    state.entryId = entry.id
    onCreated()
    await checkpoint()
  }
  while (state.uploaded < state.photos.length) {
    const photo = state.photos[state.uploaded]
    await client.uploadMedia(state.entryId, photo.file, photo.key, state.photoLocation)
    state.uploaded++
    await checkpoint()
  }
}
