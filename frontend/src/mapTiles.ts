/**
 * 地图底图与坐标显示的统一入口。
 *
 * 高德瓦片是 GCJ-02，OpenStreetMap 是 WGS84。库里只存 WGS84，
 * 所以「显示前转一次、点选后转回来」这件事只在这里定义，MapView 和 MapPicker 共用。
 */
import { gcj02ToWgs84, wgs84ToGcj02 } from './geo'

/** 想换底图就改这一行：false = OpenStreetMap（WGS84，国内加载慢）。 */
const USE_AMAP = true

export const TILE_URL = USE_AMAP
  ? 'https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}'
  : 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'

export const TILE_ATTR = USE_AMAP ? '© 高德地图' : '© OpenStreetMap'

export const TILE_OPTIONS = {
  subdomains: ['1', '2', '3', '4'],
  attribution: TILE_ATTR,
  maxZoom: 18
}

/** WGS84 -> 底图坐标系，给 Leaflet 用 [lat, lng] */
export function toDisplay(lat: number, lng: number): [number, number] {
  if (!USE_AMAP) return [lat, lng]
  const [gcjLng, gcjLat] = wgs84ToGcj02(lng, lat)
  return [gcjLat, gcjLng]
}

/** 底图坐标系 -> WGS84，地图上点选之后入库前调用 */
export function fromDisplay(lat: number, lng: number): { lat: number; lng: number } {
  if (!USE_AMAP) return { lat, lng }
  const [rawLng, rawLat] = gcj02ToWgs84(lng, lat)
  return { lat: Number(rawLat.toFixed(7)), lng: Number(rawLng.toFixed(7)) }
}
