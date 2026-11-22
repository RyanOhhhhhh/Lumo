/**
 * 在浏览器里读 JPEG 的 EXIF GPS。
 *
 * 为什么要自己解：需求里「地点不手填」的第一优先级是「第一张照片自带拍摄地点」。
 * iPhone 默认存 HEIC，浏览器读不了 EXIF——那种情况交给后端 `/api/geo/photo`；
 * JPEG/大多数安卓照片走这里，不用把原图再传一遍。
 */

export interface PhotoGps {
  lat: number
  lng: number
}

const TAG_GPS_IFD = 0x8825
const TAG_LAT_REF = 1
const TAG_LAT = 2
const TAG_LNG_REF = 3
const TAG_LNG = 4

/** 只读前 256KB——EXIF 一定在文件头部，没必要整张读进内存。 */
export async function readExifGps(file: File): Promise<PhotoGps | null> {
  try {
    const head = await file.slice(0, 256 * 1024).arrayBuffer()
    return parseJpeg(head)
  } catch {
    return null
  }
}

function parseJpeg(buffer: ArrayBuffer): PhotoGps | null {
  const view = new DataView(buffer)
  if (view.byteLength < 4 || view.getUint16(0) !== 0xffd8) return null

  let offset = 2
  while (offset + 4 <= view.byteLength) {
    const marker = view.getUint16(offset)
    if ((marker & 0xff00) !== 0xff00) return null
    // 图像数据开始，后面不会再有 EXIF 了
    if (marker === 0xffda) return null
    const size = view.getUint16(offset + 2)
    if (size < 2) return null

    if (marker === 0xffe1) {
      const start = offset + 4
      // "Exif\0\0"
      if (start + 6 <= view.byteLength && view.getUint32(start) === 0x45786966) {
        return parseTiff(view, start + 6)
      }
    }
    offset += 2 + size
  }
  return null
}

function parseTiff(view: DataView, base: number): PhotoGps | null {
  if (base + 8 > view.byteLength) return null
  const byteOrder = view.getUint16(base)
  const little = byteOrder === 0x4949
  if (!little && byteOrder !== 0x4d4d) return null
  if (view.getUint16(base + 2, little) !== 42) return null

  const ifd0 = view.getUint32(base + 4, little)
  const gpsIfdRaw = findEntry(view, base + ifd0, base, little, TAG_GPS_IFD)
  if (gpsIfdRaw === null) return null
  // 值域里存的是相对 TIFF 头（base）的偏移，读 IFD 时要加回 base
  const gpsIfd = base + gpsIfdRaw

  const latRef = readAscii(view, base, gpsIfd, little, TAG_LAT_REF)
  const lngRef = readAscii(view, base, gpsIfd, little, TAG_LNG_REF)
  const latValues = readRationals(view, base, gpsIfd, little, TAG_LAT)
  const lngValues = readRationals(view, base, gpsIfd, little, TAG_LNG)
  if (!latValues || !lngValues) return null

  let lat = toDegrees(latValues)
  let lng = toDegrees(lngValues)
  if (latRef && latRef.toUpperCase().startsWith('S')) lat = -lat
  if (lngRef && lngRef.toUpperCase().startsWith('W')) lng = -lng
  if (!Number.isFinite(lat) || !Number.isFinite(lng)) return null
  if (Math.abs(lat) > 90 || Math.abs(lng) > 180) return null
  return { lat: Number(lat.toFixed(7)), lng: Number(lng.toFixed(7)) }
}

function entriesOf(view: DataView, ifdOffset: number, little: boolean): number {
  if (ifdOffset + 2 > view.byteLength) return 0
  return view.getUint16(ifdOffset, little)
}

/** 在 IFD 里找某个 tag，返回它的「值域偏移」（相对 TIFF 头）。 */
function findEntry(
  view: DataView,
  ifdOffset: number,
  base: number,
  little: boolean,
  tag: number
): number | null {
  const count = entriesOf(view, ifdOffset, little)
  for (let i = 0; i < count; i += 1) {
    const entry = ifdOffset + 2 + i * 12
    if (entry + 12 > view.byteLength) return null
    if (view.getUint16(entry, little) !== tag) continue
    const value = view.getUint32(entry + 8, little)
    // IFD 指针（type=LONG）就是一个绝对偏移；这里足够覆盖 GPS IFD 的情况
    const absolute = value + 0
    return absolute <= view.byteLength ? value : value
  }
  return null
}

function readAscii(
  view: DataView,
  base: number,
  ifdOffset: number,
  little: boolean,
  tag: number
): string | null {
  const count = entriesOf(view, ifdOffset, little)
  for (let i = 0; i < count; i += 1) {
    const entry = ifdOffset + 2 + i * 12
    if (entry + 12 > view.byteLength) return null
    if (view.getUint16(entry, little) !== tag) continue
    if (base + view.getUint32(entry + 8, little) >= view.byteLength) return null
    return String.fromCharCode(view.getUint8(base + view.getUint32(entry + 8, little)))
  }
  return null
}

/** GPS 度分秒：count=3 时值域放不下（12 字节），存的是数据区偏移。 */
function readRationals(
  view: DataView,
  base: number,
  ifdOffset: number,
  little: boolean,
  tag: number
): number[] | null {
  const count = entriesOf(view, ifdOffset, little)
  for (let i = 0; i < count; i += 1) {
    const entry = ifdOffset + 2 + i * 12
    if (entry + 12 > view.byteLength) return null
    if (view.getUint16(entry, little) !== tag) continue
    const type = view.getUint16(entry + 2, little)
    if (type !== 5) return null // RATIONAL
    const n = view.getUint32(entry + 4, little)
    const dataOffset = base + view.getUint32(entry + 8, little)
    const values: number[] = []
    for (let k = 0; k < Math.min(n, 3); k += 1) {
      const at = dataOffset + k * 8
      if (at + 8 > view.byteLength) return null
      const num = view.getUint32(at, little)
      const den = view.getUint32(at + 4, little)
      if (!den) return null
      values.push(num / den)
    }
    return values.length ? values : null
  }
  return null
}

function toDegrees(values: number[]): number {
  const [deg = 0, min = 0, sec = 0] = values
  return deg + min / 60 + sec / 3600
}
