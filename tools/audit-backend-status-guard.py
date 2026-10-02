# -*- coding: utf-8 -*-
"""
后端「状态机守卫」体检 v2（只读）

v1 只读 Controller 方法体 ⇒ 433/467 "无守卫"，严重失真：状态校验写在下层 Service。
v2 做 Controller → Service 调用追踪：
  ① 索引全部 *ServiceImpl.java 的 (接口名, 方法名) → 方法体
  ② 对每个写端点，取 Controller 方法体里的 `xxxService.method(...)` 调用
  ③ 检查被调 Service 方法体内是否有状态守卫（getStatus()/Status.XX/不允许/只有…）

输出三类：
  A. 端点调用的 Service 方法**存在但无守卫** —— 需人工确认（可能校验更下层）
  B. 端点**没有解析到 Service 调用** —— 可能内联了逻辑或用了 mapper
  C. 有守卫 —— 正常

用法: python tools/audit-backend-status-guard.py [--domain sales|purchase|stock|finance|...]
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

ROOT = Path(__file__).resolve().parent.parent
BACKEND = ROOT / "backend"

METHOD_RE = re.compile(
    r"^\s*(?:public|protected)\s+(?:static\s+)?(?:final\s+)?[\w<>,\[\]\.\s?]+\s+(\w+)\s*\(",
    re.M,
)
CALL_RE = re.compile(r"\b(\w+Service)\.(\w+)\s*\(")
GUARD_RE = re.compile(
    r"getStatus\s*\(|Status\.[A-Z_]+|不允许|不可修改|不可删除|只有|已过账|已审核|已结算|已作废|"
    r"BusinessException|IllegalStateException"
)
ENDPOINT_RE = re.compile(
    r'@(PostMapping|PutMapping|DeleteMapping|PatchMapping)\s*(?:\(\s*(?:value\s*=\s*)?"([^"]*)"[^)]*\))?'
)


def method_body(text: str, start: int, limit: int = 30000) -> str:
    i = text.find("{", start)
    if i < 0:
        return ""
    depth = 0
    for j in range(i, min(len(text), i + limit)):
        if text[j] == "{":
            depth += 1
        elif text[j] == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
    return text[i:]


def index_services():
    """{(接口名, 方法名): (相对路径, 行号, 方法体)}"""
    idx = {}
    for p in BACKEND.rglob("*ServiceImpl.java"):
        s = str(p).replace("\\", "/")
        if "/test/" in s:
            continue
        text = p.read_text(encoding="utf-8", errors="replace")
        iface = p.stem[:-4]  # XxxServiceImpl -> XxxService
        for m in METHOD_RE.finditer(text):
            name = m.group(1)
            if name in ("if", "for", "while", "switch", "catch", "return"):
                continue
            body = method_body(text, m.start())
            line = text[: m.start()].count("\n") + 1
            key = (iface.lower(), name)
            entry = (str(p.relative_to(ROOT)).replace("\\", "/"), line, body)
            prev = idx.get(key)
            # 同名重载：只要**任意一个**重载有守卫就算有守卫（否则 approve(Long,Long)
            # 这类"一行转发"的重载会遮蔽真正做校验的那个重载）
            if prev is None or (not GUARD_RE.search(prev[2]) and GUARD_RE.search(body)):
                idx[key] = entry
    return idx


def main():
    domain = None
    if "--domain" in sys.argv:
        domain = sys.argv[sys.argv.index("--domain") + 1]

    idx = index_services()
    print(f"索引 ServiceImpl 方法 {len(idx)} 个")

    controllers = [p for p in BACKEND.rglob("*Controller.java") if "/test/" not in str(p).replace("\\", "/")]
    if domain:
        controllers = [p for p in controllers if domain.lower() in str(p).lower()]

    a_rows, b_rows, guarded = [], [], 0
    for f in controllers:
        text = f.read_text(encoding="utf-8", errors="replace")
        for m in ENDPOINT_RE.finditer(text):
            kind = m.group(1)
            path = m.group(2) or "(无路径)"
            seg = text[m.end(): m.end() + 1500]
            mm = re.search(r"public\s+[\w<>,\[\]\.\s?]+\s+(\w+)\s*\(", seg)
            if not mm:
                continue
            ctrl_method = mm.group(1)
            body = method_body(text, m.end() + mm.start())
            line = text[: m.start()].count("\n") + 1
            rel = str(f.relative_to(ROOT)).replace("\\", "/")

            calls = CALL_RE.findall(body)
            if not calls:
                b_rows.append((rel, line, kind, path, ctrl_method))
                continue
            hit_guard = False
            unresolved = []
            for svc, method in calls:
                key = (svc.lower(), method)
                ent = idx.get(key)
                if not ent:
                    # 变量名常是接口名去掉模块前缀（logisticsService → SaleLogisticsService），
                    # 退化为后缀匹配
                    for (kiface, kmethod), v in idx.items():
                        if kmethod == method and kiface.endswith(key[0]):
                            ent = v
                            break
                if not ent:
                    unresolved.append(f"{svc}.{method}")
                    continue
                if GUARD_RE.search(ent[2]):
                    hit_guard = True
            if hit_guard:
                guarded += 1
            else:
                a_rows.append((rel, line, kind, path, ctrl_method, calls, unresolved))

    print(f"写端点：有守卫 {guarded} | 调用链无守卫 {len(a_rows)} | 未解析到 Service 调用 {len(b_rows)}")
    print()
    print("=" * 100)
    print("A. 解析到 Service 调用、但被调方法体内**未见状态守卫**（重点复核）")
    print("=" * 100)
    for rel, line, kind, path, ctrl, calls, unresolved in a_rows:
        callstr = ", ".join(f"{s}.{m}" for s, m in calls[:3])
        u = f"  (未解析: {','.join(unresolved[:2])})" if unresolved else ""
        print(f"{rel}:{line}")
        print(f"    {kind:6} {path:40} → {ctrl}()  calls: {callstr}{u}")

    print()
    print("=" * 100)
    print("B. 未解析到 Service 调用（逻辑内联 / 只用 mapper）")
    print("=" * 100)
    for rel, line, kind, path, ctrl in b_rows[:80]:
        print(f"{rel}:{line}  {kind:6} {path:40} → {ctrl}()")


if __name__ == "__main__":
    main()
