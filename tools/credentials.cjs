/* 统一读取本地真实凭据：环境变量优先，其次 tools/.secrets.local.json（已 gitignore，不入库）。
 *
 * 用法：
 *   const { cred } = require('./credentials.cjs')
 *   const user = cred('ql361', 'username', 'QL361_USER')
 *   const pwd  = cred('ql361', 'password', 'QL361_PWD')
 *
 * section 取值：erp（本系统租户超管）、ql361（对标系统账号）。
 */
const fs = require('fs')
const path = require('path')

const FILE = path.join(__dirname, '.secrets.local.json')
let cache = null

function load() {
  if (!cache) {
    cache = fs.existsSync(FILE) ? JSON.parse(fs.readFileSync(FILE, 'utf-8')) : {}
  }
  return cache
}

function cred(section, key, env) {
  if (env && process.env[env]) return process.env[env]
  const value = (load()[section] || {})[key]
  if (!value) {
    throw new Error(`缺少凭据 ${section}.${key}：请设置环境变量 ${env || '(未指定)'}，或在 ${FILE} 中补充该字段`)
  }
  return value
}

module.exports = { cred }
