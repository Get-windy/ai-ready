# -*- coding: utf-8 -*-
"""
前端类型检查棘轮门禁（配合 .github/workflows/ci-optimized.yml 的 frontend-typecheck 作业）。

【为什么需要它】
frontend/apps/pc-admin 的 `vue-tsc --noEmit`（package.json 的 `typecheck` 脚本）是前端唯一的
类型门禁，但历史上**从未被任何 workflow 调用** ⇒ 类型错误一路累积到 411 个仍不可见。
而"必须 0 错误"在当时的存量状态下会立刻恒红（没人看 = 等于没有门禁），所以走棘轮：
  · 把**当前实测错误数**记进 frontend/typecheck-baseline.txt；
  · `error TS` 行数 > 基线 ⇒ exit 1（拦住新增类型错误）；
  · < 基线 ⇒ 通过，并提示"可以下调基线"（棘轮只减不增）。
2026-10-11：历史 29 条已全部修净，基线下调至 0 —— 现在是**零容忍**：
任何一条新增 `error TS` 都会让本门禁变红，拦截能力不降反升。

【为什么不能把崩溃当 0 错误】
vue-tsc 在默认堆下会 OOM（退出码 134 / `JavaScript heap out of memory`），
那是**跑不起来**、不是"没有类型错误"。所以这里显式区分（判据见 is_crash）：
  · 输出带 OOM/栈溢出/FATAL 标记，或出现 {0,1,2} 之外的退出码 ⇒ 判定为**崩溃**，exit 1；
  · 非零退出却**没有任何** `error TS` 诊断 ⇒ 判为配置/环境错误，同样 exit 1；
  · 只有真正跑完（有正常诊断输出）才拿 `error TS` 计数。
⚠️ 实测（2026-10-02）vue-tsc 2.x **发现类型错误时退出码就是 2**，所以 2 不能当崩溃。
（另注：`-Djacoco.skip=false` 那种"跳过了也算过"的坑在这里不存在 —— 崩溃直接失败。）

【用法】
  python tools/ci-frontend-typecheck.py                     # 跑 vue-tsc 并与基线比较
  python tools/ci-frontend-typecheck.py --count-only        # 只统计不比较（本地调试）
  python tools/ci-frontend-typecheck.py --baseline PATH     # 指定基线文件
  python tools/ci-frontend-typecheck.py --app-dir PATH      # 指定前端 app 目录
  python tools/ci-frontend-typecheck.py --timeout 3600      # 单次 vue-tsc 超时（秒）
退出码：0 = 错误数 <= 基线；1 = 超基线 / vue-tsc 崩溃 / 无法执行；2 = 脚本自身错误（基线缺失等）。
"""
import argparse
import io
import os
import re
import shutil
import subprocess
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_APP_DIR = os.path.join(ROOT, 'frontend', 'apps', 'pc-admin')
DEFAULT_BASELINE = os.path.join(ROOT, 'frontend', 'typecheck-baseline.txt')

# 崩溃标记：命中任一即视为"跑不起来"，绝不当成 0 错误。
CRASH_MARKERS = (
    'JavaScript heap out of memory',
    'Reached heap limit',
    'Maximum call stack size exceeded',
    'FATAL ERROR:',
)
ERROR_TS_RE = re.compile(r'error TS')
BASELINE_RE = re.compile(r'^\s*errors\s*=\s*(\d+)\s*$')


def resolve_vue_tsc(app_dir):
    """定位 vue-tsc 可执行文件：优先 app 自带的 node_modules/.bin，其次 monorepo 根，最后 npx。"""
    frontend = os.path.join(ROOT, 'frontend')
    candidates = [
        os.path.join(app_dir, 'node_modules', '.bin', 'vue-tsc'),
        os.path.join(frontend, 'node_modules', '.bin', 'vue-tsc'),
    ]
    if os.name == 'nt':
        candidates = [c + '.cmd' if not c.endswith('.cmd') else c for c in candidates] + candidates
    for c in candidates:
        if os.path.isfile(c):
            return [c, '--noEmit']
    # 兜底：npx 从 lockfile 已装好的依赖里找
    npx = shutil.which('npx')
    if npx:
        return [npx, '--no-install', 'vue-tsc', '--noEmit']
    return None


def run_typecheck(app_dir, timeout):
    """跑 vue-tsc，返回 (output, returncode)。找不到可执行文件返回 (None, None)。"""
    cmd = resolve_vue_tsc(app_dir)
    if cmd is None:
        return None, None
    env = dict(os.environ)
    # 本仓实测：默认堆下 vue-tsc 会 OOM，必须放大堆（CI 作业里也会再显式设一遍）。
    node_opts = env.get('NODE_OPTIONS', '')
    if 'max-old-space-size' not in node_opts:
        env['NODE_OPTIONS'] = (node_opts + ' --max-old-space-size=10240').strip()
    print(f'[typecheck] 执行：{" ".join(cmd)}  (cwd={app_dir})')
    print(f'[typecheck] NODE_OPTIONS={env["NODE_OPTIONS"]}')
    try:
        proc = subprocess.run(cmd, cwd=app_dir, env=env, timeout=timeout,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    except subprocess.TimeoutExpired:
        return f'TIMEOUT after {timeout}s', -999
    except OSError as e:
        return f'无法启动 vue-tsc: {e}', -998
    return proc.stdout.decode('utf-8', errors='replace'), proc.returncode


def count_errors(output):
    """按行统计 `error TS`（等价 `grep -c "error TS"`；一行多个诊断也只算一行）。"""
    return sum(1 for line in output.splitlines() if ERROR_TS_RE.search(line))


def is_crash(output, returncode):
    """判定"跑不起来"。⚠️ 只用退出码不够：本仓实测 vue-tsc 2.x **发现类型错误时退出码是 2**
    （`EXIT=2` + 历史 29 条 error TS），而 OOM 是 134 —— 所以退出码 2 不能当崩溃。
    真正的判据是"有非零退出、却拿不到任何诊断"以及内存/栈溢出标记。"""
    if returncode in (-999, -998):
        return True, '进程超时/无法启动'
    if any(m in output for m in CRASH_MARKERS):
        return True, '输出命中内存/栈溢出崩溃标记'
    if returncode not in (0, 1, 2):
        return True, f'vue-tsc 退出码异常 {returncode}（正常应为 0/1/2，134 多为 OOM）'
    if returncode != 0 and count_errors(output) == 0:
        return True, f'退出码 {returncode} 但无任何 `error TS` 诊断（配置/环境错误，非真实类型错误）'
    return False, ''


def rel(path):
    """相对仓库根的展示路径；跨盘符（本地传了 /tmp 之类）时退回绝对路径，别让打印把脚本搞崩。"""
    try:
        return os.path.relpath(path, ROOT).replace(os.sep, '/')
    except ValueError:
        return str(path).replace(os.sep, '/')


def load_baseline(path):
    if not os.path.isfile(path):
        return None
    for line in io.open(path, encoding='utf-8'):
        m = BASELINE_RE.match(line)
        if m:
            return int(m.group(1))
    return None


def emit_summary(text):
    path = os.environ.get('GITHUB_STEP_SUMMARY')
    if path:
        try:
            with io.open(path, 'a', encoding='utf-8') as f:
                f.write(text + '\n')
        except OSError:
            pass


def main():
    ap = argparse.ArgumentParser(description='前端 vue-tsc 类型错误棘轮门禁')
    ap.add_argument('--app-dir', default=DEFAULT_APP_DIR, help='前端 app 目录（默认 frontend/apps/pc-admin）')
    ap.add_argument('--baseline', default=DEFAULT_BASELINE, help='基线文件路径')
    ap.add_argument('--count-only', action='store_true', help='只统计并打印，不与基线比较')
    ap.add_argument('--timeout', type=int, default=3600, help='vue-tsc 超时秒数')
    args = ap.parse_args()

    baseline = load_baseline(args.baseline)
    if baseline is None and not args.count_only:
        print(f'脚本异常：基线文件缺失或格式不对：{args.baseline}'
              f'（应为一行 `errors = <整数>`）', file=sys.stderr)
        return 2

    output, returncode = run_typecheck(args.app_dir, args.timeout)
    if output is None:
        print('无法定位 vue-tsc：请先在 frontend 目录执行 `pnpm install --frozen-lockfile`，'
              '或在 app 目录装好依赖。', file=sys.stderr)
        return 1

    # 把原始输出原样打出来（CI 日志/本地排查都需要），便于核对计数口径。
    print(output if output.strip() else '(vue-tsc 无输出)')

    crashed, why = is_crash(output, returncode)
    if crashed:
        print(f'\n❌ vue-tsc 未能正常跑完（{why}，退出码 {returncode}）—— 这**不是** 0 错误，判定失败。',
              file=sys.stderr)
        emit_summary(f'### Frontend Typecheck\n\n❌ vue-tsc 崩溃：{why}（退出码 {returncode}）')
        return 1

    errors = count_errors(output)
    print(f'\n[typecheck] `error TS` 错误行数 = {errors}')

    if args.count_only:
        emit_summary(f'### Frontend Typecheck\n\n当前类型错误数：**{errors}**（--count-only，未比较基线）')
        return 0

    if errors > baseline:
        print(f'❌ 类型错误 {errors} 个 > 基线 {baseline} 个 —— 禁止新增类型错误。', file=sys.stderr)
        print(f'   请修复后重跑：python tools/ci-frontend-typecheck.py', file=sys.stderr)
        print(f'   基线文件：{rel(args.baseline)}', file=sys.stderr)
        emit_summary(f'### Frontend Typecheck\n\n❌ 类型错误 **{errors}** > 基线 {baseline}（新增了类型错误）')
        return 1

    if errors < baseline:
        print(f'✅ 类型错误 {errors} 个 < 基线 {baseline} 个 —— 通过。')
        print(f'🧹 已低于基线，可以把基线下调到 {errors}：'
              f'修改 {rel(args.baseline)} 里的 `errors = {baseline}` '
              f'→ `errors = {errors}`（棘轮只减不增）。')
        emit_summary(f'### Frontend Typecheck\n\n✅ 类型错误 {errors} < 基线 {baseline}，可下调基线至 {errors}')
        return 0

    print(f'✅ 类型错误 {errors} 个 = 基线 {baseline} 个 —— 通过（无新增）。')
    emit_summary(f'### Frontend Typecheck\n\n✅ 类型错误 {errors} = 基线 {baseline}，无新增')
    return 0


if __name__ == '__main__':
    sys.exit(main())
