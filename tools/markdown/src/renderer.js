// Turns Markdown into HTML like miniserve does (src/viewers.rs), without touching the page.
import hljs from 'highlight.js/lib/common'
import cmake from 'highlight.js/lib/languages/cmake'
import dart from 'highlight.js/lib/languages/dart'
import dockerfile from 'highlight.js/lib/languages/dockerfile'
import haskell from 'highlight.js/lib/languages/haskell'
import latex from 'highlight.js/lib/languages/latex'
import nginx from 'highlight.js/lib/languages/nginx'
import nix from 'highlight.js/lib/languages/nix'
import powershell from 'highlight.js/lib/languages/powershell'
import protobuf from 'highlight.js/lib/languages/protobuf'
import scala from 'highlight.js/lib/languages/scala'
import katex from 'katex'
import MarkdownIt from 'markdown-it'
import footnote from 'markdown-it-footnote'
import taskLists from 'markdown-it-task-lists'
import texmath from 'markdown-it-texmath'

const ORIGIN = 'https://miniclient.invalid'
/** Coloring longer blocks would take too long. */
const MAX_HIGHLIGHT_LENGTH = 100000

Object.entries({ cmake, dart, dockerfile, haskell, latex, nginx, nix, powershell, protobuf, scala })
  .forEach(([name, language]) => hljs.registerLanguage(name, language))
hljs.registerAliases(['proto'], { languageName: 'protobuf' })
hljs.registerAliases(['fish'], { languageName: 'bash' })

const md = new MarkdownIt({ html: true, linkify: true, highlight })
// Every address is rewritten below, which makes all of them harmless. The app then says what it refuses.
md.validateLink = () => true

function highlight(code, language) {
  if (!hljs.getLanguage(language) || code.length > MAX_HIGHLIGHT_LENGTH) return ''
  return hljs.highlight(code, { language, ignoreIllegals: true }).value
}

// Links in plain text: http://, https://, ftp://, www. and e-mail addresses, but not every word with a dot.
md.linkify.set({ fuzzyLink: false, fuzzyEmail: true })
md.linkify.add('//', null)
md.linkify.add('www.', {
  validate(text, position, self) {
    const pattern = self.re.get_http_validator()
    pattern.lastIndex = 0
    const match = pattern.exec('//' + text.slice(position))
    return match ? match[0].length - 2 : 0
  },
  normalize(match) {
    match.url = 'http://' + match.url
  },
})

// Math. texmath finds the formulas. Equation numbers are left out, because miniserve has none and they would
// swallow a paragraph in brackets after a formula. Math code blocks are handled as code blocks below.
const { dollars, brackets, gitlab } = texmath.rules
const withoutNumbers = (rules) => rules.filter((rule) => rule.name === 'math_block')
dollars.block = withoutNumbers(dollars.block)
brackets.block = withoutNumbers(brackets.block)
// Inside a paragraph, texmath knows \(…\) but not \[…\].
brackets.inline.push({ name: 'math_inline_double', rex: /\\\[([\s\S]+?)\\\]/gy, tag: '\\[', tmpl: '' })
gitlab.block = []

const originalBlock = texmath.block
texmath.block = (rule) => {
  const parse = originalBlock(rule)
  return (state, startLine, endLine, silent) => {
    // texmath would drop the text after a formula, and read past the end of a list or quote. The formula then
    // belongs to a paragraph.
    const start = state.bMarks[startLine] + state.tShift[startLine]
    if (!state.src.startsWith(rule.tag, start)) return false
    rule.rex.lastIndex = start
    if (!rule.rex.test(state.src)) return false
    const end = rule.rex.lastIndex
    let line = startLine
    while (line < endLine && state.eMarks[line] < end) line++
    if (line >= endLine || state.src.slice(end, state.eMarks[line]).trim()) return false
    return parse(state, startLine, endLine, silent)
  }
}

// The first match wins, so $`…`$ has to come before $…$.
md.use(texmath, { engine: katex, delimiters: ['gitlab', 'brackets', 'dollars'] })
md.use(footnote)
md.use(taskLists)

function renderMath(tex, displayMode) {
  let html
  try {
    html = katex.renderToString(tex, {
      displayMode, throwOnError: false, trust: false, strict: 'ignore', maxSize: 50, maxExpand: 1000,
    })
  } catch (_) {
    html = `<code>${md.utils.escapeHtml(tex)}</code>`
  }
  return displayMode ? `<span class="math-block">${html}</span>` : html
}
md.renderer.rules.math_inline = (tokens, index) => renderMath(tokens[index].content, false)
md.renderer.rules.math_inline_double = (tokens, index) => renderMath(tokens[index].content, true)
md.renderer.rules.math_block = (tokens, index) => renderMath(tokens[index].content, true) + '\n'

const originalFence = md.renderer.rules.fence
md.renderer.rules.fence = (tokens, index, options, env, self) =>
  tokens[index].info.trim().split(/\s/)[0] === 'math'
    ? renderMath(tokens[index].content, true) + '\n'
    : originalFence(tokens, index, options, env, self)

// Raw HTML is removed, except line breaks (is_br_tag in miniserve).
const isLineBreak = (html) => /^<\s*br(?:[/\s][\s\S]*)?>$/i.test(html.trim())
// The task list plugin adds its checkboxes as raw HTML, after the document's own is gone.
const isCheckbox = (html) => /^<input class="task-list-item-checkbox"(?: checked="")? disabled="" type="checkbox">$/.test(html)

// Registered last, so it runs before the plugins that come after `inline`.
md.core.ruler.after('inline', 'remove_html', (state) => {
  for (const token of state.tokens) if (token.children) token.children = withoutHtml(token.children, state)
})
function withoutHtml(tokens, state) {
  return tokens.filter((token) => token.type !== 'html_inline' || isLineBreak(token.content)).map((token) => {
    if (token.children) token.children = withoutHtml(token.children, state)
    return token.type === 'html_inline' ? new state.Token('hardbreak', 'br', 0) : token
  })
}
md.renderer.rules.html_inline = (tokens, index) => (isCheckbox(tokens[index].content) ? tokens[index].content : '')
md.renderer.rules.html_block = (tokens, index) => (isLineBreak(tokens[index].content) ? '<br>\n' : '')

md.core.ruler.push('addresses_and_headings', (state) => {
  const usedIds = new Set(['content'])
  state.tokens.forEach((token, index) => {
    if (token.type === 'heading_open') token.attrSet('id', headingId(plainText(state.tokens[index + 1]), usedIds))
    rewriteAddresses(token, state.env.baseUrl)
  })
})

function plainText(token) {
  if (!token.children) return token.type === 'image' || token.content ? token.content : ''
  return token.children.map(plainText).join('')
}

/** The same IDs as on GitHub. Footnotes use `fn1` and `fnref1`. */
function headingId(text, usedIds) {
  const slug = text.trim().toLowerCase().replace(/[^\p{L}\p{M}\p{N}\p{Pc}\- ]/gu, '').replace(/ /g, '-') || 'section'
  let id = slug
  for (let number = 1; usedIds.has(id) || /^fn(?:ref)?\d+$/.test(id); number++) id = `${slug}-${number}`
  usedIds.add(id)
  return id
}

function rewriteAddresses(token, baseUrl) {
  if (token.type === 'image') token.attrSet('src', `${ORIGIN}/img?u=${encode(resolve(token.attrGet('src'), baseUrl))}`)
  if (token.type === 'link_open') token.attrSet('href', linkTarget(token.attrGet('href'), baseUrl))
  if (token.children) token.children.forEach((child) => rewriteAddresses(child, baseUrl))
}

function linkTarget(href, baseUrl) {
  if (href.startsWith('#')) return href
  const target = resolve(href, baseUrl)
  const hash = target.indexOf('#')
  if (hash >= 0 && baseUrl && target.slice(0, hash) === resolve('', baseUrl)) return target.slice(hash)
  return `${ORIGIN}/link?u=${encode(target)}`
}

/** Returns the address as it is if there is nothing to resolve it against. */
function resolve(address, baseUrl) {
  try {
    return (baseUrl ? new URL(address, baseUrl) : new URL(address)).href
  } catch (_) {
    return address
  }
}

function encode(address) {
  try {
    return encodeURIComponent(address)
  } catch (_) {
    // Half of a surrogate pair cannot be encoded.
    return ''
  }
}

export const toHtml = (text, baseUrl) => md.render(text, { baseUrl })
