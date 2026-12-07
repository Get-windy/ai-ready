"""
全局配置管理

使用 pydantic-settings 从环境变量 /.env 文件加载配置。
所有配置项均有默认值，可通过 .env 文件覆盖。
"""
from __future__ import annotations

from pathlib import Path
from typing import Optional

from pydantic_settings import BaseSettings, SettingsConfigDict

# ⚠️ `.env` 必须用**绝对路径**：写成 ".env" 时它相对**当前工作目录**解析，
#    而同步引擎的代码会被从别处调用（tools/ 下的运维脚本、从仓库根跑脚本…）。
#    那种情况下 `.env` 读不到，DB_USER / DB_PASSWORD 会悄悄退回默认值（postgres / 空密码），
#    PG 随即重置连接 —— 报出来的却是
#    `WinError 64 指定的网络名不再可用` / `ConnectionDoesNotExistError`，
#    与"配置没读到"八竿子打不着，极难排查（2026-09-28 实测踩到）。
_ENV_FILE = Path(__file__).resolve().parent.parent / ".env"

# ⚠️ 把 `.env` 的键**注入 os.environ**（不覆盖已有进程环境）。
#
# 为什么需要：pydantic-settings 只把 `.env` 读进 `settings` 对象，**不会**写回
# `os.environ`。而 quota / risk_guard / scheduler / auth 这些模块为了支持"改环境变量
# 即时生效（不用重启引擎）"是直接读 `os.environ` 的 —— 不注入的话，写在 `.env` 里的
# `SYNC_DAILY_BUDGET` / `SYNC_RISK_GUARD` / `SYNC_AIMD_*` 对它们完全不可见，
# 只有容器/k8s 注入的真实环境变量才生效，排查时极易误判成"配置没写对"。
#
# `override=False`：真实进程环境优先，与 pydantic-settings 的优先级一致。
# python-dotenv 已在 requirements.txt 中（此前是未使用的依赖），不新增依赖。
from dotenv import load_dotenv as _load_dotenv  # noqa: E402  （必须在 _ENV_FILE 之后）

_load_dotenv(_ENV_FILE, override=False)


class Settings(BaseSettings):
    """应用全局配置"""

    model_config = SettingsConfigDict(
        env_file=str(_ENV_FILE),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # ── PostgreSQL 目标数据库 ──
    DB_HOST: str = "localhost"
    DB_PORT: int = 5432
    DB_USER: str = "postgres"
    DB_PASSWORD: str = ""
    DB_NAME: str = "devdb"

    @property
    def db_url(self) -> str:
        """SQLAlchemy 异步连接串"""
        return (
            f"postgresql+asyncpg://{self.DB_USER}:{self.DB_PASSWORD}"
            f"@{self.DB_HOST}:{self.DB_PORT}/{self.DB_NAME}"
        )

    @property
    def db_url_sync(self) -> str:
        """SQLAlchemy 同步连接串（用于表结构创建等）"""
        return (
            f"postgresql://{self.DB_USER}:{self.DB_PASSWORD}"
            f"@{self.DB_HOST}:{self.DB_PORT}/{self.DB_NAME}"
        )

    # ── 外链同步口令加密（与 Java 侧 cn.aiedge.integration.crypto.SyncCredCipher 共用）──
    # base64 编码的 32 字节 AES-256 密钥。**未配置 = 不加密**（与 Java 写侧口径一致）：
    # sync_data_source.source_password 的解密方就是本引擎，而加密方是 Java，
    # 两侧必须同时配置同一把密钥；只配一侧会让引擎把密文当口令去登录、同步全挂。
    SYNC_CRED_KEY: str = ""

    # ── 同步引擎通用配置 ──
    #
    # ⚠️ **节奏参数：宁可慢，也别把对方搞崩**（用户口径 2026-10-15）：
    #    「我们同步不要把外链系统给搞崩溃了，把我们封锁了就麻烦了！所以不要着急慢慢来！
    #      适应人家的节奏」
    #    慢的代价只是"同步久一点"；快的代价是对方服务受影响、甚至我们被风控封锁 —— **双输**。
    #    下面几个都是**上界**，要调先想清楚对方的承受力，别为了"跑得快"去动它们。
    PAGE_SIZE: int = 100
    # 翻页间隔（秒）：每页之间**主动喘口气**，而不是立刻打下一页。
    # 原为 0.5（等于"能多快就多快"）；短暂调到 1.5 后用户反馈"太慢、猴年马月"——
    # 折中到 1.0：一页本身受令牌桶限制就要 ~20 秒（100 个详情 / 5 RPS），
    # 这 1 秒只是"页与页之间不连打"，不构成主要耗时。
    PAGE_DELAY: float = 1.0
    MAX_RETRIES: int = 3
    RETRY_DELAY: float = 2.0

    # ── 图片本地化 ──
    # 源系统给的图片是外链（ql361 的 img1.ql361.com）。用户要求「涉及到的图片链接
    # 都直接下载到本地图片空间重新关联」—— 否则迁移完成后源站一关，所有商品图全裂。
    LOCALIZE_IMAGES: bool = True
    # 必须与 Java 侧 storage.local.base-path 指向**同一个目录**，
    # 否则同步下载的图在系统里 404（Java 从它的 base-path 读文件）。
    STORAGE_LOCAL_BASE_PATH: str = "I:/AI-Ready/uploads"
    IMAGE_DOWNLOAD_TIMEOUT: float = 20.0
    IMAGE_MAX_BYTES: int = 8 * 1024 * 1024   # 单张图上限，超过跳过（防误抓大文件）

    # ── 死信（同步失败记录）与告警 ──
    # 同一处失败最多重投几次；超过即标记 dead 并告警，不再自动重试
    DEAD_LETTER_MAX_ATTEMPTS: int = 5
    # 每次重投之间的退避间隔（分钟）
    DEAD_LETTER_BACKOFF_MINUTES: int = 30
    # 死信扫描任务的执行间隔（分钟）
    DEAD_LETTER_RETRY_INTERVAL_MINUTES: int = 10
    # 单次扫描处理的死信条数上限
    DEAD_LETTER_BATCH_SIZE: int = 200
    # 死信告警 webhook（企业微信/钉钉机器人地址）；留空则只写 ERROR 日志
    DEAD_LETTER_ALERT_WEBHOOK: str = ""

    # ── 同步异常扫描（零记录 / 水位停滞 / 凭据失效 / DLQ 增长）──
    #
    # 背景：引擎已有死信 webhook 与 `/metrics`，但**没有任何东西去看这些信号** ——
    #   指标没人评估就只是好看的曲线，要人主动盯着才有用。本组配置驱动
    #   `core/alerts.py` 的周期自检（见 scheduler 的 `sync_alert_scan`）：
    #   ① 某 (config_id, bill_type) 连续 N 轮 success 却 records_synced=0（映射错了/源端空了）；
    #   ② sync_watermark.last_success_at 超过 SLA（增量水位不动 = 增量同步空转）；
    #   ③ 近 30 分钟出现「口令解密失败 / 登录失败 / 认证失败」的 failed 行（凭据问题）；
    #   ④ sync_dead_letter 里 status='dead' 的数量 >0 或比上次检查增长（重投已放弃）。
    #
    # 告警通道：优先 SYNC_ALERT_WEBHOOK，留空时**回退** DEAD_LETTER_ALERT_WEBHOOK
    # （两者都是同步引擎的运维告警，没必要配两套机器人）；都为空时只写 WARNING 日志。
    SYNC_ALERT_WEBHOOK: str = ""
    # 连续多少轮 success 且 records_synced=0 才认定「零记录异常」。
    # 不取 1：源端某类单据当天确实可能一单都没有（增量拉空是正常的），
    # 但**连续 N 轮**都空，就基本是映射/权限/过滤条件出了问题。
    SYNC_ALERT_ZERO_RUNS: int = 3
    # 水位停滞 SLA（分钟）：`sync_watermark.last_success_at` 超过它就告警。
    # 默认 180 分钟 —— 比默认 cron（30 分钟一轮）宽 6 倍，偶发的源端故障不会误报。
    SYNC_ALERT_STALL_MINUTES: int = 180
    # 自检扫描间隔（分钟）
    SYNC_ALERT_CHECK_INTERVAL_MINUTES: int = 15
    # 同一 (事件, 标识) 的告警去重窗口（分钟）：进程内有效，
    # 避免「同一个配置连续 4 轮都是零记录」每 15 分钟刷一条机器人消息。
    SYNC_ALERT_DEDUP_MINUTES: int = 60

    # ── 源端删除对账（每日一次，**只告警，绝不自动删数据**）──
    #
    # 背景：拉取式同步看不到源端删除 —— 源端作废/删除一张单，本地照旧按它算库存、
    #   应收应付，要等人手工核对报表才会发现（见 core/reconcile.py / core/deletion.py）。
    #   这里驱动「每日翻一遍源端主键全集 → 与本地 sync_records.source_id 做差集 →
    #   有差异就推 webhook」的任务（scheduler 的 `sync_deletion_scan`，id 固定）。
    #
    # ⚠️ 三件事必须清楚，改动前先读 core/deletion.py 的模块文档：
    #   ① 该任务**只读**：不写业务数据、连审计都不写。真正的软删只在
    #      `POST /api/sync/deletion/soft-delete`（body 带 confirm=SOFT_DELETE）发生，
    #      而且只按人工显式给出的 source_id 删，没有"删全部缺失"的入口；
    #   ② 只影响**每日定时**的那一轮（id=sync_deletion_scan）；`POST /api/sync/reconcile-deleted`
    #      与 `/api/sync/deletion/soft-delete` 是人点的手动入口，不受此开关约束。
    #      翻全集是重活（每类最多 max_pages × 200 条），且会对源站产生持续请求；
    #      不想要定时对账的部署把它设成 false 即可。
    #   ③ 差异的原因远不止删除（权限收窄 / 红冲 / 报表口径变化 / 没翻完），
    #      所以它只能是"给人看的候选清单"，不能有任何自动动作。
    SYNC_DELETE_RECONCILE_ENABLED: bool = True
    # 每日几点跑（本地业务时区 SCHEDULE_TIMEZONE，分钟固定 :20，避开整点同步）
    SYNC_DELETE_RECONCILE_HOUR: int = 3
    # 每轮最多扫几类单据（全类一起翻等于又跑一次全量同步）
    SYNC_DELETE_RECONCILE_MAX_TYPES: int = 5
    # 每类最多翻几页（防打爆源站；翻不完的类会被标记 truncated，缺失数不计入候选）
    SYNC_DELETE_RECONCILE_MAX_PAGES: int = 30

    # ── 资料（基础资料）删除对账（每日一次，**只告警，绝不自动删数据**）──
    #
    # 背景：上面那组只管**单据**（对账 sync_records.source_id）。而商品/客户/供应商/
    #   物流/仓库/品牌/单位/区域/标签落的是**档案表**、幂等键是业务编码，不进 sync_records，
    #   所以源端删了一个客户/商品，本地档案照旧存在、单据还能继续选到它
    #   （见 core/master_deletion.py）。
    #
    # ⚠️ 与单据侧同口径的三条：
    #   ① 定时任务**只读**：翻源端编码全集做差集，命中就推 webhook，一个 UPDATE 都不做；
    #   ② 真正的软删只在 `POST /api/sync/master-deletion/soft-delete` 发生，且必须
    #      `dry_run=false` + `confirm=MASTER_SOFT_DELETE`，只按人工点名的编码删；
    #   ③ 差异原因远不止删除（权限收窄 / 分页截断 / 源接口口径变化），
    #      所以它只能是"给人看的候选清单"。
    SYNC_MASTER_DELETE_RECONCILE_ENABLED: bool = True
    # 每日几点几分跑（本地业务时区 SCHEDULE_TIMEZONE）。放在 03:40：与 03:20 的单据对账
    # 错开，也别和 04:10 的台账清理挨着（都是翻源站的重活）。
    SYNC_MASTER_DELETE_RECONCILE_HOUR: int = 3
    SYNC_MASTER_DELETE_RECONCILE_MINUTE: int = 40
    # 每轮最多扫几类资料（9 类全翻等于又跑一次资料全量同步）
    SYNC_MASTER_DELETE_MAX_KINDS: int = 8

    # ── 单据来源引用巡检（悬空来源单号）──
    # 周期检查「source_order 有值却解析不到源单」的行：这是「导入顺序错」唯一可观测的量。
    # 间隔单位分钟；告警 webhook 留空时复用 DEAD_LETTER_ALERT_WEBHOOK。
    SOURCE_REF_CHECK_INTERVAL_MINUTES: int = 60
    SOURCE_REF_ALERT_WEBHOOK: str = ""

    # ── 调度配置 ──
    SCHEDULE_FULL_SYNC_CRON: Optional[str] = "0 3 * * 0"  # 每周日凌晨3点全量
    SCHEDULE_INCR_SYNC_CRON: Optional[str] = "*/30 * * * *"  # 默认每30分钟增量
    # 每租户 cron 的刷新间隔（秒）：配置页改了 cron 后多久生效
    SCHEDULE_REFRESH_INTERVAL: int = 60
    # 未单独配置 sync_cron 的租户使用的兜底 cron
    DEFAULT_TENANT_CRON: str = "*/30 * * * *"
    # 增量水位回看重叠（分钟）：上次同步开始后到结束前的数据可能被漏掉，
    # 左边界回看一段 + 幂等 upsert，保证不漏数（重复写是安全的）。
    SYNC_WATERMARK_OVERLAP_MIN: int = 15
    # 租户 cron 的**业务时区**：引擎容器通常是 UTC，而用户在配置页填的是本地
    # 业务时间（如「0 2 * * *」= 凌晨 2 点）。不指定时区会被当成 UTC 执行，
    # 实际跑到本地上午 10 点（2026-12-06 核实）。多地域租户可按需覆盖。
    SCHEDULE_TIMEZONE: str = "Asia/Shanghai"

    # ── 台账保留期（同步历史 / 原始报文）──
    # `sync_history` 只增不减会拖慢「同步历史」列表与统计；`sync_records.data` 是源端
    # 全字段 JSONB，增长更快（一条单据一行、含全部字段）。均按天配置，每日凌晨清理。
    # 保留期按业务需要可调：排查/对账要回看多久，就留多久（改这两个值即可，无需改代码）。
    SYNC_HISTORY_RETENTION_DAYS: int = 180
    SYNC_RECORDS_RETENTION_DAYS: int = 90
    # 单批删除行数：分批删，避免一次性大事务长时间持锁挡住同步写入。
    SYNC_RETENTION_BATCH: int = 5000

    # ── 台账落库掩码（core/pii.py）──
    # `sync_records.data` 存的是源端**全字段 JSONB** 原始报文，里面有口令、身份证、银行卡号之类。
    # 可选值：
    #   · off      —— 不掩（只做深拷贝；掩码逻辑本身出问题时的应急开关）；
    #   · secrets  —— **默认**：只掩密钥类字段（password/pwd/token/secret/authorization/cookie…），
    #                 手机/身份证/卡号等业务 PII 原样保留；
    #   · pii（或 secrets+pii / all）—— 密钥 + 业务 PII 一起掩（保留前 3 后 4）。
    #
    # ⚠️ 掩码会降低 repair 对对应列的还原能力：`core/repair.py` 用 `sync_records.data` 回写
    #    业务表，被掩掉的字符**永远还原不回来**（写入的是 `***`）。因此默认只掩密钥、
    #    不掩业务 PII —— 密钥类字段同步链路根本用不到，掩掉零成本；而手机号/身份证是
    #    对账、开票、联系客户要用的，掩了会直接损伤业务可用性。
    #    只有在合规明确要求「台账里不得出现明文 PII」时，才改成 pii。
    # 非法值不会让同步失败：`core/pii.py` 会把不认识的模式当成 secrets 处理（失败安全侧）。
    SYNC_RECORD_MASK_MODE: str = "secrets"

    # ── HTTP API ──
    SYNC_API_HOST: str = "127.0.0.1"
    SYNC_API_PORT: int = 9800

    # ── 日志配置 ──
    LOG_LEVEL: str = "INFO"
    LOG_DIR: str = "logs"

    # ── 数据源通用配置（仅 once 单次调试模式使用；生产走 sync_data_source 表） ──
    SOURCE_NAME: str = "default"
    SOURCE_TYPE: str = "ql361"
    SOURCE_BASE_URL: str = "https://www.ql361.com"
    SOURCE_USERNAME: str = ""
    SOURCE_PASSWORD: str = ""
    # once 模式下数据写入的目标租户（必填，禁止默认落到别的租户）
    SOURCE_TENANT_ID: int = 0
    SOURCE_CONFIG_ID: int = 0

    # ── 源站保护：风控 / 配额 / 自适应速率 / 会话复用 ──
    #
    # ⚠️ 这里的字段**只用于 API 展示与文档**（`/api/sync/limits` 等），真正的执行逻辑
    # 在 `core/quota.py`、`core/risk_guard.py`、`scheduler.py`、`adapters/.../auth.py` 里，
    # 它们**调用时直接读同名环境变量**。所以这里给出默认值即可，不要在子模块里改成
    # 只读本 settings —— 那会让"改 env 即时生效（不用重启引擎）"这条能力消失。
    # 两边的默认值必须一致，改了请一起改（各自文件顶部都有说明）。
    #
    # 为什么不统一：引擎被后端按需热启动，重启会中断正在跑的同步；运维调个预算/冷却时间
    # 就该生效，不该为此停一次同步。
    SYNC_RISK_GUARD: bool = True
    # 0 = 不启用；>0 = 按**源站账号**计的每日请求上限（跨副本共享，见 core/quota.py）。
    # 超了当天直接停到次日（DailyBudgetExceeded，不重试）—— 这是一种"自我限损"，
    # 适合按套餐/按量计费的源站；默认 0 表示不限制。
    SYNC_DAILY_BUDGET: int = 0
    # cron 触发时的随机抖动上限（秒）：多租户常填同一个 cron，整点一起打源站就是自造限流。
    # 默认 180s，`scheduler.cron_jitter_seconds()` 上限 600s；分时 tick 不受它影响。
    SYNC_CRON_JITTER_SECONDS: int = 180
    # 登录会话加密落盘复用（重启免重登）：ql361 是"后登录踢前登录"，少登一次就少踢一次。
    SYNC_SESSION_PERSIST: bool = True
    # 复用会话的最长时长（分钟）：480 = 8 小时，跨一次夜班/发版窗口仍可复用。
    SYNC_SESSION_MAX_AGE_MINUTES: int = 480
    # 配额落库开关：关闭后只用进程内状态（单测/DB 不可用时的应急开关）。
    SYNC_QUOTA_DB_ENABLED: bool = True
    # AIMD 自适应速率：被 429 乘性降速、持续成功加性回升（见 core/quota.py）
    SYNC_AIMD_ENABLED: bool = True
    # 降速下限（请求/秒）：再被限流也不低于它，否则等于把同步停掉
    SYNC_AIMD_MIN_RPS: float = 0.5
    # 乘性下降系数，必须在 (0,1)；越界按 0.8 处理
    SYNC_AIMD_DECREASE: float = 0.8
    # 加性回升系数，必须 >1；<=1 速率永远爬不回来
    SYNC_AIMD_INCREASE: float = 1.05
    # 距上次 429 安静多久才允许回升（秒）
    SYNC_AIMD_RECOVER_SECONDS: int = 60
    # 风控停机自动复位冷却（秒）：**0 = 只能人工复位**（默认）。
    # 源站风控记住我们多久、IP 是否还在名单里都不可知，自动放行就是拿账号试探。
    SYNC_RISK_GUARD_COOLDOWN_SECONDS: int = 0
    # 未停机时，向 DB 同步"别的副本是否已停机"的最小间隔（秒）
    SYNC_GUARD_POLL_SECONDS: float = 5.0
    # 流量整形档位（见 core/pacing.py）：conservative / balanced / fast。
    # · conservative（**默认**）：最保守 —— 翻页间隔与请求间隔都额外退让，详情并发压低；
    # · balanced：只在被 429 之后才明显退让，平时接近改造前的节奏；
    # · fast：几乎不退让（只在连续被限流时临时让路）。
    # 默认 conservative 的理由与上面几条一致：慢只是同步久一点，快会招风控。
    SYNC_TRAFFIC_PROFILE: str = "conservative"
    # 流量整形总开关（默认开）：True=按档位主动喘口气；False=完全退回改造前的节奏。
    # 属于应急开关 —— 怀疑 pacing 拖慢同步时先关它，而不是去改档位。
    SYNC_PACING_ENABLED: bool = True
    # 每小时请求上限，按**源站账号**计（跨副本共享，见 core/quota.consume_hourly）。
    # **0 = 不启用**（默认）：粒度比日预算细，用于把日额度摊到全天 —— 日预算
    # 上午就打满时，靠它把剩下的请求量摊到每个小时；超了只停到下一个整点（不重试）。
    SYNC_HOURLY_BUDGET: int = 0


    @property
    def project_root(self) -> Path:
        """项目根目录"""
        return Path(__file__).resolve().parent.parent


# 全局单例
settings = Settings()  # type: ignore[call-arg]
