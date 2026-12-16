// 从网页标志直接生成 Android 各密度资源。运行前在 frontend 安装依赖和 Chrome。
import { createRequire } from 'node:module'
import { readFile, writeFile } from 'node:fs/promises'

const root = new URL('../../', import.meta.url)
const { chromium } = createRequire(new URL('frontend/package.json', root))('playwright-core')
const mark = await readFile(new URL('frontend/public/mark.svg', root), 'utf8')
const foreground = mark.replace(/<rect [^>]*\/>/, '')
const round = mark.replace('rx="26"', 'rx="50"')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const page = await browser.newPage()
  for (const [dpi, scale] of Object.entries({ mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 })) {
    const dir = new URL('android/app/src/main/res/mipmap-' + dpi + '/', root)
    for (const [name, svg, dp, ratio] of [
      ['ic_launcher', mark, 48, 1],
      ['ic_launcher_round', round, 48, 1],
      ['ic_launcher_foreground', foreground, 108, 0.7]
    ]) {
      const png = await page.evaluate(async ({ svg, size, ratio }) => {
        const image = new Image()
        image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg)
        await image.decode()
        const canvas = document.createElement('canvas')
        canvas.width = canvas.height = size
        const inset = (1 - ratio) * size / 2
        canvas.getContext('2d').drawImage(image, inset, inset, size * ratio, size * ratio)
        return canvas.toDataURL().split(',')[1]
      }, { svg, size: dp * scale, ratio })
      await writeFile(new URL(name + '.png', dir), Buffer.from(png, 'base64'))
    }
  }
} finally {
  await browser.close()
}
