import { writeFileSync, existsSync, mkdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const dist = resolve(here, '../dist')
if (!existsSync(dist)) mkdirSync(dist, { recursive: true })
writeFileSync(resolve(dist, '.nojekyll'), '')
console.log('Wrote dist/.nojekyll')
