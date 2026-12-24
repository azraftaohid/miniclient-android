// The functions that the app calls through evaluateJavascript.
import { toHtml } from './renderer.js'

const content = document.getElementById('content')
const scroller = document.scrollingElement || document.documentElement
const scrollRange = () => Math.max(0, scroller.scrollHeight - window.innerHeight)

/** Shows `text`. `baseUrl` is the document's address on its server, and `position` how far to scroll, from 0 to 1. */
export function render(text, { baseUrl = '', theme = 'light', position = 0 } = {}) {
  setTheme(theme)
  content.innerHTML = toHtml(text, baseUrl)
  window.scrollTo(0, position * scrollRange())
  return true
}

export function setTheme(theme) {
  document.documentElement.dataset.theme = theme === 'dark' ? 'dark' : 'light'
}

/** How far the page is scrolled, from 0 to 1. */
export function position() {
  const range = scrollRange()
  return range > 0 ? Math.min(1, Math.max(0, window.scrollY / range)) : 0
}

/** Asks the app again for every image that is not shown. */
export function reloadImages() {
  for (const image of content.querySelectorAll('img')) {
    if (image.naturalWidth > 0) continue
    if (!image.dataset.src) image.dataset.src = image.src
    image.src = image.dataset.src + '&retry=1'
  }
}

document.addEventListener('click', (event) => {
  const link = event.target instanceof Element && event.target.closest('a[href]')
  const href = link && link.getAttribute('href')
  if (!href || !href.startsWith('#')) return
  event.preventDefault()
  const id = decode(href.slice(1))
  const target = document.getElementById(id) || document.getElementById(id.toLowerCase())
  if (target) target.scrollIntoView({ behavior: 'smooth', block: 'start' })
  else if (id === '' || id.toLowerCase() === 'top') window.scrollTo({ top: 0, behavior: 'smooth' })
})

function decode(text) {
  try {
    return decodeURIComponent(text)
  } catch (_) {
    return text
  }
}
