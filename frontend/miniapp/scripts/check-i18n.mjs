import fs from 'fs'
const root = new URL('../src/', import.meta.url).pathname
// 多语言检查：代码里用到的键（含动态前缀 'a.b.' + x）在 zh / en 都存在，且两份结构一致；不一致退出码 1。
// 泰文 th 不再要求补全（用户决定：界面最多中文 + 英文），缺键运行时回退英文，这里只打印不报错
const load = async (f) => (await import(root + 'locale/' + f + '.ts')).default
const keys = new Set()
const walk = (d) => fs.readdirSync(d, { withFileTypes: true }).forEach((e) => {
  const p = d + '/' + e.name
  if (e.isDirectory()) walk(p)
  else if (/\.(vue|ts)$/.test(e.name)) {
    const src = fs.readFileSync(p, 'utf8')
    for (const m of src.matchAll(/\bt\('([a-zA-Z.]+)'/g)) keys.add(m[1])
    // 错误码映射表（utils/errors.ts）里以字符串给出的键
    for (const m of src.matchAll(/: '((?:errors|extension)\.[a-zA-Z]+)'/g)) keys.add(m[1])
  }
})
walk(root.slice(0, -1))
const flat = (o, p = '') => Object.entries(o).flatMap(([k, v]) => (typeof v === 'string' ? [p + k] : flat(v, p + k + '.')))
const z = new Set(flat(await load('zh')))
for (const l of ['zh', 'en', 'th']) {
  const f = new Set(flat(await load(l)))
  const missing = [...keys].filter((k) => (k.endsWith('.') ? ![...f].some((x) => x.startsWith(k)) : !f.has(k)))
  if (l !== 'th' && (missing.length || f.size !== z.size)) process.exitCode = 1
  console.log(l, f.size, 'missing', missing, 'diff', [...z].filter((k) => !f.has(k)), [...f].filter((k) => !z.has(k)))
}
