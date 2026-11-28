/*
 * 留光 App 启动垫片（Capacitor 壳专用，构建时注入到 assets/public/index.html）
 *
 * 为什么需要它：Web 版的接口全是相对路径（fetch('/api/...')、<img src="/api/media/...">）。
 * 打进 APK 后页面 origin 是 https://localhost，相对路径会打到壳自己的本地资源，404。
 * 所以这里做两件事：
 *   1) 把 '/api/...' 改写成服务器绝对地址；
 *   2) 让改写后的请求优先走 WebView 自己的网络栈（和手机浏览器同一条），失败再退回 CapacitorHttp
 *      原生栈。两条路都需要后端放行壳的 origin（CORS 白名单里有 https://localhost）。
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
  // Capacitor 的桥里做了两件事：把真正的 WebView fetch 存进 window.CapacitorWebFetch，
  // 再把 window.fetch 换成「跨源请求走原生 HTTP（CapacitorHttp）」的版本。
  // 原生栈是 HttpURLConnection：部分移动网络（实测移动数据 + IPv6 回源）下 TCP 连不上服务器，
  // 会一直卡到超时——而 WebView 用的是和手机浏览器同一条网络栈，能连上（后端已放行壳的 origin）。
  // 所以优先 WebView 栈；它网络层失败（TypeError，含 CORS 被拒）时再退回原生栈兜底。
  var webViewFetch =
    typeof window.CapacitorWebFetch === 'function' ? window.CapacitorWebFetch.bind(window) : null
  var nativeFetch = typeof window.fetch === 'function' ? window.fetch.bind(window) : null

  // 网络层失败才好换栈重试；4xx/5xx 是正常响应，重试没有意义。
  function isNetworkError(err) {
    return err instanceof TypeError || (err && (err.name === 'NetworkError' || /Failed to fetch/i.test(err.message || '')))
  }

  // 只重试能重新发一次的 body（字符串 / FormData / URLSearchParams / 空）；
  // 流式 body 已被消费，重试会拿到空内容，直接放弃。
  function canRetry(init) {
    if (!init || init.body == null) return true
    var b = init.body
    return typeof b === 'string' || b instanceof FormData || b instanceof URLSearchParams
  }

  if (nativeFetch) {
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
      // 没有 WebView 栈可退，或者这个请求不方便重放，就走 Capacitor 换过的那个（原生栈）
      if (!webViewFetch || !canRetry(init)) return nativeFetch.call(this, input, init)
      return webViewFetch.call(this, input, init).catch(function (err) {
        if (!isNetworkError(err)) throw err
        console.warn('[liuguang] WebView 栈请求失败，改用原生栈重试：' + (err && err.message))
        return nativeFetch.call(this, input, init)
      }.bind(this))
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
