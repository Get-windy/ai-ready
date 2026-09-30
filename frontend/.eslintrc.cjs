/**
 * 前端统一 ESLint 配置（2026-09-30 建立）
 *
 * 背景：此前只有 apps/pc-admin 有自己的 .eslintrc，其余 5 个 app 没有配置。
 * 根 package.json 的 `lint: eslint .` 在无生效配置的目录下会静默跳过 ——
 * 换句话说那 5 个端处于「无 lint」状态。
 *
 * 规则取「确定是缺陷、几乎不会误报」的最小集。存量代码体量很大，
 * 直接上 eslint:recommended / vue3-recommended 全集只会产出成千上万条风格噪音，
 * 结果必然是门禁被 continue-on-error 关掉 —— 那正是不想要的状态。
 * 需要更严时逐条加，并要求「先清理存量、再开门禁」。
 *
 * 各 app 目录下若有自己的 .eslintrc，按 ESLint 的就近原则优先，不会被本文件覆盖。
 */
module.exports = {
  root: true,
  env: { browser: true, es2022: true, node: true },
  parser: 'vue-eslint-parser',
  parserOptions: {
    parser: '@typescript-eslint/parser',
    ecmaVersion: 2022,
    sourceType: 'module',
  },
  plugins: ['@typescript-eslint'],
  rules: {
    // ── 一定是写错了 ──
    'no-dupe-keys': 'error',          // 对象字面量重复键（后者覆盖前者）
    'no-dupe-args': 'error',          // 函数重复形参
    'no-duplicate-case': 'error',     // switch 重复 case
    'no-unreachable': 'error',        // return 之后的死代码
    'no-unsafe-negation': 'error',    // !x in y 这类误写
    'no-self-assign': 'error',
    'no-self-compare': 'error',
    'no-obj-calls': 'error',          // 把 Math/JSON 当函数调用
    'no-sparse-arrays': 'error',
    'no-func-assign': 'error',
    'no-cond-assign': 'error',
    'no-empty-pattern': 'error',
    'no-redeclare': 'error',
    'use-isnan': 'error',
    'valid-typeof': 'error',
    'no-constant-condition': ['error', { checkLoops: false }],

    // ── 危险的运行时行为 ──
    'no-eval': 'error',
    'no-implied-eval': 'error',
    'no-new-func': 'error',
    eqeqeq: ['error', 'smart'],
  },
  ignorePatterns: [
    'dist', '**/dist',
    'node_modules', '**/node_modules',
    'coverage', 'playwright-report', 'test-results', 'tool-results',
    '*.cjs', '*.min.js',
    '_probe_*.js',
  ],
}
