/**
 * 当天心情的小标签。
 *
 * 库里存的是**键**（`entries.mood`，如 `happy`），显示时才翻成「😄 开心」：
 * 这样以后改文案、换表情都不用动数据；老数据里如果有自由文字（这个字段
 * 早期是纯文本框），`moodView()` 会原样显示，不会变成空白。
 */
export interface Mood {
  key: string
  label: string
  emoji: string
}

/** 14 个高频心情，覆盖「好事 / 平稳 / 低落 / 火大」几类，选起来不用翻页 */
export const MOODS: Mood[] = [
  { key: 'happy', label: '开心', emoji: '😄' },
  { key: 'content', label: '满足', emoji: '😊' },
  { key: 'excited', label: '期待', emoji: '🤩' },
  { key: 'surprised', label: '惊喜', emoji: '😲' },
  { key: 'moved', label: '感动', emoji: '🥹' },
  { key: 'calm', label: '平静', emoji: '😌' },
  { key: 'relaxed', label: '放松', emoji: '🌿' },
  { key: 'focused', label: '专注', emoji: '🎯' },
  { key: 'tired', label: '疲惫', emoji: '😪' },
  { key: 'down', label: '有点丧', emoji: '😔' },
  { key: 'annoyed', label: '烦躁', emoji: '😤' },
  { key: 'angry', label: '生气', emoji: '😠' },
  { key: 'speechless', label: '无语', emoji: '😑' },
  { key: 'missing', label: '想念', emoji: '🥺' }
]

const BY_KEY = new Map(MOODS.map((mood) => [mood.key, mood]))

/** 把库里的值翻成可显示的东西；认不出的（早期自由文字）原样当标签用 */
export function moodView(raw: string | null | undefined): { emoji: string; label: string } | null {
  const value = (raw ?? '').trim()
  if (!value) return null
  const known = BY_KEY.get(value.toLowerCase())
  if (known) return { emoji: known.emoji, label: known.label }
  return { emoji: '', label: value }
}
