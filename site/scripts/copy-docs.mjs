import { cpSync, existsSync, mkdirSync, readdirSync, rmSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const docsSource = resolve(here, '../../docs')
const target = resolve(here, '../public/docs')
if (!existsSync(docsSource)) {
  console.warn('docs directory not found:', docsSource)
  process.exit(0)
}
rmSync(target, { recursive: true, force: true })
mkdirSync(target, { recursive: true })
let count = 0
for (const file of readdirSync(docsSource)) {
  if (file.endsWith('.pdf')) {
    cpSync(join(docsSource, file), join(target, file))
    count++
  }
}
console.log(`Copied ${count} PDF documents to public/docs`)
