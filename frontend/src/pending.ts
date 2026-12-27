import type { Publication } from './publication'

// 当前重试和独立待发项使用不同的账号键。文件只写一次，进度单独更新。
export interface Pending {
  state: Publication
  when: string
  location: 'photo' | 'device' | 'map' | null
}
interface Progress {
  key: string
  entryId: number | null
  uploaded: number
  total?: number
  resume?: boolean
  failure?: string
}

export interface QueuedItem extends Progress { owner: string }

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('liuguang.publication', 1)
    request.onupgradeneeded = () => {
      request.result.createObjectStore('pending')
      request.result.createObjectStore('progress')
    }
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
    request.onblocked = () => reject(new Error('请先关闭其他留光页面'))
  })
}

async function transaction<T>(
  mode: IDBTransactionMode,
  run: (pending: IDBObjectStore, progress: IDBObjectStore, done: (value: T) => void) => void
): Promise<T> {
  const db = await open()
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction(['pending', 'progress'], mode)
      let value: T
      tx.oncomplete = () => resolve(value)
      tx.onabort = () => reject(tx.error ?? new Error('本机存储不可用'))
      try {
        run(tx.objectStore('pending'), tx.objectStore('progress'), v => { value = v })
      } catch (err) {
        tx.abort()
        reject(err)
      }
    })
  } finally {
    db.close()
  }
}

export async function savePending(owner: string, data: Pending, resume = false): Promise<boolean> {
  return transaction<boolean>('readwrite', (pending, progress, done) => {
    const current = progress.get(owner)
    current.onsuccess = () => {
      if (current.result) return done(false)
      pending.add(data, owner)
      progress.add({ key: data.state.key, entryId: null, uploaded: 0, total: data.state.photos.length, resume }, owner)
      done(true)
    }
  })
}

// 只读取进度，避免每次更新列表都把整批原图读进内存。
export function queuedItems(prefix: string) {
  return transaction<QueuedItem[]>('readonly', (_, progress, done) => {
    const rows: QueuedItem[] = []
    const request = progress.openCursor(IDBKeyRange.bound(prefix, prefix + '\uffff'))
    request.onsuccess = () => {
      const cursor = request.result
      if (!cursor) return done(rows)
      rows.push({ ...cursor.value, owner: String(cursor.key) })
      cursor.continue()
    }
  })
}

export function readPending(owner: string): Promise<Pending | null> {
  return transaction('readonly', (pending, progress, done) => {
    const item = pending.get(owner)
    const cursor = progress.get(owner)
    cursor.onsuccess = () => {
      const data: Pending | undefined = item.result
      const meta: Progress | undefined = cursor.result
      if (!data || !meta || meta.key !== data.state.key) return done(null)
      data.state.entryId = meta.entryId
      data.state.uploaded = meta.uploaded
      done(data)
    }
  })
}

export function updatePending(owner: string, state: Publication, remove = false, failure = ''): Promise<boolean> {
  const { key, entryId, uploaded } = state
  return transaction('readwrite', (pending, progress, done) => {
    const cursor = progress.get(owner)
    cursor.onsuccess = () => {
      const previous: Progress | undefined = cursor.result
      if (!previous || previous.key !== key) return done(false)
      if (remove) {
        pending.delete(owner)
        progress.delete(owner)
      } else if (uploaded >= previous.uploaded) {
        progress.put({ ...previous, key, entryId, uploaded, total: state.photos.length, failure }, owner)
      }
      done(true)
    }
  })
}
