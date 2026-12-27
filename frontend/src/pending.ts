import type { Publication } from './publication'

// 当前重试和独立待发项使用不同的账号键。文件只写一次，进度单独更新。
export interface Pending {
  state: Publication
  when: string
  location: 'photo' | 'device' | 'map' | null
}
interface Progress { key: string; entryId: number | null; uploaded: number }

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

export async function savePending(owner: string, data: Pending): Promise<boolean> {
  return transaction<boolean>('readwrite', (pending, progress, done) => {
    const current = progress.get(owner)
    current.onsuccess = () => {
      if (current.result) return done(false)
      pending.add(data, owner)
      progress.add({ key: data.state.key, entryId: null, uploaded: 0 }, owner)
      done(true)
    }
  })
}

export function queuedKeys(prefix: string) {
  return transaction<string[]>('readonly', (_, progress, done) => {
    const request = progress.getAllKeys(IDBKeyRange.bound(prefix, prefix + '\uffff'))
    request.onsuccess = () => done(request.result.map(String))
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

export function updatePending(owner: string, state: Publication, remove = false): Promise<boolean> {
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
        progress.put({ key, entryId, uploaded }, owner)
      }
      done(true)
    }
  })
}
