#!/usr/bin/env node
/**
 * 单 app 构建包装器：把构建期的临时目录**钉在仓库内**，绕开 %TEMP% 上偶发的
 * `[vite:esbuild-transpile] remove C:\...\Temp\esbuild-xxx: Access is denied.`
 *
 * ## 为什么要它（2026-10-03 实踩）
 *
 * 现象：`pnpm build` 跑到最后报上面那句、整轮 exit 1；但产物其实**是完整的**
 * （index.html 引用的 chunk 全都在）——失败点在 **esbuild 服务退出时清理自己的临时文件**，
 * 不是编译失败。偶发，重试常常就过。
 *
 * 已知诱因（按常见度）：① 杀软/Defender 正在扫那个临时文件 ⇒ 删除被拒；
 * ② 上一次构建残留的句柄/孤儿进程还占着同名文件（临时文件名是按构建参数算的，会重复）。
 *
 * 处置：让 esbuild（以及 Node）用**仓库内**的 `.build-tmp/` 而不是 `%TEMP%` ——
 * 该目录既不在系统扫描热点上，也可由构建自己清理。Node 与 esbuild 都按 TMP/TEMP 找临时目录。
 *
 * 用法：
 *   node scripts/build-app.mjs <app目录名>        # 例：node scripts/build-app.mjs pc-admin
 *   （package.json 里的 build:pc / build:mobile 等已封装好，一般不用手敲）
 */
import { existsSync, mkdirSync, rmSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'

const HERE = dirname(fileURLToPath(import.meta.url))
const FRONTEND = resolve(HERE, '..')
const app = process.argv[2]

if (!app) {
  console.error('用法: node scripts/build-app.mjs <app目录名>（如 pc-admin）')
  process.exit(2)
}

const appDir = join(FRONTEND, 'apps', app)
if (!existsSync(appDir)) {
  console.error(`找不到应用目录: ${appDir}`)
  process.exit(2)
}

// 构建期临时目录放在仓库内（.build-tmp/ 已在 .gitignore 里）
const tmpDir = join(FRONTEND, '.build-tmp')
rmSync(tmpDir, { recursive: true, force: true })
mkdirSync(tmpDir, { recursive: true })

console.log(`[build-app] app=${app}  临时目录=${tmpDir}`)

const res = spawnSync('pnpm', ['run', 'build:raw'], {
  cwd: appDir,
  stdio: 'inherit',
  shell: true,
  env: {
    ...process.env,
    TEMP: tmpDir,
    TMP: tmpDir,
    TMPDIR: tmpDir,
  },
})

rmSync(tmpDir, { recursive: true, force: true })
process.exit(res.status ?? 1)
