# -*- coding: utf-8 -*-
"""验证「外链同步来的入库/出库单不得在本系统再次走审批」这道闸门。

## 为什么需要这个脚本

出入库落库后的记账接线**早已存在**（区别于「没接线」的误判）：

  * `PurchaseInboundServiceImpl.confirmWarehouse` → `PurchaseAccountingService.createPayableOnReceipt`
  * `SaleOutboundServiceImpl.complete`            → `SalesAccountingService.createReceivableOnShipment`

真正缺的是**闸门**：同步引擎把 ql361 的「草稿(10)/审核中(11)」翻成我们的 `0 草稿/1 待审批`
（`ql361_mapping.STATUS_SEMANTIC_BY_TABLE`），这类单据真实存在（t4db 实测：外链来源的出库单
status=0 有 14 行、status=1 有 2 行；入库单 status=0 有 1 行）。放行它们走到 确认入库/出库完成，
就会在 ql361 那张已同步进来的凭证之外**再记一笔**，账翻倍。

## 用法（分三步，因为 LOADER_PATH 要交给 run-second-instance.sh）

    python tools/verify-accounting-gate.py compile            # 编到独立目录并打印 LOADER_PATH
    tools/run-second-instance.sh start <out-purchase>,<out-sales>   # PORT=5691
    python tools/verify-accounting-gate.py run                # 造数据 → 断言 → 自动清理
    PORT=5691 tools/run-second-instance.sh stop

断言口径（同步单必须被拒、本地单必须放行，两侧都要测才有意义）：
  * 同步单 submit / approve → 非 2xx 且消息含「外链同步」
  * 本地单 submit / approve → 通过闸门（不再被「外链同步」拒绝）
"""
import glob
import io
import os
import subprocess
import sys

import psycopg2
import requests

# Windows 控制台默认 GBK，✅/❌ 这类字符会直接抛 UnicodeEncodeError
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORK = os.path.join(REPO, 'tool-results', 'verify-accounting-gate')
# 不写死版本号：取 target 下最新的 exec fat jar（本轮实测用的是 0.3.69）
_JARS = sorted(glob.glob(os.path.join(REPO, 'backend', 'core', 'api', 'core-api',
                                      'target', 'core-api-*-exec.jar')),
               key=os.path.getmtime)
JAR = _JARS[-1] if _JARS else ''
JAVAC = 'C:/Program Files/Java/jdk-17/bin/javac'
DSN = 'host=localhost port=5432 dbname=devdb user=devuser password=devuser123'

TARGETS = [
    ('backend/erp/erp-purchase/src/main/java/cn/aiedge/erp/purchase/inbound'
     '/service/impl/PurchaseInboundServiceImpl.java', 'out-purchase'),
    ('backend/erp/erp-sales/src/main/java/cn/aiedge/erp/sale/outbound'
     '/service/impl/SaleOutboundServiceImpl.java', 'out-sales'),
]

# 造的测试数据用固定 id，便于清理与幂等重跑（不与真实雪花 id 冲突）
SEED = [
    # (表, id, 单号, 是否同步, 来源标签)
    ('erp_sale_outbound', 900000000000091001, 'ZZ-GATE-SO-SYNC', True, 'ql361销售出库'),
    ('erp_sale_outbound', 900000000000091002, 'ZZ-GATE-SO-LOCAL', False, None),
    ('erp_purchase_inbound', 900000000000092001, 'ZZ-GATE-PI-SYNC', True, 'ql361采购入库'),
    ('erp_purchase_inbound', 900000000000092002, 'ZZ-GATE-PI-LOCAL', False, None),
]
NO_COL = {'erp_sale_outbound': 'outbound_no', 'erp_purchase_inbound': 'inbound_no'}
API = {
    'erp_sale_outbound': '/api/erp/sale/outbound',
    'erp_purchase_inbound': '/api/erp/purchase/inbound',
}


def fwd(path):
    """javac 的 @argfile 里反斜杠会被当转义符 —— 一律换成正斜杠。"""
    return path.replace('\\', '/')


def compile_all():
    base = os.path.join(WORK, 'base')
    if not os.path.isdir(os.path.join(base, 'BOOT-INF', 'classes')):
        os.makedirs(base, exist_ok=True)
        subprocess.run(['unzip', '-qo', JAR, 'BOOT-INF/classes/*', 'BOOT-INF/lib/*'],
                       cwd=base, check=True)
    # classpath 里的 `lib/*` 通配在 @argfile 里不生效（实测：全成了"找不到符号"），
    # 所以在这里显式把每个 jar 逐个拼进去。
    lib_dir = os.path.join(base, 'BOOT-INF', 'lib')
    jars = [os.path.join(lib_dir, n) for n in sorted(os.listdir(lib_dir)) if n.endswith('.jar')]
    cp = ';'.join([fwd(os.path.join(base, 'BOOT-INF', 'classes'))] + [fwd(j) for j in jars])
    outs = []
    for src_rel, out_name in TARGETS:
        out = os.path.join(WORK, out_name)
        os.makedirs(out, exist_ok=True)
        # -parameters 必加：缺它时 @PathVariable Long id 运行期报 "Name for argument not specified" 400
        argfile = os.path.join(WORK, '_javac_%s.txt' % out_name)
        with open(argfile, 'w', encoding='utf-8') as f:
            f.write('\n'.join(['-nowarn', '-encoding', 'UTF-8', '-parameters',
                               '-d', fwd(out), '-cp', '"' + cp + '"',
                               fwd(os.path.join(REPO, src_rel))]) + '\n')
        print('==> javac', src_rel)
        subprocess.run([JAVAC, '@' + fwd(argfile)], check=True)
        outs.append(out)
    print('LOADER_PATH=' + ','.join(fwd(o) for o in outs))


def _load_login_module(base):
    """复用 tools/erp-login.py（自己解 SVG 验证码），只换掉 BASE 与会话落盘位置。

    会话文件刻意写到本脚本自己的目录：共享的 tools/out/erp-session.json 会被别的
    并行会话使用，覆盖它等于把别人的登录态顶掉。
    """
    import importlib.util
    spec = importlib.util.spec_from_file_location('erp_login', os.path.join(REPO, 'tools', 'erp-login.py'))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    mod.BASE = base
    mod.OUT = os.path.join(WORK, 'sess')
    return mod


def _seed(tenant_id):
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    for table, sid, no, is_sync, label in SEED:
        cur.execute('DELETE FROM %s WHERE id=%%s' % table, (sid,))
        ext = ('{"_source": {"system": "ql361", "billType": "601", "label": "%s"}}' % label
               if is_sync else None)
        cur.execute(
            'INSERT INTO %s (id, %s, status, ext_info, tenant_id, deleted) VALUES (%%s,%%s,0,%%s,%%s,0)'
            % (table, NO_COL[table]),
            (sid, no, ext, tenant_id))
    conn.commit()
    cur.close()
    conn.close()
    print('==> 已造 4 条测试单据（同步/本地 × 出库/入库），status=0 草稿')


def _cleanup():
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    for table, sid, _no, _s, _l in SEED:
        cur.execute('DELETE FROM %s WHERE id=%%s' % table, (sid,))
        print('    清理 %-22s id=%s → %d 行' % (table, sid, cur.rowcount))
    conn.commit()
    cur.close()
    conn.close()


def _call(sess, table, sid, action):
    r = requests.post('%s%s/%s/%s' % (sess['base'], API[table], sid, action),
                      headers={sess['tokenName']: 'Bearer ' + sess['token']},
                      params={'note': 'gate-verify', 'reason': 'gate-verify'}, timeout=30)
    try:
        body = r.json()
    except Exception:
        body = {'raw': r.text[:200]}
    msg = str(body.get('message') or body.get('msg') or body.get('raw') or '')
    return r.status_code, body.get('code'), msg


def run(base):
    mod = _load_login_module(base)
    user, pwd = mod.default_credentials()
    sess = mod.login(user, pwd)
    _seed(int(sess['tenantId']))

    results = []
    try:
        for table, sid, no, is_sync, _l in SEED:
            for action in ('submit', 'approve'):
                status, code, msg = _call(sess, table, sid, action)
                blocked = ('外链同步' in msg)
                if is_sync:
                    ok = blocked
                    exp = '应被拒且提示外链同步'
                else:
                    ok = not blocked
                    exp = '不应因闸门被拒'
                results.append((table, no, action, is_sync, status, code, ok, exp))
                print('%-22s %-18s %-8s 同步=%-5s HTTP=%s code=%s msg=%s  %s'
                      % (table, no, action, is_sync, status, code, msg[:70], '✅' if ok else '❌'))
    finally:
        _cleanup()

    bad = [r for r in results if not r[6]]
    print('\n断言 %d/%d 通过' % (len(results) - len(bad), len(results)))
    return 1 if bad else 0


if __name__ == '__main__':
    action = sys.argv[1] if len(sys.argv) > 1 else ''
    if action == 'compile':
        compile_all()
    elif action == 'cleanup':
        _cleanup()
    elif action == 'run':
        args = [a for a in sys.argv[2:] if not a.startswith('--')]
        base = 'http://127.0.0.1:5691'
        for a in sys.argv[2:]:
            if a.startswith('--base='):
                base = a.split('=', 1)[1]
        sys.exit(run(base))
    else:
        print(__doc__)
