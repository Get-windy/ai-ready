"""
图片本地化

用户要求：「同步的时候的涉及到的图片链接都直接下载到本地图片空间重新关联」。

为什么必须做：源系统（ql361）给的商品图是**外链**（`https://img1.ql361.com/...`）。
迁移完成后用户会停用同步，源站账号一旦停掉 / 图片被清理，所有商品图会集体裂掉。

本模块把外链图下载到**本系统自己的图片空间**，并返回系统内部的访问地址。

落点必须与 Java 侧完全一致，否则「同步写进去的地址」在系统里是 404：
  · 文件      ：`{storage.local.base-path}/product-image/{tenantId}/{yyyy}/{MM}/{dd}/{uuid}.{ext}`
                （见 `ProductImageStorageService` 的 BIZ_DIR + 日期路径规则）
  · 元数据行  ：`erp_product_image`（product_id 非空 = 已关联商品；空 = 未匹配素材）
  · 访问地址  ：`/api/erp/md/image/view/{imageId}`（见 `ProductImageController#view`）
"""
from __future__ import annotations

import asyncio
import hashlib
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, Optional
from urllib.parse import urlparse

import aiohttp
from loguru import logger
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from core.ids import next_id

# 与 ProductImageServiceImpl.VIEW_PREFIX / ProductImageStorageService.BIZ_DIR 保持一致
VIEW_PREFIX = "/api/erp/md/image/view/"
BIZ_DIR = "product-image"

# 源系统图片扩展名白名单（其余一律跳过：图片空间只收图片）
_ALLOWED_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp"}

# 扩展名 → MIME（Java 侧 resolveMediaType 也是按扩展名判定的）
_EXT_MIME = {
    ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png",
    ".gif": "image/gif", ".webp": "image/webp", ".bmp": "image/bmp",
}


def is_external_url(value: Any) -> bool:
    """是否是待本地化的外链（系统内部地址以 / 开头，无需处理）"""
    if not isinstance(value, str):
        return False
    v = value.strip().lower()
    return v.startswith("http://") or v.startswith("https://")


class ImageLocalizer:
    """
    外链图片 → 本地图片空间

    Args:
        session:    数据库会话（写 erp_product_image）
        tenant_id:  目标租户（文件目录与表记录都按它隔离）
        base_path:  与 Java `storage.local.base-path` 相同的根目录
        enabled:    关闭时 localize() 恒返回 None，调用方保留原外链

    Examples:
        >>> loc = ImageLocalizer(session, tenant_id=2104228493089542145, base_path="I:/AI-Ready/uploads")
        >>> internal = await loc.localize("https://img1.ql361.com/a/b.jpg", product_id=123)
        >>> internal
        '/api/erp/md/image/view/2104439773681676288'
    """

    def __init__(
        self,
        session: AsyncSession,
        tenant_id: int,
        base_path: str,
        *,
        enabled: bool = True,
        timeout: float = 20.0,
        max_bytes: int = 8 * 1024 * 1024,
    ):
        self._session = session
        self._tenant_id = int(tenant_id)
        self._base = Path(base_path)
        self._enabled = enabled
        self._timeout = timeout
        self._max_bytes = max_bytes
        # 源 URL → 内部地址（None 表示已知失败，不再重试）
        self._cache: Dict[str, Optional[str]] = {}
        self._http: Optional[aiohttp.ClientSession] = None
        self._stats = {"downloaded": 0, "reused": 0, "failed": 0, "skipped": 0}

    # ── 主入口 ──

    async def localize(self, url: Any, product_id: Optional[int] = None) -> Optional[str]:
        """
        把外链图片搬进本地图片空间。

        Returns:
            系统内部地址 `/api/erp/md/image/view/{id}`；
            **任何一步失败都返回 None**（调用方据此保留原外链，绝不让同步因为一张图失败）。
        """
        if not self._enabled or not is_external_url(url):
            return None

        src = str(url).strip()
        if src in self._cache:
            cached = self._cache[src]
            if cached:
                self._stats["reused"] += 1
            return cached

        # 图片也是一次对外请求，而且**不走 QLAPIClient 的令牌桶** —— 它是 CDN 域
        # （img1.ql361.com）、用另一个 aiohttp 会话，所以那边降速管不到它。
        # 这里单独给它一个节流：每次**真下载**之间喘口气（缓存命中不会走到这）。
        #
        # 用户口径（2026-10-15）：「不要把外链系统搞崩溃了，把我们封锁了就麻烦了…
        # 慢慢来，适应人家的节奏」—— 一次同步动辄上百张图（实测 604 一次 127 张），
        # 不节流就是对着对方 CDN 连打；慢几十秒换对方不被压垮，这笔账很划算。
        await asyncio.sleep(0.1)

        try:
            result = await self._do_localize(src, product_id)
        except Exception as e:  # noqa: BLE001 - 图片失败不该影响单据落库
            self._stats["failed"] += 1
            logger.warning("图片本地化失败 [{}]: {}", src[:90], str(e)[:150])
            result = None

        self._cache[src] = result
        return result

    @property
    def stats(self) -> Dict[str, int]:
        return dict(self._stats)

    async def close(self) -> None:
        if self._http is not None and not self._http.closed:
            await self._http.close()
        self._http = None

    # ── 实现 ──

    async def _do_localize(self, src: str, product_id: Optional[int]) -> Optional[str]:
        file_name = self._source_file_name(src)
        ext = Path(file_name).suffix.lower()
        if ext not in _ALLOWED_EXT:
            self._stats["skipped"] += 1
            logger.debug("跳过非图片外链: {}", src[:90])
            return None

        # 1) 跨批次去重：**这个源 URL** 已经下过 → 直接复用，不重复下载
        #    （键必须是 URL 不是文件名，否则撞名会张冠李戴 —— 见 _find_existing）
        existing = await self._find_existing(src)
        if existing:
            self._stats["reused"] += 1
            return VIEW_PREFIX + str(existing)

        # 2) 下载
        content = await self._download(src)
        if not content:
            return None

        # 3) 落盘（路径规则与 Java 侧一致：product-image/{tenantId}/yyyy/MM/dd/{uuid}{ext}）
        now = datetime.now()
        rel_dir = f"{BIZ_DIR}/{self._tenant_id}/{now:%Y/%m/%d}"
        storage_name = uuid.uuid4().hex + ext
        rel_path = f"{rel_dir}/{storage_name}"
        abs_path = self._base / rel_dir / storage_name
        abs_path.parent.mkdir(parents=True, exist_ok=True)
        abs_path.write_bytes(content)

        # 4) 建图片记录（Java 的 view 接口按 id 查 file_path 再读文件）
        image_id = await self._insert_image(
            product_id=product_id,
            image_name=file_name,
            src_url=src,
            rel_path=rel_path,
            size=len(content),
            mime=_EXT_MIME.get(ext, "image/jpeg"),
        )
        if not image_id:
            return None

        self._stats["downloaded"] += 1
        logger.debug("图片已本地化: {} → {}", src[:70], rel_path)
        return VIEW_PREFIX + str(image_id)

    @staticmethod
    def _source_file_name(url: str) -> str:
        """取源 URL 的文件名（作为 image_name，用于跨批次去重）"""
        name = Path(urlparse(url).path).name
        return name or hashlib.md5(url.encode()).hexdigest()[:16] + ".jpg"

    async def _find_existing(self, src_url: str) -> Optional[int]:
        """
        按**源 URL** 找已下载过的图。

        <p>⚠️ 这里**必须用源 URL，不能用文件名**（2026-10-15 修）：
        ql361 的图片 URL 形如 `img1.ql361.com/a/b/1.jpg` —— **不同商品、不同图，
        文件名撞车是常态**（`1.jpg` / `2.jpg`…）。原来按 `image_name` 去重，
        一旦撞名就会"命中别人的那张图"⇒ **图片张冠李戴**；
        一个商品多张图时撞得更多。</p>

        <p>URL 是唯一的，拿它当键才对。它同时让"同一张图重复同步"能正确复用。</p>
        """
        row = await self._session.execute(
            text(
                "SELECT id FROM erp_product_image "
                "WHERE tenant_id = :tid AND image_url = :url AND deleted = 0 LIMIT 1"
            ),
            {"tid": self._tenant_id, "url": src_url},
        )
        found = row.scalar_one_or_none()
        return int(found) if found is not None else None

    async def _download(self, src: str) -> Optional[bytes]:
        if self._http is None or self._http.closed:
            self._http = aiohttp.ClientSession(
                timeout=aiohttp.ClientTimeout(total=self._timeout)
            )
        try:
            async with self._http.get(src) as resp:
                if resp.status != 200:
                    self._stats["failed"] += 1
                    logger.warning("图片下载失败 HTTP {}: {}", resp.status, src[:90])
                    return None
                length = resp.content_length
                if length and length > self._max_bytes:
                    self._stats["skipped"] += 1
                    logger.warning("图片超过 {} 字节上限，跳过: {}", self._max_bytes, src[:90])
                    return None
                data = await resp.read()
        except Exception as e:  # noqa: BLE001
            self._stats["failed"] += 1
            logger.warning("图片下载异常 [{}]: {}", src[:90], str(e)[:140])
            return None

        if not data or len(data) > self._max_bytes:
            self._stats["skipped"] += 1
            return None
        return data

    async def _insert_image(
        self,
        *,
        product_id: Optional[int],
        image_name: str,
        src_url: str,
        rel_path: str,
        size: int,
        mime: str,
    ) -> Optional[int]:
        try:
            async with self._session.begin_nested():
                result = await self._session.execute(
                    text(
                        "INSERT INTO erp_product_image "
                        "(id, tenant_id, product_id, image_name, image_url, file_path, "
                        " file_size, file_type, is_main, sort_no, source, deleted, create_time) "
                        "VALUES (:id, :tid, :pid, :name, :url, :path, :size, :mime, 0, 0, "
                        "        'SYNC', 0, NOW()) RETURNING id"
                    ),
                    {
                        "id": next_id(),
                        "tid": self._tenant_id,
                        "pid": product_id,
                        "name": image_name,
                        # 源 URL：**必须存**，它是跨批次去重的键（见 _find_existing）。
                        # 这列以前一直写 NULL，导致去重只能退化成"按文件名"⇒ 撞名即张冠李戴。
                        "url": src_url,
                        "path": rel_path,
                        "size": size,
                        "mime": mime,
                    },
                )
                return int(result.scalar_one())
        except Exception as e:  # noqa: BLE001
            logger.warning("图片记录写入失败 [{}]: {}", image_name[:60], str(e)[:140])
            return None
