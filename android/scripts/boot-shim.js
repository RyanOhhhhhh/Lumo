/*
 * 留光 App 启动垫片（Capacitor 壳专用，构建时注入到 assets/public/index.html）
 *
 * 为什么需要它：Web 版的接口全是相对路径（fetch('/api/...')、<img src="/api/media/...">）。
 * 打进 APK 后页面 origin 是 https://localhost，相对路径会打到壳自己的本地资源，404。
 * 后端也不允许这个 origin 跨源（CORS 只放行 5173 开发端口），所以这里做两件事：
 *   1) 把 '/api/...' 改写成服务器绝对地址；
 *   2) 因为开了 CapacitorHttp，改写后的请求由原生 HTTP 发出，绕过 CORS，并自动带 Authorization。
 *
 * 只改写 '/api/' 开头的路径，静态资源（/assets/...）保持原样，避免壳自己 404。
 * 不要改 frontend/ 源码：这个文件和外层注入脚本都属于 android/ 目录。
 */
(function () {
  'use strict'

  // 服务器地址：inject-assets.mjs 构建时替换占位符；没替换就用生产地址。
  var SERVER = '__LUMO_SERVER__'
  if (SERVER.indexOf('__LUMO') === 0) SERVER = 'https://n100.tiantianyaoheshui.cn'
  SERVER = SERVER.replace(/\/+$/, '')

  // 只有后端路径需要出壳；/assets/ 等本地静态资源必须保持相对。
  var API_PREFIX = '/api/'

  function rewrite(url) {
    if (typeof url !== 'string' || url.length === 0) return url
    // 已经是别的绝对地址，原样返回
    if (/^(https?:|blob:|data:|file:|wss?:)/i.test(url)) {
      // 但指向壳自己 origin 的绝对地址仍要换成服务器
      var origin = window.location.origin
      if (url.indexOf(origin + '/') === 0 || url === origin) {
        return SERVER + url.slice(origin.length)
      }
      return url
    }
    if (url.charAt(0) !== '/') return url
    if (url.indexOf(API_PREFIX) !== 0) return url
    return SERVER + url
  }

  // ---- fetch ----
  var rawFetch = window.fetch
  if (typeof rawFetch === 'function') {
    window.fetch = function (input, init) {
      try {
        if (typeof input === 'string' || input instanceof URL) {
          input = rewrite(String(input))
        } else if (input && typeof input.url === 'string') {
          var next = rewrite(input.url)
          if (next !== input.url) input = new Request(next, input)
        }
      } catch (e) {
        // 改写失败就按原样发，让错误暴露在控制台而不是吞掉
        console.warn('[liuguang] fetch 改写失败', e)
      }
      return rawFetch.call(this, input, init)
    }
  }

  // ---- XMLHttpRequest ----
  if (typeof XMLHttpRequest === 'function') {
    var rawOpen = XMLHttpRequest.prototype.open
    XMLHttpRequest.prototype.open = function (method, url) {
      try {
        arguments[1] = rewrite(String(url))
      } catch (e) {
        console.warn('[liuguang] xhr 改写失败', e)
      }
      return rawOpen.apply(this, arguments)
    }
  }

  // ---- <img src> 等，Vue 是走属性赋值的，直接拦 setter 比 MutationObserver 早 ----
  function patchSrcCtor(ctor) {
    if (!ctor || !ctor.prototype) return
    var desc = Object.getOwnPropertyDescriptor(ctor.prototype, 'src')
    if (!desc || !desc.set || !desc.configurable) return
    Object.defineProperty(ctor.prototype, 'src', {
      configurable: true,
      enumerable: desc.enumerable,
      get: desc.get,
      set: function (value) {
        try {
          return desc.set.call(this, rewrite(String(value)))
        } catch (e) {
          return desc.set.call(this, value)
        }
      }
    })
  }
  patchSrcCtor(window.HTMLImageElement)
  patchSrcCtor(window.HTMLMediaElement) // video/audio 以后可能会用

  // ---- setAttribute('src' | 'href', '/api/...') ----
  if (window.Element && Element.prototype.setAttribute) {
    var rawSetAttribute = Element.prototype.setAttribute
    Element.prototype.setAttribute = function (name, value) {
      try {
        var key = String(name).toLowerCase()
        if (key === 'src' || key === 'href' || key === 'poster') {
          value = rewrite(String(value))
        }
      } catch (e) {
        console.warn('[liuguang] setAttribute 改写失败', e)
      }
      return rawSetAttribute.call(this, name, value)
    }
  }

  // 方便排查：App 里可以 console.log(window.__LUMO_SERVER__) 看当前指向
  window.__LUMO_SERVER__ = SERVER
})()
