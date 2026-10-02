# -*- coding: utf-8 -*-
"""
CI 测试分区 + 「已知红」登记清单门禁（配合 .github/workflows/automated-tests.yml）。

【为什么要它】
本仓**一个 JUnit `@Tag` 都没有**（历史事实），所以没法用 `-Dgroups=` 切分单元/集成；
而 `unit-tests` 作业没有 PG/Redis services，裸跑全量 `./mvnw test` 的结果是：
  · 需要 Spring 容器/数据库的测试必然报错（无 datasource、找不到 @SpringBootConfiguration）；
  · 大量存量 Mockito 单测因为 MP 内部实现（`baseMapper can not be null` /
    `can not find lambda cache`）也是红的。
⇒ 门禁要么"恒过"（什么都不拦），要么"恒红"（没人看）。这里用两条规则拆开：

  ① **按能不能脱离 Spring 容器运行**分区（自动识别，不靠人工维护名单）：
     带 @SpringBootTest / @Testcontainers / @DataJpaTest / @WebMvcTest / @MybatisPlusTest
     或类名以 IntegrationTest / IT / ApplicationTests 结尾的 ⇒ 集成测试，归 integration 作业；
     其余 ⇒ 单元测试，归 unit 作业（无库也能跑）。
  ② **存量红测试显式登记**在 backend/ci/known-red-tests.txt：每条注明审计来源、
     失败模式、负责人待办；两个作业都把它们排除掉，**不静默**（清单本身要过棘轮）。

【棘轮】backend/ci/known-red-tests.ratchet 保存"上次已批准"的模式集合：
  登记清单必须是它的**子集** —— 想往清单里加一条，必须同时改 ratchet 文件，
  于是"新增已知红"变成一次显式、可评审的改动，而不是随手塞进去让门禁变绿。
  清单条目比 ratchet 少 ⇒ 只是提示"可以删 ratchet 里的行了"（棘轮只减不增）。

【用法】
  python tools/ci-test-partition.py                          # 打印分区概览
  python tools/ci-test-partition.py --check-registry          # 门禁：清单/棘轮校验
  python tools/ci-test-partition.py --emit unit-excludes      # -Dtest= 的排除串（单元作业）
  python tools/ci-test-partition.py --emit integration-includes
  python tools/ci-test-partition.py --emit integration-excludes
  python tools/ci-test-partition.py --emit unit-excludes --gh-output "$GITHUB_OUTPUT"
退出码：0 = 通过；1 = 门禁违规（棘轮/字段缺失/分类不符）；2 = 脚本自身失败。
"""
import argparse
import fnmatch
import io
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(ROOT, 'backend')
REGISTRY = os.path.join(BACKEND, 'ci', 'known-red-tests.txt')
RATCHET = os.path.join(BACKEND, 'ci', 'known-red-tests.ratchet')

# 判定"需要 Spring 容器 / 数据库 / 容器运行时"的注解。命中任一 ⇒ 集成测试。
#
# ⚠️ **主要判据只认注解，不认类名**：本仓有 `PurchaseIntegrationTest` 这种**名字带
# Integration 其实是纯 Mockito 单测**的类（无 @SpringBootTest、无 @Autowired）——
# 按名字分区会把它塞进 integration 作业、在 unit 作业里被排除，白白少跑一个真单测。
# 名字只在"同时出现 @Autowired"时作为兜底（真正的集成测试几乎都有依赖注入）。
INTEGRATION_ANNOS = (
    '@SpringBootTest', '@Testcontainers', '@DataJpaTest', '@MybatisPlusTest',
    '@WebMvcTest', '@WebFluxTest', '@JdbcTest', '@SpringExtension',
    '@ContextConfiguration', '@AutoConfigureMockMvc',
)
# 命名兜底（只在同时有 @Autowired 时生效）
INTEGRATION_SUFFIXES = ('IntegrationTest', 'IT', 'ApplicationTests')

PKG_RE = re.compile(r'^\s*package\s+([\w.]+)\s*;', re.M)
CLASS_RE = re.compile(r'^\s*(?:public\s+|final\s+|abstract\s+)*(class|interface|enum|record)\s+(\w+)', re.M)
TEST_ANNO_RE = re.compile(r'@(Test|ParameterizedTest|RepeatedTest|TestFactory)\b')


def strip_comments(src):
    """剥行注释与块注释（等长空白替换）。不剥字符串，但测试里的字符串很少含注解字样。"""
    src = re.sub(r'/\*.*?\*/', lambda m: re.sub(r'[^\n]', ' ', m.group(0)), src, flags=re.S)
    return re.sub(r'//[^\n]*', '', src)


# 抽象测试基类（不是可执行测试），仅用于概览输出
ABSTRACTS = []


def scan_tests():
    """返回 {fqcn: {path, integration, has_test_anno}}；只收真有 @Test 的类。"""
    del ABSTRACTS[:]
    tests = {}
    for dp, dn, fn in os.walk(BACKEND):
        dn[:] = [d for d in dn if d != 'target']
        p = dp.replace('\\', '/')
        if '/src/test/java' not in p:
            continue
        for f in fn:
            if not f.endswith('.java'):
                continue
            path = os.path.join(dp, f)
            raw = io.open(path, encoding='utf-8', errors='replace').read()
            src = strip_comments(raw)
            pm = PKG_RE.search(src)
            cm = CLASS_RE.search(src)
            if not cm:
                continue
            cls = cm.group(2)
            fqcn = f'{pm.group(1)}.{cls}' if pm else cls
            # 抽象基类（如 BaseIntegrationTest）不是可执行测试，不进任何清单
            is_abstract = bool(re.search(r'\babstract\s+class\b', src))
            # 只收"真有测试方法"的类：src/test 下还有 TestApplication / 各种 TestConfig /
            # TestDataFactory 之类的支撑类，它们不是测试，混进来只会让计数与 stale 判断失真。
            has_anno = bool(TEST_ANNO_RE.search(src))
            if is_abstract:
                ABSTRACTS.append(fqcn)
                continue
            if not has_anno:
                continue
            integration = any(a in src for a in INTEGRATION_ANNOS) \
                or (cls.endswith(INTEGRATION_SUFFIXES) and '@Autowired' in src) \
                or cls.startswith('BaseIntegration')
            tests[fqcn] = {
                'path': os.path.relpath(path, ROOT).replace('\\', '/'),
                'integration': integration,
                'abstract': is_abstract,
                'has_test_anno': has_anno,
            }
    return tests


class Fail(Exception):
    pass


def load_registry(path):
    """返回 [(kind, pattern, source, failure, todo, lineno)]。缺字段直接抛错。"""
    entries = []
    if not os.path.exists(path):
        return entries
    for lineno, line in enumerate(io.open(path, encoding='utf-8'), 1):
        line = line.rstrip('\n').strip()
        if not line or line.startswith('#'):
            continue
        parts = [p.strip() for p in line.split('|')]
        if len(parts) != 5 or not all(parts):
            raise Fail(f'{path}:{lineno} 条目必须是 5 段 '
                       f'`kind|pattern|审计来源|失败模式|负责人待办`，实际 {len(parts)} 段：{line}')
        if parts[0] not in ('unit', 'integration'):
            raise Fail(f'{path}:{lineno} kind 只能是 unit / integration，实际 `{parts[0]}`')
        entries.append((parts[0], parts[1], parts[2], parts[3], parts[4], lineno))
    return entries


def load_ratchet(path):
    if not os.path.exists(path):
        raise Fail(f'棘轮文件不存在：{path}（首次建立请把当前清单的模式逐行抄进去）')
    out = []
    for line in io.open(path, encoding='utf-8'):
        line = line.strip()
        if line and not line.startswith('#'):
            out.append(line)
    return out


def check_registry(tests, registry, ratchet):
    """三类校验：字段完整性（load_registry 已保证）、棘轮子集、kind 与真实分类一致。"""
    problems = []
    if not registry:
        problems.append('登记清单为空或不存在 —— 若确实无存量红，请显式保留空文件并写明。')
    for kind, pattern, source, failure, todo, lineno in registry:
        matched = [f for f in tests if fnmatch.fnmatch(f, pattern)]
        if not matched:
            problems.append(f'⚠️ 第 {lineno} 行 `{pattern}` 已匹配不到任何测试类'
                            f'（改名/删除？）⇒ 应从清单与棘轮里删掉')
            continue
        for f in matched:
            real = 'integration' if tests[f]['integration'] else 'unit'
            if real != kind:
                problems.append(f'❌ 第 {lineno} 行 `{pattern}` 登记为 {kind}，'
                                f'但 {f} 实际被分区为 {real} —— 会把它塞进错误的作业')
    # 棘轮：清单必须是棘轮的子集
    extra = sorted({p for (_k, p, *_r) in registry} - set(ratchet))
    if extra:
        problems.append('❌ 以下模式在登记清单里、却不在棘轮文件里（新增已知红必须先改 '
                        'backend/ci/known-red-tests.ratchet 并说明理由）：')
        problems += [f'     + {p}' for p in extra]
    shrink = sorted(set(ratchet) - {p for (_k, p, *_r) in registry})
    return problems, shrink


def emit(tests, registry, ratchet, what):
    integrations = sorted(f for f, i in tests.items() if i['integration'] and not i['abstract'])
    unit_tests = sorted(f for f, i in tests.items() if not i['integration'] and not i['abstract'])
    known = {p for (_k, p, *_r) in registry}
    known_integration = {p for (k, p, *_r) in registry if k == 'integration'}
    if what == 'unit-excludes':
        # 单元作业：排除所有集成测试 + 所有已登记的模式
        pats = sorted(set(integrations) | known)
        return ','.join('!' + p for p in pats)
    if what == 'integration-includes':
        pats = [p for p in integrations if p not in known_integration]
        return ','.join(pats)
    if what == 'integration-excludes':
        return ','.join('!' + p for p in sorted(known_integration))
    if what == 'unit-residual':
        # 便于人工核对：单元作业实际会跑的类（集成与已知红都已排除）
        return '\n'.join(f for f in unit_tests
                         if f not in known and f not in set(integrations))
    raise Fail(f'未知 --emit 取值：{what}')


def main():
    ap = argparse.ArgumentParser(description='CI 测试分区 + 已知红登记清单')
    ap.add_argument('--check-registry', action='store_true', help='门禁：校验登记清单与棘轮')
    ap.add_argument('--emit', choices=['unit-excludes', 'integration-includes',
                                       'integration-excludes', 'unit-residual'],
                    help='输出 -Dtest= 用的模式串')
    ap.add_argument('--gh-output', default=None,
                    help='把结果追加进 GitHub Actions 的 $GITHUB_OUTPUT')
    ap.add_argument('--quiet', action='store_true',
                    help='配合 --emit：不把模式串打到 stdout（避免 CI 日志被长串刷屏）')
    args = ap.parse_args()

    try:
        tests = scan_tests()
        registry = load_registry(REGISTRY)
        ratchet = load_ratchet(RATCHET) if os.path.exists(RATCHET) else []
    except Fail as e:
        print(f'脚本异常：{e}', file=sys.stderr)
        return 2

    n_int = sum(1 for i in tests.values() if i['integration'] and not i['abstract'])
    n_unit = sum(1 for i in tests.values() if not i['integration'] and not i['abstract'])
    # --quiet 时必须让 **stdout 只剩模式串本身**（CI 里用 $(...) 取值），概览改走 stderr
    say = (lambda *a: print(*a, file=sys.stderr)) if args.quiet else print
    say(f'测试类分区：单元 {n_unit} 个 / 集成 {n_int} 个 / 抽象基类 '
        f'{len(ABSTRACTS)} 个（不进清单，如 BaseIntegrationTest）')
    say(f'已知红登记：{len(registry)} 条（棘轮 {len(ratchet)} 条）')

    outputs = {}
    if args.emit:
        outputs[args.emit.replace('-', '_')] = emit(tests, registry, ratchet, args.emit)
        # ⚠️ --quiet 只压掉概览（已改走 stderr），**模式串本身必须照常进 stdout** ——
        # CI 里要么用 $() 取值、要么由 --gh-output 落盘；两者都需要这行输出。
        if not args.check_registry:
            print(outputs[args.emit.replace('-', '_')])

    if args.gh_output:
        with io.open(args.gh_output, 'a', encoding='utf-8') as f:
            for k, v in outputs.items():
                f.write(f'{k}={v}\n')
            # 作业里两种产物都要用，一并带上
            for extra in ('unit-excludes', 'integration-includes', 'integration-excludes'):
                k = extra.replace('-', '_')
                if k not in outputs:
                    f.write(f'{k}={emit(tests, registry, ratchet, extra)}\n')

    if args.check_registry:
        problems, shrink = check_registry(tests, registry, ratchet)
        fatal = [p for p in problems if not p.startswith('⚠️')]
        for p in problems:
            print(p)
        for p in shrink:
            print(f'🧹 棘轮里的 `{p}` 已不在清单中（修好了？）⇒ 可以从 ratchet 文件删掉这一行')
        if fatal:
            print(f'\n❌ 登记清单门禁未通过（{len(fatal)} 项）')
            return 1
        print('\n✅ 已知红登记清单校验通过（无新增、字段完整、kind 与真实分类一致）')
        return 0
    return 0


if __name__ == '__main__':
    sys.exit(main())
