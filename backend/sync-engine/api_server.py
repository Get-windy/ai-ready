"""
同步引擎 HTTP API

供 Java Spring Boot 后端调用的管理接口。
提供健康检查、触发同步、任务状态、来源清单、测试连接等功能。

默认监听 127.0.0.1:9800（可用 SYNC_API_HOST / SYNC_API_PORT 覆盖），
Java 后端通过此端口通信。
"""
from __future__ import annotations

import asyncio
import time
import uuid
from collections import OrderedDict
from datetime import datetime
from typing import Any, Dict

from aiohttp import web
from loguru import logger
from sqlalchemy import text

from adapters.mapping import BILL_TYPE_TABLE_MAPPING
from config import settings
from core.db import get_session_factory

# 回滚清空的确认词：必须由调用方显式带上，防止"少传一个参数就把数据清了"
PURGE_CONFIRM_WORD = "PURGE"


def _purgeable_tables(bill_types: list) -> list:
    """回滚清空**允许删的表** = 该批单据类型在引擎映射里登记过的主表 + 明细表。

    安全边界：表名全部来自 BILL_TYPE_TABLE_MAPPING 这个常量，**不接受调用方传表名**；
    配置表 / sys_* / 号段 / 同步台账（sync_history、sync_records）一律不在其中。
    """
    tables: list = []
    for b in bill_types:
        for t in BILL_TYPE_TABLE_MAPPING.get(b, []):
            if t not in tables:
                tables.append(t)
    return tables


# 最近任务的内存登记表（进程内，重启即清空；持久记录请查 sync_history 表）
_JOBS: "OrderedDict[str, Dict[str, Any]]" = OrderedDict()
_MAX_JOBS = 200

# 远程停止回调（由 main.py 启动时注入）—— 本模块**不反向 import main**，避免循环依赖。
# 用户口径（2026-10-15）：「外链同步不是大部分时间都使用，使用的时候要能启动、
# 使用结束要能停止」⇒ 引擎必须能被后端**优雅停掉**，而不是只能 kill 或 7×24 常驻。
_SHUTDOWN_HOOK = None


def set_shutdown_hook(fn) -> None:
    """注册「优雅停止」回调（main.py 调用）"""
    global _SHUTDOWN_HOOK
    _SHUTDOWN_HOOK = fn


# 最后一次收到**后端心跳**的时刻（0 = 从未收到）。
# 用户口径（2026-10-15）：「外链同步如果系统平台停止了，这个外链同步也停止」——
# 所以后端要定期声明"我还在"，引擎的看门狗据此判断该不该活着。
_LAST_BACKEND_HEARTBEAT: float = 0.0


async def backend_heartbeat(request: web.Request) -> web.Response:
    """后端心跳（`POST /api/sync/heartbeat`）：系统平台还活着。"""
    global _LAST_BACKEND_HEARTBEAT
    _LAST_BACKEND_HEARTBEAT = time.time()
    return web.json_response({"success": True})


def backend_silent_seconds() -> float:
    """
    后端已经沉默多少秒。

    **从未收到过心跳时返回 -1** —— 表示"手动模式、不受管"。
    这个区分是刻意的：手动 `python main.py` 起的引擎没人发心跳，
    若也按超时杀，调试时最需要它活着的时候反而起不住（见 main.py 的看门狗说明）。
    """
    if _LAST_BACKEND_HEARTBEAT <= 0:
        return -1.0
    return time.time() - _LAST_BACKEND_HEARTBEAT


async def shutdown(request: web.Request) -> web.Response:
    """
    优雅停止本引擎（`POST /api/sync/shutdown`）。

    <p>延迟 0.5 秒再回调：让这个 HTTP 响应先发出去 —— 立刻触发停止的话，
    调用方拿到的是"连接被重置"，而不是"引擎正在停止"。</p>
    """
    if _SHUTDOWN_HOOK is None:
        return web.json_response(
            {"success": False, "message": "当前运行模式不支持远程停止（未注册停止回调）"}, status=400)
    logger.warning("收到远程停止请求，引擎将在 0.5s 后开始优雅退出")
    asyncio.get_running_loop().call_later(0.5, _SHUTDOWN_HOOK)
    return web.json_response({"success": True, "message": "引擎正在停止"})


async def health_check(request: web.Request) -> web.Response:
    """健康检查"""
    return web.json_response({
        "status": "ok",
        "version": "0.2.0",
        "mode": "daemon",
        "runningJobs": sum(1 for j in _JOBS.values() if j["status"] == "running"),
    })


async def list_sources(request: web.Request) -> web.Response:
    """
    列出所有已注册的外部平台（单一真源）

    Java 前端「外链同步」的来源下拉与单据类型清单都应取这里，
    避免前端再维护一套与引擎冲突的编码语义。
    """
    from adapters.sources import list_sources as _list

    return web.json_response({"success": True, "sources": _list()})


async def trigger_sync(request: web.Request) -> web.Response:
    """
    手动触发同步（真实执行）

    POST /api/sync/trigger
    Body: {"config_id": 1, "sync_type": "incremental", "wait": false}

    - 默认异步：立即返回 job_id，由后台任务执行（大单据量不会卡住 HTTP）
    - wait=true：等待本次同步结束后返回明细结果（受 timeout 限制）
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    sync_type = body.get("sync_type") or "incremental"
    wait = bool(body.get("wait"))

    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    try:
        config_id = int(config_id)
    except (TypeError, ValueError):
        return web.json_response({"success": False, "message": "config_id 必须是数字"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(config_id)
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    job_id = uuid.uuid4().hex[:16]
    job = {
        "jobId": job_id,
        "configId": config_id,
        "tenantId": config["tenant_id"],
        "sourceType": config["source_type"],
        "syncType": sync_type,
        "status": "running",
        "startedAt": datetime.now().isoformat(timespec="seconds"),
        "finishedAt": None,
        "result": None,
        "error": None,
    }
    _JOBS[job_id] = job
    _prune_jobs()

    task = asyncio.create_task(_run_job(job, sync_type))
    logger.info("HTTP 触发同步: configId={}, type={}, jobId={}", config_id, sync_type, job_id)

    if wait:
        try:
            await asyncio.wait_for(asyncio.shield(task), timeout=120)
        except asyncio.TimeoutError:
            pass
        return web.json_response({
            "success": job["status"] != "failed",
            "jobId": job_id,
            "status": job["status"],
            "message": _job_message(job),
            "result": job["result"],
            "error": job["error"],
        })

    return web.json_response({
        "success": True,
        "async": True,
        "jobId": job_id,
        "status": "running",
        "message": "同步任务已启动，可在「同步历史」查看结果",
    })


async def trigger_master_sync(request: web.Request) -> web.Response:
    """
    手动触发**基础资料**同步（商品/客户/供应商/仓库/银行账户/分类/标签/等级/价格关联）

    POST /api/sync/master
    Body: {"config_id": 1}   可选 {"kinds": ["goods","customer"]}

    与单据同步（/api/sync/trigger）分开：单据只带出"用到的"资料，
    这一步才把源系统的档案全量搬过来。
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    from core.orchestrator import TenantSyncOrchestrator

    orchestrator = TenantSyncOrchestrator()
    try:
        result = await orchestrator.sync_master(int(config_id), body.get("kinds"))
    except Exception as e:                            # noqa: BLE001
        logger.exception("基础资料同步失败")
        return web.json_response({"success": False, "message": str(e)}, status=500)

    return web.json_response(result)


async def _run_job(job: Dict[str, Any], sync_type: str) -> None:
    """后台执行一次同步"""
    from core.orchestrator import TenantSyncOrchestrator

    orchestrator = TenantSyncOrchestrator(
        page_size=settings.PAGE_SIZE,
        page_delay=settings.PAGE_DELAY,
        max_retries=settings.MAX_RETRIES,
        retry_delay=settings.RETRY_DELAY,
    )
    try:
        result = await orchestrator.sync_config(
            config_id=job["configId"],
            sync_type=sync_type,
            trigger_type="manual",
        )
        job["result"] = result
        if result.get("success"):
            job["status"] = "success"
        elif not result.get("results"):
            # 压根没跑起来（配置停用/不存在/正被另一轮占用），不是"部分失败"
            job["status"] = "skipped"
        else:
            job["status"] = "partial"
    except Exception as e:
        logger.exception("同步任务失败: jobId={}", job["jobId"])
        job["status"] = "failed"
        job["error"] = str(e)
    finally:
        job["finishedAt"] = datetime.now().isoformat(timespec="seconds")


async def get_job(request: web.Request) -> web.Response:
    """查询任务状态: GET /api/sync/job/{job_id}"""
    job_id = request.match_info.get("job_id", "")
    job = _JOBS.get(job_id)
    if job is None:
        return web.json_response({"success": False, "message": "任务不存在"}, status=404)
    return web.json_response({"success": True, "job": job, "message": _job_message(job)})


async def list_jobs(request: web.Request) -> web.Response:
    """最近的任务列表（最新在前）"""
    jobs = list(_JOBS.values())[::-1][:50]
    return web.json_response({"success": True, "jobs": jobs})


def _job_message(job: Dict[str, Any]) -> str:
    status = job["status"]
    if status == "running":
        return "同步进行中"
    if status == "success":
        return "同步完成"
    if status == "partial":
        return "同步完成，但存在失败记录（详见同步历史）"
    if status == "skipped":
        result = job.get("result") or {}
        return result.get("message") or "本次未执行同步"
    return f"同步失败: {job.get('error') or '未知错误'}"


def _prune_jobs() -> None:
    while len(_JOBS) > _MAX_JOBS:
        _, old = _JOBS.popitem(last=False)
        if old["status"] == "running":
            # 仍在跑的任务放回去（不能丢引用），只清已结束的
            _JOBS[old["jobId"]] = old
            break


async def test_connection(request: web.Request) -> web.Response:
    """
    测试外部系统连接

    POST /api/sync/test-connection
    Body: {"source_type": "ql361", "username": "...", "password": "...", "base_url": "..."}
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    source_type = body.get("source_type", "ql361")
    username = body.get("username", "")
    password = body.get("password", "")
    base_url = body.get("base_url", "")

    if not username or not password:
        return web.json_response({"success": False, "message": "缺少 username 或 password"}, status=400)

    import time
    start = time.monotonic()

    try:
        if source_type == "ql361":
            from adapters.sources.ql361.auth import QLAuthManager
            from adapters.sources.ql361.client import QLAPIClient

            auth = QLAuthManager(
                username=username,
                password=password,
                base_url=base_url or "https://www.ql361.com",
                timeout=15.0,
            )
            await auth.login()

            client = QLAPIClient(auth)
            try:
                status = await client.get_login_status()
                api_ok = bool(status.get("user"))
                company = status.get("user", {}).get("companyname", "")
            except Exception as api_e:
                api_ok = False
                company = str(api_e)

            latency = int((time.monotonic() - start) * 1000)
            subdomain = auth.subdomain

            await auth.close()

            return web.json_response({
                "connected": api_ok,
                "message": f"连接成功（子域名: {subdomain}，公司: {company}）" if api_ok else f"登录成功但 API 访问异常: {company}",
                "latency": latency,
                "subdomain": subdomain,
            })
        else:
            from adapters.sources import get_source_spec

            try:
                spec = get_source_spec(source_type)
            except ValueError as e:
                return web.json_response({"connected": False, "message": str(e)})
            return web.json_response({
                "connected": False,
                "message": f"{spec.display_name} 适配器尚未实现连接探测，请稍后再试",
            })

    except Exception as e:
        latency = int((time.monotonic() - start) * 1000)
        logger.warning("测试连接失败: {}", e)
        return web.json_response({
            "connected": False,
            "message": f"连接失败: {e}",
            "latency": latency,
        })


async def get_report_names(request: web.Request) -> web.Response:
    """
    探测各单据类型的 API 可访问性

    POST /api/sync/report-names
    Body: {"source_type": "ql361", "username": "...", "password": "..."}
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    username = body.get("username", "")
    password = body.get("password", "")

    if not username or not password:
        return web.json_response({"success": False, "message": "缺少 username 或 password"}, status=400)

    try:
        from adapters.sources import get_source_spec

        spec = get_source_spec(body.get("source_type", "ql361"))

        from adapters.sources.ql361.auth import QLAuthManager
        from adapters.sources.ql361.client import QLAPIClient

        auth = QLAuthManager(username=username, password=password, timeout=15.0)
        await auth.login()

        client = QLAPIClient(auth)

        results = {}
        for bt, name in spec.bill_types.items():
            try:
                data = await client.get_bill_list(int(bt), page=0, page_size=1)
                results[name] = {
                    "billtype": int(bt),
                    "accessible": True,
                    "total_rows": data.get("total", 0),
                }
            except Exception as e:
                results[name] = {
                    "billtype": int(bt),
                    "accessible": False,
                    "error": str(e),
                }

        login_status = await client.get_login_status()
        user = login_status.get("user", {})
        server_time = login_status.get("server_time", "")

        await auth.close()

        return web.json_response({
            "success": True,
            "bill_types": results,
            "user_info": {
                "company": user.get("companyname"),
                "username": user.get("username"),
                "version": user.get("productversion"),
                "expire_days": user.get("expireday"),
            },
            "server_time": server_time,
        })

    except Exception as e:
        logger.warning("探测单据类型失败: {}", e)
        return web.json_response({"success": False, "message": f"探测失败: {e}"})


async def list_active(request: web.Request) -> web.Response:
    """
    当前**正在同步**的配置（`GET /api/sync/active`）。

    <p>用途：多个租户可能选**同一个外链平台**。各租户账号不同、本身可以并行，
    但它们**从同一个出口 IP 出去** —— 平台一旦按 IP 限流，后起的那个就会被前面那个
    拖慢甚至打挂。所以后起的租户在开跑前该被告知"这个平台现在有别人在跑"
    （用户口径 2026-10-15：「同一时段多个租户跑同一个外链平台要给后起的租户提示」）。</p>

    <p>只报"正在跑"的，不报历史 —— 它是给"要不要现在开跑"这个决策用的。</p>
    """
    from core.db import get_tenant_configs
    from core.orchestrator import active_config_ids

    running = set(active_config_ids())
    configs = await get_tenant_configs()
    active = [
        {
            "configId": c["id"],
            "tenantId": c["tenant_id"],
            "sourceType": c["source_type"],
        }
        for c in configs
        if c["id"] in running
    ]
    return web.json_response({"success": True, "active": active})


def create_app() -> web.Application:
    """创建 aiohttp 应用"""
    app = web.Application()
    app.router.add_get("/health", health_check)
    app.router.add_get("/api/sync/sources", list_sources)
    app.router.add_post("/api/sync/trigger", trigger_sync)
    app.router.add_post("/api/sync/master", trigger_master_sync)
    app.router.add_get("/api/sync/job/{job_id}", get_job)
    app.router.add_get("/api/sync/jobs", list_jobs)
    app.router.add_post("/api/sync/test-connection", test_connection)
    app.router.add_post("/api/sync/report-names", get_report_names)
    app.router.add_post("/api/sync/purge", purge_business_data)
    app.router.add_post("/api/sync/shutdown", shutdown)
    app.router.add_get("/api/sync/active", list_active)
    app.router.add_post("/api/sync/heartbeat", backend_heartbeat)
    return app


async def purge_business_data(request: web.Request) -> web.Response:
    """回滚清空：删除**外链同步导入的业务数据**（2026-10-03，平台开发期回滚测试脏数据用）。

    两段式，防误删：
      ① 预览：`{"dry_run": true}`（默认）→ 返回每张表"将删多少行"，**不删任何东西**；
      ② 执行：`{"dry_run": false, "confirm": "PURGE", "bill_types": [...可选], "tenant_ids": [...可选]}`。

    边界（都是刻意的）：
      · 只删引擎单据映射里登记过的**主表 + 明细表**（表名来自常量，调用方不能指定）；
      · **不删**同步台账 `sync_history` / `sync_records` —— 那是"同步过什么"的记录，
        回滚数据不该把事故现场也一起抹掉；
      · 不删配置表 / `sys_*` / 号段；
      · 单表出错（表不存在、没有 tenant_id 列）只记入 skipped，不阻断其余表。
    """
    try:
        body = await request.json()
    except Exception:
        body = {}

    wanted = [str(b) for b in (body.get("bill_types") or [])] or list(BILL_TYPE_TABLE_MAPPING.keys())
    unknown = [b for b in wanted if b not in BILL_TYPE_TABLE_MAPPING]
    if unknown:
        return web.json_response(
            {"success": False, "message": "未知单据类型（不在引擎映射里）: %s" % unknown}, status=400)

    dry_run = bool(body.get("dry_run", True))
    confirm = str(body.get("confirm") or "")
    tenant_ids = [int(x) for x in (body.get("tenant_ids") or [])]

    tables = _purgeable_tables(wanted)
    tenant_clause = " AND tenant_id = ANY(:tids)" if tenant_ids else ""
    params: Dict[str, Any] = {"tids": tenant_ids} if tenant_ids else {}

    plan = []
    errors = []
    async with get_session_factory()() as session:
        for t in tables:
            try:
                cnt = (await session.execute(
                    text("SELECT COUNT(*) FROM %s WHERE 1=1%s" % (t, tenant_clause)), params)).scalar() or 0
                plan.append({"table": t, "rows": int(cnt)})
            except Exception as e:
                errors.append({"table": t, "error": str(e)[:200]})

        if dry_run:
            return web.json_response({
                "success": True, "dryRun": True, "billTypes": wanted,
                "tables": plan, "totalRows": sum(p["rows"] for p in plan),
                "skipped": errors, "confirmWord": PURGE_CONFIRM_WORD,
            })

        if confirm != PURGE_CONFIRM_WORD:
            return web.json_response({
                "success": False,
                "message": "缺少确认词：先 dry_run 预览，确认后带 confirm=%s" % PURGE_CONFIRM_WORD,
            }, status=400)

        deleted = []
        for p in plan:
            t = p["table"]
            try:
                res = await session.execute(text("DELETE FROM %s WHERE 1=1%s" % (t, tenant_clause)), params)
                deleted.append({"table": t, "deleted": int(res.rowcount or 0)})
            except Exception as e:
                errors.append({"table": t, "error": str(e)[:200]})
        await session.commit()

    total = sum(d["deleted"] for d in deleted)
    logger.warning("回滚清空已执行: billTypes={} tenants={} 共删 {} 行（{} 表），跳过 {} 表",
                   wanted, tenant_ids or "全部", total, len(deleted), len(errors))
    return web.json_response({
        "success": True, "dryRun": False, "billTypes": wanted,
        "deleted": deleted, "totalDeleted": total, "skipped": errors,
    })


async def run_api_server(
    host: str = "",
    port: int = 0,
) -> None:
    """启动 HTTP API 服务器（默认取 SYNC_API_HOST / SYNC_API_PORT）"""
    host = host or settings.SYNC_API_HOST
    port = port or settings.SYNC_API_PORT

    app = create_app()
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, host, port)
    await site.start()
    logger.info("HTTP API 服务器已启动: http://{}:{}/health", host, port)
