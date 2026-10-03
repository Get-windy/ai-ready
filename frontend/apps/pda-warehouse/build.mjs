#!/usr/bin/env node
/**
 * 本 app 的构建入口（自包含：只依赖本文件夹 + 本 app 已安装的依赖）。
 *
 * 用法：pnpm build            （package.json 的 build 脚本会调它）
 *       node build.mjs        （等价）
 *
 * ## 为什么不是直接 `vite build`
 *
 * Windows 上 `vite build` 收尾时，esbuild 服务删除自己的临时文件**偶发被拒**：
 *   `[vite:esbuild-transpile] remove C:\...\Temp\esbuild-xxx: Access is denied.`
 * 该报错发生在**收尾**（dist 往往已经写全，可部署），但 exit 1 会打断构建脚本链路。
 * 诱因：杀软正在扫那个临时文件 / 上一次构建的句柄残留 / 多构建并行共用同一临时路径。
 *
 * 处置：把 TEMP/TMP/TMPDIR 指向**本 app 自己的** `.build-tmp/`（已 gitignore），
 * 让 esbuild 与 Node 都不再碰 %TEMP% 那个热点。构建结束后清理。
 *
 * 自包含约定（2026-10-03 用户口径）：每个 app 的依赖 / 构建 / 启动都落在自己的文件夹里，
 * 便于多端并行开发互不干扰 —— 因此本文件**不引用**仓库其它目录的任何脚本。
 */
import { mkdirSync, rmSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'

const APP_DIR = dirname(fileURLToPath(import.meta.url))
const TMP_DIR = join(APP_DIR, '.build-tmp')

rmSync(TMP_DIR, { recursive: true, force: true })
mkdirSync(TMP_DIR, { recursive: true })
console.log(`[build] app=${APP_DIR}  临时目录=${TMP_DIR}`)

const buildCmd = process.argv[2] || 'vite build'
const res = spawnSync(buildCmd, {
  cwd: APP_DIR,
  stdio: 'inherit',
  shell: true,
  env: { ...process.env, TEMP: TMP_DIR, TMP: TMP_DIR, TMPDIR: TMP_DIR },
})

rmSync(TMP_DIR, { recursive: true, force: true })
process.exit(res.status ?? 1)
