// Writes the page, script, styles, fonts and licenses into the folder given as the only argument. Run it with build.sh.
import { copyFileSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { build, transform } from 'esbuild'

const here = dirname(fileURLToPath(import.meta.url))
const output = process.argv[2]
const modules = join(here, 'node_modules')
const katex = join(modules, 'katex/dist')
// The web view that comes with Android 10. Phones usually have a much newer one.
const target = 'chrome74'
mkdirSync(join(output, 'fonts'), { recursive: true })

const { metafile } = await build({
  absWorkingDir: here,
  entryPoints: ['src/main.js'],
  outfile: join(output, 'markdown.js'),
  bundle: true,
  minify: true,
  format: 'iife',
  globalName: 'MiniMarkdown',
  target,
  // texmath requires the CommonJS build, which would be a second copy.
  alias: { katex: join(katex, 'katex.mjs') },
  legalComments: 'none',
  metafile: true,
  logLevel: 'warning',
})

const katexCss = readFileSync(join(katex, 'katex.css'), 'utf8')
  .replace(/,\s*url\([^)]*\.(?:woff|ttf)\)\s*format\("[^"]*"\)/g, '')
const css = katexCss + readFileSync(join(here, 'src/style.css'), 'utf8')
writeFileSync(join(output, 'markdown.css'), (await transform(css, { loader: 'css', minify: true, target })).code)
for (const [, font] of katexCss.matchAll(/url\(fonts\/([^)]+)\)/g)) {
  copyFileSync(join(katex, 'fonts', font), join(output, 'fonts', font))
}

copyFileSync(join(here, 'src/index.html'), join(output, 'index.html'))

const names = new Set(Object.keys(metafile.inputs)
  .map((path) => /^node_modules\/((?:@[^/]+\/)?[^/]+)\//.exec(path)?.[1]).filter(Boolean))
const licenses = [...names].sort().map((name) => {
  const folder = join(modules, name)
  const { version } = JSON.parse(readFileSync(join(folder, 'package.json'), 'utf8'))
  const file = readdirSync(folder).sort().find((entry) => /^licen[cs]e/i.test(entry))
  if (!file) throw new Error(`${name} has no license file`)
  const text = readFileSync(join(folder, file), 'utf8').replace(/\r\n/g, '\n').trim()
  return `${name} ${version}\n\n${text}\n`
})
writeFileSync(join(output, 'LICENSES.txt'), licenses.join(`\n${'-'.repeat(80)}\n\n`))
