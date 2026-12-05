from __future__ import annotations

import asyncio
import base64
import calendar
import csv
import datetime as dt
import hashlib
import hmac
import io
import json
import os
import secrets
import tarfile
import tempfile
import time
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import httpx
from fastapi import Body, Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from starlette.background import BackgroundTask

from .auth import verify_password
from .backup_scheduler import (
    create_encrypted_snapshot,
    encrypted_backup_scheduler,
    list_encrypted_snapshots,
)
from .classifier import VALID_CATEGORIES, call_llm_classify, is_generic_merchant
from .crypto_transport import (
    PQAuthError,
    PQKeyExpiredError,
    PQSessionManager,
    ReplayGuard,
    create_download_ticket,
    decrypt_envelope,
    decrypt_envelope_v2,
    encrypt_envelope,
    encrypt_envelope_v2,
    verify_download_ticket,
)
from .db import Database
from .dedup import ingest_transaction
from .db_crypto import derive_db_master_key
from .models import (
    BotCommandRequest,
    BudgetApplySuggestionRequest,
    CategoryBudgetBatchUpdate,
    ChangePasswordRequest,
    ConfirmBatchRequest,
    ConfirmResponse,
    CourseBatchImportRequest,
    CourseItemCreate,
    CourseItemUpdate,
    CreditBillCreate,
    CreditBillPayRequest,
    CreditBillUpdate,
    FriendLoanCreate,
    FriendLoanStatusRequest,
    FriendLoanUpdate,
    HistoryImportCommitRequest,
    HistoryImportPreviewRequest,
    IngestResponse,
    InviteCodeUpdateRequest,
    LoginRequest,
    MerchantMemoryUpsertRequest,
    OtpPullRequest,
    OtpPushRequest,
    PhonePlanCreate,
    PhonePlanRechargeRequest,
    PhonePlanUpdate,
    PickupCodeCreate,
    PickupCodeStatusRequest,
    PickupCodeUpdate,
    PlannedExpenseCreate,
    PlannedExpenseSettleRequest,
    PlannedExpenseUpdate,
    PriceEstimateRequest,
    RecurringRuleCreate,
    RecurringRuleUpdate,
    RegisterRequest,
    ReimburseBatchSettleRequest,
    ReimburseSettleRequest,
    ScheduleScreenshotParseRequest,
    ScheduleSettingsUpdate,
    ScreenshotParseRequest,
    SettingsUpdate,
    StudyMemoBatchImportRequest,
    StudyMemoCreate,
    StudyMemoUpdate,
    SubscriptionCreate,
    SubscriptionRenewRequest,
    SubscriptionUpdate,
    TransactionIngest,
    TransactionOut,
    TransactionUpdate,
)
from .commitments import compute_monthly_commitment_summary
from .credit_bills import enrich_credit_bill, normalize_monthly_bills
from .friend_loans import enrich_friend_loan, normalize_due_fields
from .history_import import (
    commit_history_import_decisions,
    compare_candidates_with_ledger,
    deduplicate_candidates_across_screenshots,
    list_import_batches,
    parse_ocr_screenshot_lines,
    rollback_import_batch,
    try_parse_screenshots_with_llm,
)
from .otp_relay import OtpRelayStore
from .rate_limit import AuthRateLimiter
from .phone_plans import (
    enrich_phone_plan,
    find_recent_candidate_bills_for_phone_plan,
    infer_phone_recharge_face_cents,
    initial_deducted_ym,
    match_and_auto_recharge_phone_plan_on_payment,
    sync_phone_plan_deductions,
)
from .planning import (
    compute_budget_plan,
    default_category_for_group,
    get_planned_expenses_for_month,
    rollover_overdue_planned_expenses,
    shift_ym,
)
from .qq_bot import (
    TZ_SHANGHAI,
    build_summary_text,
    compute_custody_balance_cents,
    daily_report_scheduler,
    handle_bot_command,
    notify_transaction_if_enabled,
    send_onebot_message,
)
from .recurring import execute_recurring_rule, recurring_scheduler
from .schedule_vision import (
    enrich_study_memo,
    parse_schedule_screenshot,
    pick_course_color,
)
from .sub_vision import (
    estimate_subscription_price_online,
    parse_subscription_screenshot,
    smart_parse_screenshot,
    validate_public_https_url,
)
from .subscriptions import (
    advance_expire_date,
    apply_subscription_renewal,
    enrich_subscription,
    find_recent_candidate_bills_for_subscription,
    get_upcoming_precharges_for_month,
    match_and_auto_update_subscription_on_payment,
    subscription_reminder_scheduler,
)

STATIC_DIR = Path(__file__).parent / "static"


def _parse_ym_bounds(ym: Optional[str]) -> Tuple[str, int, int, int, int, int]:
    """返回 (ym_str, start_ms, end_ms_excl, prev_start_ms, prev_end_ms_excl, days_in_month)"""
    now = dt.datetime.now(TZ_SHANGHAI)
    year, month = now.year, now.month
    if ym:
        try:
            parts = ym.strip().split("-")
            year = int(parts[0])
            month = int(parts[1])
            if not (1 <= month <= 12 and 2000 <= year <= 2100):
                raise ValueError
        except Exception:
            raise HTTPException(status_code=400, detail="ym 格式应为 YYYY-MM，例如 2026-11")

    start = dt.datetime(year, month, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    days_in_month = calendar.monthrange(year, month)[1]
    if month == 12:
        end = dt.datetime(year + 1, 1, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    else:
        end = dt.datetime(year, month + 1, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)

    if month == 1:
        prev_start = dt.datetime(year - 1, 12, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    else:
        prev_start = dt.datetime(year, month - 1, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    prev_end = start

    ym_str = f"{year:04d}-{month:02d}"
    return (
        ym_str,
        int(start.timestamp() * 1000),
        int(end.timestamp() * 1000),
        int(prev_start.timestamp() * 1000),
        int(prev_end.timestamp() * 1000),
        days_in_month,
    )


def _effective_expense_cents(tx: Dict[str, Any]) -> int:
    if tx["tx_kind"] != "normal" or tx["direction"] != "expense":
        return 0
    if tx["reimburse_status"] == "settled":
        return max(0, int(tx["amount_cents"]) - int(tx["reimburse_amount_cents"]))
    if tx["reimburse_status"] == "pending":
        settled_part = int(tx.get("aa_settled_cents") or 0)
        if settled_part > 0:
            return max(0, int(tx["amount_cents"]) - settled_part)
    return int(tx["amount_cents"])


def _safe_unlink(*paths: str) -> None:
    for p in paths:
        try:
            if p and os.path.exists(p):
                os.unlink(p)
        except Exception:
            pass


def create_app(
    db_path: Optional[str] = None,
    api_token: Optional[str] = None,
    transport_secret: Optional[str] = None,
    require_encrypted_transport: Optional[bool] = None,
    disable_legacy_api_token: Optional[bool] = None,
    db_encryption_key: Optional[str] = None,
    encrypt_db_at_rest: Optional[bool] = None,
    require_pq_v2: Optional[bool] = None,
    flush_delay_seconds: Optional[float] = None,
) -> FastAPI:
    resolved_data_dir = os.environ.get("DATA_DIR", "./data")
    resolved_db_path = db_path or os.path.join(resolved_data_dir, "auto_ledger.db")
    resolved_token = (api_token if api_token is not None else os.environ.get("API_TOKEN", "autoledger-change-me")).strip()
    resolved_transport_secret = (
        transport_secret if transport_secret is not None else os.environ.get("TRANSPORT_SECRET", "")
    ).strip()
    if require_encrypted_transport is not None:
        resolved_require_encrypted = bool(require_encrypted_transport)
    else:
        resolved_require_encrypted = os.environ.get("REQUIRE_ENCRYPTED_TRANSPORT", "false").strip().lower() in (
            "1", "true", "yes", "on"
        )
    if disable_legacy_api_token is not None:
        resolved_disable_legacy_token = bool(disable_legacy_api_token)
    else:
        resolved_disable_legacy_token = os.environ.get("DISABLE_LEGACY_API_TOKEN", "false").strip().lower() in (
            "1", "true", "yes", "on"
        )
    if require_pq_v2 is not None:
        resolved_require_pq_v2 = bool(require_pq_v2)
    else:
        resolved_require_pq_v2 = os.environ.get("REQUIRE_PQ_V2", "false").strip().lower() in (
            "1", "true", "yes", "on"
        )
    strict_cloud_mode = bool(resolved_transport_secret and resolved_require_encrypted)
    resolved_db_key = (
        db_encryption_key if db_encryption_key is not None else os.environ.get("DB_ENCRYPTION_KEY", "")
    ).strip()
    if encrypt_db_at_rest is not None:
        resolved_encrypt_db = bool(encrypt_db_at_rest)
    else:
        env_enc_db = os.environ.get("ENCRYPT_DB_AT_REST", "").strip().lower()
        if env_enc_db in ("0", "false", "no", "off"):
            resolved_encrypt_db = False
        elif env_enc_db in ("1", "true", "yes", "on"):
            resolved_encrypt_db = True
        else:
            # 配置了独立 DB_ENCRYPTION_KEY，或处于严格云端模式且未显式关闭时，自动启用全库落盘加密
            resolved_encrypt_db = bool(resolved_db_key or strict_cloud_mode)

    db_master_key = (
        derive_db_master_key(db_encryption_key=resolved_db_key, transport_secret=resolved_transport_secret)
        if resolved_encrypt_db
        else None
    )
    if flush_delay_seconds is not None:
        resolved_flush_delay = max(0.0, float(flush_delay_seconds))
    else:
        try:
            resolved_flush_delay = max(0.0, float(os.environ.get("DB_FLUSH_DEBOUNCE_SECONDS", "0")))
        except ValueError:
            resolved_flush_delay = 0.0

    internal_rpc_secret = secrets.token_hex(32)
    replay_guard = ReplayGuard()
    pq_manager = PQSessionManager()
    otp_store = OtpRelayStore()
    auth_limiter = AuthRateLimiter(max_failures=5, window_seconds=300, block_seconds=300)
    pq_limiter = AuthRateLimiter(max_failures=15, window_seconds=300, block_seconds=300)

    db = Database(resolved_db_path, encryption_key=db_master_key, flush_delay_seconds=resolved_flush_delay)
    backups_dir = Path(resolved_db_path).resolve().parent / "backups"

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        stop_event = asyncio.Event()
        task_daily = asyncio.create_task(daily_report_scheduler(db, stop_event))
        task_rec = asyncio.create_task(recurring_scheduler(db, stop_event))
        task_sub = asyncio.create_task(subscription_reminder_scheduler(db, stop_event))
        task_backup = asyncio.create_task(encrypted_backup_scheduler(db, stop_event, backups_dir=backups_dir, keep_days=7))
        try:
            yield
        finally:
            stop_event.set()
            for t in (task_daily, task_rec, task_sub, task_backup):
                t.cancel()
                try:
                    await t
                except asyncio.CancelledError:
                    pass
            db.close()

    # 公网强制加密托管模式下关闭公开 OpenAPI 文档与旧版 Web 入口，收敛暴露面
    app = FastAPI(
        title="AutoLedger 自动记账后端",
        version="2.2.26",
        lifespan=lifespan,
        docs_url=None if strict_cloud_mode else "/docs",
        redoc_url=None if strict_cloud_mode else "/redoc",
        openapi_url=None if strict_cloud_mode else "/openapi.json",
    )
    app.state.db = db
    app.state.api_token = resolved_token
    app.state.transport_secret = resolved_transport_secret
    updates_dir = Path(resolved_db_path).resolve().parent / "updates"
    updates_dir.mkdir(parents=True, exist_ok=True)

    # 仅在本地局域网模式启用 CORS，且关闭 allow_credentials + 通配符组合
    if not strict_cloud_mode:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=["*"],
            allow_credentials=False,
            allow_methods=["*"],
            allow_headers=["*"],
        )

    @app.middleware("http")
    async def enforce_encrypted_transport(request: Request, call_next):
        """
        云端公网托管模式（REQUIRE_ENCRYPTED_TRANSPORT=true）：
        强制所有 /api/* 业务请求必须通过 AES-256-GCM 加密通道 /api/e2e/rpc 进入，
        拒绝任何裸奔明文 HTTP 账单/登录/Token 请求（仅放行 /health、/api/e2e/rpc 及短效签名 OTA 下载票据）。
        """
        if strict_cloud_mode:
            path = request.url.path
            is_internal = (
                request.url.hostname == "e2e.internal"
                and hmac.compare_digest(request.headers.get("x-e2e-internal", ""), internal_rpc_secret)
            )
            if path.startswith("/api/") and path not in (
                "/api/e2e/rpc",
                "/api/e2e/pq-init",
                "/api/e2e/pq-handshake",
            ) and not is_internal:
                if path in ("/api/app-update/download", "/api/app-update/download-patch"):
                    dl_ticket = request.query_params.get("dl_ticket", "")
                    if verify_download_ticket(resolved_transport_secret, dl_ticket):
                        return await call_next(request)
                    if dl_ticket:
                        return JSONResponse(
                            status_code=426,
                            content={"detail": "OTA 下载票据已过期或无效，请在 App 内刷新后重新下载"},
                        )
                return JSONResponse(
                    status_code=426,
                    content={
                        "detail": "云服务器已强制开启 AES-256-GCM 传输加密，请在 App「设置 → 外观连接」开启传输加密并填入 TRANSPORT_SECRET"
                    },
                )
        return await call_next(request)

    def _extract_bearer(
        authorization: Optional[str] = None,
        x_api_token: Optional[str] = None,
        token: Optional[str] = None,
    ) -> str:
        if authorization and authorization.lower().startswith("bearer "):
            return authorization[7:].strip()
        if x_api_token:
            return x_api_token.strip()
        if token:
            return token.strip()
        return ""

    def get_current_user(
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
    ) -> Dict[str, Any]:
        """
        多账号鉴权：
        1. 优先校验独立账号会话令牌 `alu_...`（严格隔离）；
        2. 若未开启 DISABLE_LEGACY_API_TOKEN，则允许旧版 API_TOKEN 平滑映射到默认管理员 (id=1)；
           所有设备改用账号密码登录后可在云端 .env 开启 DISABLE_LEGACY_API_TOKEN=true 彻底停用旧密钥直连。
        """
        provided = _extract_bearer(authorization, x_api_token, token)
        if provided.startswith("alu_"):
            user = db.resolve_session_user(provided)
            if user is None:
                raise HTTPException(status_code=401, detail="登录已失效，请重新登录")
            return user
        if not resolved_disable_legacy_token:
            if not resolved_token or (provided and hmac.compare_digest(provided, resolved_token)):
                return db.get_default_admin_user()
        raise HTTPException(status_code=401, detail="密钥错误或登录已失效，请重新登录账号")

    def require_admin(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        if not user.get("is_admin"):
            raise HTTPException(status_code=403, detail="仅管理员账号可执行此操作")
        return user

    def _extract_client_ip(request: Request) -> str:
        is_internal = hmac.compare_digest(request.headers.get("x-e2e-internal", ""), internal_rpc_secret)
        if is_internal:
            real_ip = (request.headers.get("x-real-client-ip") or "").strip()
            if real_ip:
                return real_ip
        xff = (request.headers.get("x-forwarded-for") or "").split(",")[0].strip()
        if xff:
            return xff
        if request.client and request.client.host:
            return str(request.client.host)
        return "unknown"

    @app.get("/health")
    async def health() -> Dict[str, Any]:
        pq_ready = bool(resolved_transport_secret)
        if strict_cloud_mode:
            # 公网强制加密模式隐藏具体版本号指纹，仅保留客户端必需的加密状态探测字段
            return {
                "ok": True,
                "server_time": int(time.time() * 1000),
                "encrypted_transport_enabled": True,
                "encrypted_transport_required": True,
                "pq_hybrid_v2": pq_ready,
                "pq_v2_required": bool(resolved_require_pq_v2),
                "db_encrypted_at_rest": bool(db.is_encrypted),
            }
        return {
            "ok": True,
            "service": "auto-ledger",
            "version": "2.2.26",
            "server_time": int(time.time() * 1000),
            "encrypted_transport_enabled": bool(resolved_transport_secret),
            "encrypted_transport_required": False,
            "pq_hybrid_v2": pq_ready,
            "pq_v2_required": bool(resolved_require_pq_v2),
            "db_encrypted_at_rest": bool(db.is_encrypted),
        }

    # --- 后量子混合密钥协商 v2（X25519 + NIST FIPS 203 ML-KEM-768 + PSK） ---
    @app.get("/api/e2e/pq-init")
    async def pq_init_public_bundle() -> Dict[str, Any]:
        if not resolved_transport_secret:
            raise HTTPException(status_code=503, detail="服务端未配置 TRANSPORT_SECRET，暂未开启后量子加密通道")
        return pq_manager.get_public_bundle(resolved_transport_secret)

    @app.post("/api/e2e/pq-handshake")
    async def pq_complete_handshake(request: Request, body: Dict[str, Any] = Body(...)) -> Dict[str, Any]:
        if not resolved_transport_secret:
            raise HTTPException(status_code=503, detail="服务端未配置 TRANSPORT_SECRET，暂未开启后量子加密通道")
        client_ip = _extract_client_ip(request)
        blocked, retry_after = pq_limiter.check_blocked(f"pq:{client_ip}")
        if blocked:
            raise HTTPException(
                status_code=429,
                detail=f"后量子握手认证失败次数过多，请 {retry_after} 秒后再试",
                headers={"Retry-After": str(retry_after)},
            )
        try:
            res = pq_manager.complete_handshake(
                transport_secret=resolved_transport_secret,
                key_id=str(body.get("key_id") or ""),
                client_x25519_pub_b64=str(body.get("client_x25519_pub") or ""),
                mlkem_ct_b64=str(body.get("mlkem_ct") or ""),
                client_salt_b64=str(body.get("client_salt") or ""),
                client_mac=str(body.get("client_mac") or ""),
            )
            pq_limiter.reset(f"pq:{client_ip}")
            return res
        except PQKeyExpiredError as exc:
            raise HTTPException(status_code=410, detail=str(exc))
        except PQAuthError as exc:
            now_blocked, sec = pq_limiter.record_failure(f"pq:{client_ip}")
            if now_blocked:
                raise HTTPException(
                    status_code=429,
                    detail=f"后量子握手认证失败次数过多，请 {sec} 秒后再试",
                    headers={"Retry-After": str(sec)},
                )
            raise HTTPException(status_code=403, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    # --- AES-256-GCM 全链路应用层加密 RPC 网关（同时兼容 v1 静态密钥与 v2 后量子混合会话） ---
    @app.post("/api/e2e/rpc")
    async def encrypted_rpc_gateway(request: Request) -> JSONResponse:
        if not resolved_transport_secret:
            raise HTTPException(status_code=503, detail="服务端未配置 TRANSPORT_SECRET，暂未开启加密传输通道")
        try:
            envelope = await request.json()
            env_ver = int(envelope.get("v") or 0) if isinstance(envelope, dict) else 0
        except Exception:
            raise HTTPException(status_code=400, detail="加密请求体格式异常")

        pq_sid: Optional[str] = None
        pq_session_key: Optional[bytes] = None
        if env_ver == 2:
            sid_candidate = str(envelope.get("sid") or "").strip()
            pq_session_key = pq_manager.get_session_key(sid_candidate)
            if pq_session_key is None:
                return JSONResponse(status_code=440, content={"detail": "PQ_SESSION_EXPIRED"})
            try:
                pq_sid, inner = decrypt_envelope_v2(pq_session_key, envelope)
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=str(exc))
        elif env_ver == 1:
            if resolved_require_pq_v2:
                return JSONResponse(
                    status_code=426,
                    content={
                        "detail": "云服务器已强制启用后量子混合加密 (PQ v2)，请升级 AutoLedger (v2.2.21+) 或 SmsRelay (v1.2.0+)"
                    },
                )
            try:
                inner = decrypt_envelope(resolved_transport_secret, envelope)
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=str(exc))
        else:
            raise HTTPException(status_code=400, detail="不支持的加密信封版本")

        ok_replay, replay_err = replay_guard.verify_and_record(
            int(inner.get("ts") or 0),
            str(inner.get("nonce") or ""),
        )
        if not ok_replay:
            raise HTTPException(status_code=400, detail=replay_err)

        method = str(inner.get("method") or "GET").upper().strip()
        path = str(inner.get("path") or "").strip()
        query = str(inner.get("query") or "").lstrip("?").strip()
        auth_header = str(inner.get("auth") or "").strip()
        content_type = str(inner.get("content_type") or "").strip()
        body_b64 = str(inner.get("body_b64") or "").strip()

        if method not in {"GET", "POST", "PUT", "PATCH", "DELETE"}:
            raise HTTPException(status_code=400, detail="不支持的内部请求方法")
        if (
            not path.startswith("/api/")
            or path in ("/api/e2e/rpc", "/api/e2e/pq-init", "/api/e2e/pq-handshake")
            or ".." in path
        ):
            raise HTTPException(status_code=400, detail="非法的内部请求路径")

        try:
            raw_body = base64.b64decode(body_b64) if body_b64 else b""
        except Exception:
            raise HTTPException(status_code=400, detail="内部请求体 Base64 解码失败")

        target_url = f"{path}?{query}" if query else path
        client_ip = _extract_client_ip(request)
        fwd_headers: Dict[str, str] = {
            "x-e2e-internal": internal_rpc_secret,
            "x-real-client-ip": client_ip,
        }
        if auth_header:
            fwd_headers["authorization"] = auth_header
        if content_type:
            fwd_headers["content-type"] = content_type

        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://e2e.internal") as internal_client:
            inner_resp = await internal_client.request(
                method=method,
                url=target_url,
                headers=fwd_headers,
                content=raw_body if raw_body else None,
            )

        resp_payload = {
            "status": inner_resp.status_code,
            "content_type": inner_resp.headers.get("content-type", "application/json; charset=utf-8"),
            "body_b64": base64.b64encode(inner_resp.content).decode("ascii"),
        }
        if env_ver == 2 and pq_session_key is not None and pq_sid is not None:
            return JSONResponse(
                status_code=200,
                content=encrypt_envelope_v2(pq_session_key, pq_sid, resp_payload),
                headers={"X-AutoLedger-Cipher": "pq-v2"},
            )
        return JSONResponse(
            status_code=200,
            content=encrypt_envelope(resolved_transport_secret, resp_payload),
            headers={"X-AutoLedger-Cipher": "v1"},
        )

    # --- 多账号登录 / 邀请码自助注册 / 密码与成员管理 ---
    @app.post("/api/auth/login")
    async def auth_login(req: LoginRequest, request: Request) -> Dict[str, Any]:
        client_ip = _extract_client_ip(request)
        uname_key = f"login:{client_ip}:{req.username.strip().lower()}"
        ip_key = f"login_ip:{client_ip}"
        for k in (uname_key, ip_key):
            blocked, retry_after = auth_limiter.check_blocked(k)
            if blocked:
                raise HTTPException(
                    status_code=429,
                    detail=f"登录尝试过多，请 {retry_after} 秒后再试",
                    headers={"Retry-After": str(retry_after)},
                )
        u = db.find_user_by_username(req.username)
        if not u or not u["is_active"] or not verify_password(req.password, u["password_hash"]):
            b1, s1 = auth_limiter.record_failure(uname_key)
            b2, s2 = auth_limiter.record_failure(ip_key)
            if b1 or b2:
                sec = max(s1, s2)
                raise HTTPException(
                    status_code=429,
                    detail=f"连续登录失败次数过多，请 {sec} 秒后再试",
                    headers={"Retry-After": str(sec)},
                )
            raise HTTPException(status_code=401, detail="账号或密码错误")
        auth_limiter.reset(uname_key)
        auth_limiter.reset(ip_key)
        session_token = db.create_session(u["id"], device_name=req.device_name)
        return {
            "ok": True,
            "token": session_token,
            "user": db.public_user_dict(u),
        }

    @app.post("/api/auth/register")
    async def auth_register(req: RegisterRequest, request: Request) -> Dict[str, Any]:
        client_ip = _extract_client_ip(request)
        reg_key = f"reg:{client_ip}"
        blocked, retry_after = auth_limiter.check_blocked(reg_key)
        if blocked:
            raise HTTPException(
                status_code=429,
                detail=f"注册尝试过多，请 {retry_after} 秒后再试",
                headers={"Retry-After": str(retry_after)},
            )
        settings = db.get_settings()
        expected_code = str(settings.get("registration_invite_code") or "").strip()
        if not expected_code:
            raise HTTPException(status_code=403, detail="管理员已暂停新账号注册，请联系管理员开启邀请码")
        if not hmac.compare_digest(req.invite_code.strip(), expected_code):
            now_blocked, sec = auth_limiter.record_failure(reg_key)
            if now_blocked:
                raise HTTPException(
                    status_code=429,
                    detail=f"邀请码尝试次数过多，请 {sec} 秒后再试",
                    headers={"Retry-After": str(sec)},
                )
            raise HTTPException(status_code=403, detail="邀请码不正确")
        uname = req.username.strip()
        if len(uname) < 2:
            raise HTTPException(status_code=400, detail="账号名称至少需要 2 个字符")
        if db.find_user_by_username(uname):
            raise HTTPException(status_code=409, detail=f"账号「{uname}」已被注册，请换一个名称或直接登录")
        auth_limiter.reset(reg_key)
        u = db.create_user(
            username=uname,
            password=req.password,
            display_name=(req.display_name.strip() or uname),
            is_admin=False,
        )
        session_token = db.create_session(u["id"], device_name=req.device_name)
        return {
            "ok": True,
            "token": session_token,
            "user": db.public_user_dict(u),
        }

    @app.get("/api/auth/me")
    async def auth_me(
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        provided = _extract_bearer(authorization, x_api_token, token)
        auth_mode = "session" if provided.startswith("alu_") else "legacy_token"
        resp: Dict[str, Any] = {
            "ok": True,
            "user": db.public_user_dict(user),
            "auth_mode": auth_mode,
        }
        if user.get("is_admin"):
            resp["registration_invite_code"] = str(db.get_settings().get("registration_invite_code") or "")
            resp["users"] = db.list_users_with_stats()
        else:
            resp["registration_invite_code"] = ""
            resp["users"] = []
        return resp

    @app.post("/api/auth/change-password")
    async def auth_change_password(
        req: ChangePasswordRequest,
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        if not verify_password(req.old_password, user["password_hash"]):
            raise HTTPException(status_code=400, detail="原密码不正确")
        if len(req.new_password) < 6:
            raise HTTPException(status_code=400, detail="新密码至少需要 6 位")
        db.update_user_password(user["id"], req.new_password)
        provided = _extract_bearer(authorization, x_api_token, token)
        keep_tok = provided if provided.startswith("alu_") else ""
        revoked = db.revoke_other_sessions(int(user["id"]), keep_token=keep_tok)
        return {"ok": True, "revoked_other_sessions": revoked}

    @app.post("/api/auth/logout")
    async def auth_logout(
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        provided = _extract_bearer(authorization, x_api_token, token)
        if provided.startswith("alu_"):
            db.revoke_session(provided)
        return {"ok": True}

    @app.put("/api/auth/invite-code")
    async def auth_update_invite_code(
        req: InviteCodeUpdateRequest,
        _: Dict[str, Any] = Depends(require_admin),
    ) -> Dict[str, Any]:
        code = req.invite_code.strip()[:64]
        db.set_setting("registration_invite_code", code)
        return {
            "ok": True,
            "registration_invite_code": code,
            "registration_open": bool(code),
        }

    @app.get("/api/auth/users")
    async def auth_list_users(_: Dict[str, Any] = Depends(require_admin)) -> Dict[str, Any]:
        return {"users": db.list_users_with_stats()}

    @app.get("/api/auth/sessions")
    async def auth_list_sessions(
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        provided = _extract_bearer(authorization, x_api_token, token)
        current_tok = provided if provided.startswith("alu_") else ""
        return {"sessions": db.list_user_sessions(int(user["id"]), current_token=current_tok)}

    @app.delete("/api/auth/sessions/{session_id}")
    async def auth_revoke_session_by_id(
        session_id: int,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        ok = db.revoke_session_by_id(int(user["id"]), session_id)
        if not ok:
            raise HTTPException(status_code=404, detail="设备会话不存在或无权操作")
        return {"ok": True, "id": session_id}

    @app.post("/api/auth/sessions/revoke-others")
    async def auth_revoke_other_sessions(
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        provided = _extract_bearer(authorization, x_api_token, token)
        keep_tok = provided if provided.startswith("alu_") else ""
        revoked = db.revoke_other_sessions(int(user["id"]), keep_token=keep_tok)
        return {"ok": True, "revoked": revoked}

    # --- 加密短信验证码中继（纯内存零落盘、只存 ChaCha20-Poly1305 密文、仅下发到达信号、手动拉取阅后即焚） ---
    @app.post("/api/otp/push")
    async def otp_push(
        req: OtpPushRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        meta = otp_store.push(
            user_id=int(user["id"]),
            source_device=req.source_device,
            cipher=req.cipher,
            salt_b64=req.salt_b64,
            nonce_b64=req.nonce_b64,
            ct_b64=req.ct_b64,
            ttl_seconds=req.ttl_seconds,
        )
        return {"ok": True, **meta}

    @app.get("/api/otp/status")
    async def otp_status(
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        return otp_store.status(int(user["id"]))

    @app.get("/api/otp/wait")
    async def otp_wait(
        since_id: str = Query(default="", max_length=64),
        timeout: int = Query(default=25, ge=1, le=30),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        return await otp_store.wait_for_new(
            user_id=int(user["id"]),
            since_id=since_id.strip(),
            timeout_seconds=timeout,
        )

    @app.post("/api/otp/pull-latest")
    async def otp_pull_latest(
        req: Optional[OtpPullRequest] = None,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        burn = req.burn_after_read if req is not None else True
        item = otp_store.pull(int(user["id"]), otp_id=None, burn_after_read=burn)
        if item is None:
            return {"ok": False, "found": False, "item": None}
        return {"ok": True, "found": True, "item": item}

    @app.post("/api/otp/{otp_id}/pull")
    async def otp_pull_by_id(
        otp_id: str,
        req: Optional[OtpPullRequest] = None,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        burn = req.burn_after_read if req is not None else True
        item = otp_store.pull(int(user["id"]), otp_id=otp_id, burn_after_read=burn)
        if item is None:
            raise HTTPException(status_code=404, detail="该条加密验证码已过期或已阅后即焚")
        return {"ok": True, "found": True, "item": item}

    @app.delete("/api/otp/clear")
    async def otp_clear_all(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        removed = otp_store.clear(int(user["id"]))
        return {"ok": True, "removed": removed}

    @app.delete("/api/otp/{otp_id}")
    async def otp_delete_one(otp_id: str, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        deleted = otp_store.delete(int(user["id"]), otp_id)
        return {"ok": True, "deleted": deleted}

    # --- 局域网/云端 OTA（支持真增量差分补丁 + 全量兜底）& 热配置规则 ---
    DEFAULT_UI_CONFIG: Dict[str, Any] = {
        "credit_bill_presets": [
            {"name": "京东白条", "provider": "jd_baitiao", "repay_day": 11, "auto_repay": False, "category": "购物"},
            {"name": "抖音月付", "provider": "douyin_pay", "repay_day": 6, "auto_repay": True, "category": "购物"},
            {"name": "花呗", "provider": "huabei", "repay_day": 9, "auto_repay": False, "category": "购物"},
            {"name": "信用卡", "provider": "credit_card", "repay_day": 15, "auto_repay": False, "category": "购物"},
        ],
        "carrier_presets": ["中国移动", "中国联通", "中国电信", "中国广电"],
        "recharge_presets_yuan": [30, 50, 100, 200],
        "expense_categories": list(VALID_CATEGORIES),
    }

    def _resolve_updates_dir(app_id: Optional[str]) -> Tuple[str, Path]:
        clean = (app_id or "autoledger").strip().lower()
        if clean in ("", "autoledger"):
            return "autoledger", updates_dir
        if clean == "sms-relay":
            sub = updates_dir / "sms-relay"
            sub.mkdir(parents=True, exist_ok=True)
            return "sms-relay", sub
        raise HTTPException(status_code=400, detail="不支持的应用 OTA 标识")

    def _load_latest_apk_meta(app_id: str = "autoledger") -> Tuple[Optional[Dict[str, Any]], Optional[Path]]:
        norm_app, target_dir = _resolve_updates_dir(app_id)
        meta_path = target_dir / "latest.json"
        if not meta_path.exists():
            return None, None
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
        except Exception:
            return None, None
        default_fname = "SmsRelay-latest.apk" if norm_app == "sms-relay" else "AutoLedger-latest.apk"
        fname = os.path.basename(str(meta.get("file_name") or default_fname))
        apk_path = target_dir / fname
        if not apk_path.exists() or not apk_path.is_file():
            return None, None
        size_bytes = apk_path.stat().st_size
        sha256 = str(meta.get("sha256") or "").strip().lower()
        if len(sha256) != 64:
            h = hashlib.sha256()
            with apk_path.open("rb") as f:
                for chunk in iter(lambda: f.read(1024 * 1024), b""):
                    h.update(chunk)
            sha256 = h.hexdigest()

        raw_patches = meta.get("patches")
        valid_patches: List[Dict[str, Any]] = []
        if isinstance(raw_patches, list):
            for entry in raw_patches:
                if not isinstance(entry, dict):
                    continue
                pf = os.path.basename(str(entry.get("patch_file") or "")).strip()
                if not pf or not pf.endswith(".patch"):
                    continue
                p_path = target_dir / pf
                if not p_path.exists() or not p_path.is_file():
                    continue
                b_sha = str(entry.get("base_sha256") or "").strip().lower()
                p_sha = str(entry.get("patch_sha256") or "").strip().lower()
                valid_patches.append(
                    {
                        "base_version_code": int(entry.get("base_version_code") or 0),
                        "base_version_name": str(entry.get("base_version_name") or ""),
                        "base_sha256": b_sha,
                        "patch_file": pf,
                        "patch_size_bytes": int(entry.get("patch_size_bytes") or p_path.stat().st_size),
                        "patch_sha256": p_sha,
                    }
                )

        dl_base = "/api/app-update/download" if norm_app == "autoledger" else f"/api/app-update/download?app={norm_app}"
        return {
            "available": True,
            "app": norm_app,
            "version_code": int(meta.get("version_code") or 0),
            "version_name": str(meta.get("version_name") or ""),
            "changelog": str(meta.get("changelog") or ""),
            "file_name": fname,
            "size_bytes": size_bytes,
            "sha256": sha256,
            "published_at": int(meta.get("published_at") or int(apk_path.stat().st_mtime * 1000)),
            "download_path": dl_base,
            "_patches": valid_patches,
        }, apk_path

    @app.get("/api/app-update/latest")
    async def get_latest_app_update(
        app: str = Query(default="autoledger"),
        base_version_code: Optional[int] = Query(default=None),
        base_sha256: Optional[str] = Query(default=None),
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        norm_app, _ = _resolve_updates_dir(app)
        meta, _ = _load_latest_apk_meta(norm_app)
        if meta is None:
            return {"available": False, "app": norm_app, "version_code": 0, "version_name": "", "patch_available": False}
        patches: List[Dict[str, Any]] = meta.pop("_patches", [])
        app_q = f"app={norm_app}&" if norm_app != "autoledger" else ""
        ticket = ""
        if resolved_transport_secret:
            # 24 小时有效期，避免手机端缓存顶部更新条超过 10 分钟后点击下载触发 HTTP 426
            ticket = create_download_ticket(resolved_transport_secret, ttl_seconds=86400)
            meta["download_path"] = f"/api/app-update/download?{app_q}dl_ticket={ticket}"

        matched_patch: Optional[Dict[str, Any]] = None
        norm_base_sha = (base_sha256 or "").strip().lower()
        if norm_base_sha and len(norm_base_sha) == 64:
            matched_patch = next((p for p in patches if p.get("base_sha256") == norm_base_sha), None)
        elif base_version_code is not None and base_version_code > 0:
            matched_patch = next((p for p in patches if p.get("base_version_code") == base_version_code), None)

        if matched_patch is not None:
            pf = matched_patch["patch_file"]
            meta["patch_available"] = True
            meta["patch_file_name"] = pf
            meta["patch_size_bytes"] = int(matched_patch["patch_size_bytes"])
            meta["patch_sha256"] = matched_patch["patch_sha256"]
            meta["patch_base_sha256"] = matched_patch["base_sha256"]
            meta["patch_download_path"] = (
                f"/api/app-update/download-patch?{app_q}file={pf}&dl_ticket={ticket}"
                if ticket
                else f"/api/app-update/download-patch?{app_q}file={pf}"
            )
        else:
            meta["patch_available"] = False
            meta["patch_file_name"] = ""
            meta["patch_size_bytes"] = 0
            meta["patch_sha256"] = ""
            meta["patch_download_path"] = ""
        return meta

    @app.get("/api/app-update/download")
    async def download_latest_app_update(
        app: str = Query(default="autoledger"),
        dl_ticket: Optional[str] = Query(default=None),
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
    ) -> FileResponse:
        ticket_ok = bool(
            resolved_transport_secret
            and dl_ticket
            and verify_download_ticket(resolved_transport_secret, dl_ticket)
        )
        if not ticket_ok:
            get_current_user(authorization=authorization, x_api_token=x_api_token, token=token)
        norm_app, _ = _resolve_updates_dir(app)
        meta, apk_path = _load_latest_apk_meta(norm_app)
        if meta is None or apk_path is None:
            raise HTTPException(status_code=404, detail="服务器尚未发布更新包")
        return FileResponse(
            apk_path,
            media_type="application/vnd.android.package-archive",
            filename=meta["file_name"],
        )

    @app.get("/api/app-update/download-patch")
    async def download_delta_patch(
        file: str = Query(..., min_length=1, max_length=128),
        app: str = Query(default="autoledger"),
        dl_ticket: Optional[str] = Query(default=None),
        authorization: Optional[str] = Header(default=None),
        x_api_token: Optional[str] = Header(default=None),
        token: Optional[str] = Query(default=None),
    ) -> FileResponse:
        ticket_ok = bool(
            resolved_transport_secret
            and dl_ticket
            and verify_download_ticket(resolved_transport_secret, dl_ticket)
        )
        if not ticket_ok:
            get_current_user(authorization=authorization, x_api_token=x_api_token, token=token)
        norm_app, target_dir = _resolve_updates_dir(app)
        safe_name = os.path.basename(file.strip())
        if not safe_name or safe_name != file.strip() or not safe_name.endswith(".patch"):
            raise HTTPException(status_code=400, detail="非法的补丁文件名")
        patch_path = target_dir / safe_name
        if not patch_path.exists() or not patch_path.is_file():
            raise HTTPException(status_code=404, detail="增量补丁文件不存在或已过期")
        return FileResponse(
            patch_path,
            media_type="application/octet-stream",
            filename=safe_name,
        )

    @app.get("/api/app-update/rules")
    async def get_hot_parser_rules(_: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        rules_path = updates_dir / "rules.json"
        merged: Dict[str, Any] = {
            "rules_version": 1,
            "ui_config": dict(DEFAULT_UI_CONFIG),
        }
        if rules_path.exists():
            try:
                data = json.loads(rules_path.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    merged.update(data)
                    custom_ui = data.get("ui_config")
                    if isinstance(custom_ui, dict):
                        merged["ui_config"] = {**DEFAULT_UI_CONFIG, **custom_ui}
                    else:
                        merged["ui_config"] = dict(DEFAULT_UI_CONFIG)
            except Exception:
                pass
        return merged

    @app.get("/api/commitments/monthly-summary")
    async def get_monthly_commitment_summary(
        ym: Optional[str] = Query(default=None),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        ym_str, *_ = _parse_ym_bounds(ym)
        return compute_monthly_commitment_summary(
            db, ym_str=ym_str, owner=owner, user_id=int(user["id"])
        )

    @app.get("/")
    async def index() -> FileResponse:
        if strict_cloud_mode:
            raise HTTPException(status_code=404, detail="Not Found")
        return FileResponse(STATIC_DIR / "index.html")

    @app.get("/api/categories")
    async def get_categories(_: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        return {"categories": VALID_CATEGORIES}

    def _trigger_confirmed_side_effects(
        tx: Dict[str, Any],
        uid: int,
        merged: bool = False,
    ) -> Tuple[Optional[Dict[str, Any]], Optional[Dict[str, Any]]]:
        """仅当账单正式确认入账后，才触发会员续费校准、话费充值匹配与 QQ 通知。"""
        sub_updated = match_and_auto_update_subscription_on_payment(db, tx)
        phone_updated: Optional[Dict[str, Any]] = None
        if sub_updated is None:
            phone_updated = match_and_auto_recharge_phone_plan_on_payment(db, tx)
        if uid == 1:
            asyncio.create_task(notify_transaction_if_enabled(db, tx, merged=merged))
            if sub_updated:
                async def _notify_sub_calibrated(info: Dict[str, Any]) -> None:
                    try:
                        s = db.get_settings()
                        if s.get("qq_bot_enabled"):
                            msg = (
                                f"🔄 已检测到会员「{info['name']}」实付续费 ¥{info['new_amount_yuan']:.2f}，"
                                f"已自动校准下次价格并顺延到期日至 {info['new_expire_date']}！"
                            )
                            await send_onebot_message(s, msg)
                    except Exception:
                        pass
                asyncio.create_task(_notify_sub_calibrated(sub_updated))
            if phone_updated:
                async def _notify_phone_recharged(info: Dict[str, Any]) -> None:
                    try:
                        s = db.get_settings()
                        if s.get("qq_bot_enabled"):
                            promo_note = (
                                f"（实付 ¥{info['paid_yuan']:.2f}，按整数面额入账）"
                                if info["paid_cents"] != info["credited_cents"]
                                else ""
                            )
                            msg = (
                                f"📱 已检测到话费充值「{info['name']}」+¥{info['credited_yuan']:.2f}{promo_note}，"
                                f"当前余额 ¥{info['new_balance_yuan']:.2f}！"
                            )
                            await send_onebot_message(s, msg)
                    except Exception:
                        pass
                asyncio.create_task(_notify_phone_recharged(phone_updated))
        return sub_updated, phone_updated

    @app.post("/api/transactions", response_model=IngestResponse)
    async def create_transaction(
        payload: TransactionIngest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> IngestResponse:
        uid = int(user["id"])
        status, merged, tx = await ingest_transaction(db, payload, user_id=uid)
        sub_updated: Optional[Dict[str, Any]] = None
        phone_updated: Optional[Dict[str, Any]] = None
        if status in ("created", "merged", "confirmed") and (tx.get("confirm_status") or "confirmed") == "confirmed":
            sub_updated, phone_updated = _trigger_confirmed_side_effects(tx, uid=uid, merged=merged)
        return IngestResponse(
            status=status,
            merged=merged,
            transaction=TransactionOut(**tx),
            subscription_updated=sub_updated,
            phone_plan_updated=phone_updated,
        )

    @app.get("/api/transactions")
    async def list_transactions(
        start_ms: Optional[int] = Query(default=None),
        end_ms: Optional[int] = Query(default=None),
        channel: Optional[str] = Query(default=None),
        category: Optional[str] = Query(default=None),
        owner: Optional[str] = Query(default=None),
        reimburse_status: Optional[str] = Query(default=None),
        confirm_status: str = Query(default="confirmed", pattern="^(confirmed|pending|all)$"),
        device: Optional[str] = Query(default=None),
        keyword: Optional[str] = Query(default=None),
        limit: int = Query(default=200, ge=1, le=1000),
        offset: int = Query(default=0, ge=0),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        where = ["is_deleted = 0", "user_id = ?"]
        params: List[Any] = [uid]
        if confirm_status in ("confirmed", "pending"):
            where.append("confirm_status = ?")
            params.append(confirm_status)
        if start_ms is not None:
            where.append("occurred_at >= ?")
            params.append(start_ms)
        if end_ms is not None:
            where.append("occurred_at <= ?")
            params.append(end_ms)
        if channel:
            where.append("channel = ?")
            params.append(channel)
        if category:
            where.append("category = ?")
            params.append(category)
        if owner in ("me", "custody"):
            where.append("owner = ?")
            params.append(owner)
        if reimburse_status in ("none", "pending", "settled"):
            where.append("reimburse_status = ?")
            params.append(reimburse_status)
        if device:
            where.append("device_name LIKE ?")
            params.append(f"%{device}%")
        if keyword:
            where.append("(merchant LIKE ? OR purpose LIKE ? OR payment_method LIKE ? OR raw_text LIKE ? OR reimburse_note LIKE ?)")
            kw = f"%{keyword}%"
            params.extend([kw, kw, kw, kw, kw])

        where_sql = " AND ".join(where)
        with db.connection() as conn:
            total = conn.execute(f"SELECT COUNT(*) FROM transactions WHERE {where_sql}", params).fetchone()[0]
            rows = conn.execute(
                f"SELECT * FROM transactions WHERE {where_sql} ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?",
                params + [limit, offset],
            ).fetchall()
        items = [db.row_to_tx(r) for r in rows]
        return {"total": total, "items": items}

    @app.get("/api/transactions/pending-confirm")
    async def list_pending_confirm_transactions(
        owner: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        where = ["is_deleted = 0", "user_id = ?", "confirm_status = 'pending'"]
        params: List[Any] = [uid]
        if owner in ("me", "custody"):
            where.append("owner = ?")
            params.append(owner)
        with db.connection() as conn:
            rows = conn.execute(
                f"SELECT * FROM transactions WHERE {' AND '.join(where)} ORDER BY occurred_at DESC, id DESC",
                params,
            ).fetchall()
        items = [db.row_to_tx(r) for r in rows]
        total_cents = sum(int(t["amount_cents"]) for t in items if t["direction"] == "expense")
        return {
            "count": len(items),
            "total_cents": total_cents,
            "total_yuan": round(total_cents / 100.0, 2),
            "items": items,
        }

    def _apply_update(tx: Dict[str, Any], patch: TransactionUpdate, user_id: int) -> Tuple[Dict[str, Any], bool]:
        updates: Dict[str, Any] = {}
        was_pending = (tx.get("confirm_status") or "confirmed") == "pending"
        # 防止异步 AI 推断在用户已手动编辑或已确认入账后覆盖用户目的
        ignore_stale_ai = (
            patch.purpose_source == "ai"
            and (tx.get("purpose_source") == "user" or not was_pending)
        )
        if patch.merchant is not None:
            updates["merchant"] = patch.merchant.strip()[:64]
        if not ignore_stale_ai:
            if patch.category is not None and patch.category.strip():
                updates["category"] = patch.category.strip()
            if patch.purpose is not None:
                updates["purpose"] = patch.purpose.strip()[:120]
                updates["purpose_source"] = patch.purpose_source or "user"
            elif patch.purpose_source is not None:
                updates["purpose_source"] = patch.purpose_source
        if patch.payment_method is not None:
            updates["payment_method"] = patch.payment_method.strip()[:64]
        if patch.amount_cents is not None:
            updates["amount_cents"] = patch.amount_cents
        if patch.direction is not None:
            updates["direction"] = patch.direction
        if patch.occurred_at is not None:
            updates["occurred_at"] = patch.occurred_at
        if patch.owner is not None:
            updates["owner"] = patch.owner
        if patch.tx_kind is not None:
            updates["tx_kind"] = patch.tx_kind
            if patch.tx_kind in ("custody_deposit", "custody_withdraw"):
                updates["owner"] = "custody"
        if patch.reimburse_status is not None:
            updates["reimburse_status"] = patch.reimburse_status
            if patch.reimburse_status == "settled":
                updates["reimbursed_at"] = int(time.time() * 1000)
                if patch.reimburse_amount_cents is None and int(tx.get("reimburse_amount_cents") or 0) <= 0:
                    updates["reimburse_amount_cents"] = int(patch.amount_cents or tx["amount_cents"])
            elif patch.reimburse_status == "pending":
                updates["reimbursed_at"] = None
                if patch.reimburse_amount_cents is None and int(tx.get("reimburse_amount_cents") or 0) <= 0:
                    updates["reimburse_amount_cents"] = int(patch.amount_cents or tx["amount_cents"])
            elif patch.reimburse_status == "none":
                updates["reimbursed_at"] = None
                updates["reimburse_amount_cents"] = 0
                updates["aa_total_people"] = 0
                updates["aa_settled_people"] = 0
                updates["aa_settled_cents"] = 0
        if patch.reimburse_amount_cents is not None:
            updates["reimburse_amount_cents"] = patch.reimburse_amount_cents
        if patch.reimburse_note is not None:
            updates["reimburse_note"] = patch.reimburse_note.strip()[:120]
        if patch.aa_total_people is not None:
            updates["aa_total_people"] = max(0, int(patch.aa_total_people))
        if patch.aa_include_self is not None:
            updates["aa_include_self"] = 1 if patch.aa_include_self else 0
        if patch.aa_settled_people is not None:
            updates["aa_settled_people"] = max(0, int(patch.aa_settled_people))
        if patch.aa_settled_cents is not None:
            updates["aa_settled_cents"] = max(0, int(patch.aa_settled_cents))
        if patch.confirm_status is not None and not (patch.confirm_status == "pending" and not was_pending):
            updates["confirm_status"] = patch.confirm_status

        became_confirmed = was_pending and updates.get("confirm_status") == "confirmed"

        if not updates:
            return tx, False

        updates["updated_at"] = int(time.time() * 1000)
        set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
        values = list(updates.values()) + [tx["id"], user_id]
        with db.connection() as conn:
            conn.execute(f"UPDATE transactions SET {set_clause} WHERE id = ? AND user_id = ?", values)

        updated = db.find_tx_by_id(tx["id"], user_id=user_id)
        assert updated is not None

        if (
            updated.get("confirm_status") == "confirmed"
            and updated["tx_kind"] == "normal"
            and (
                (not ignore_stale_ai and (patch.purpose is not None or patch.category is not None))
                or (became_confirmed and updated.get("purpose_source") == "user")
            )
            and updated["merchant"]
            and not is_generic_merchant(updated["merchant"])
        ):
            db.upsert_merchant_memory(
                merchant=updated["merchant"],
                category=updated["category"],
                purpose=updated["purpose"],
                user_id=user_id,
            )
        return updated, became_confirmed

    @app.post("/api/transactions/confirm-batch")
    async def confirm_transactions_batch(
        body: Optional[ConfirmBatchRequest] = Body(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        req = body or ConfirmBatchRequest()
        where = ["is_deleted = 0", "user_id = ?", "confirm_status = 'pending'"]
        params: List[Any] = [uid]
        if req.owner in ("me", "custody"):
            where.append("owner = ?")
            params.append(req.owner)
        if req.tx_ids:
            placeholders = ",".join("?" for _ in req.tx_ids)
            where.append(f"id IN ({placeholders})")
            params.extend([int(x) for x in req.tx_ids])
        with db.connection() as conn:
            rows = conn.execute(
                f"SELECT * FROM transactions WHERE {' AND '.join(where)} ORDER BY occurred_at ASC, id ASC",
                params,
            ).fetchall()
        confirmed_items: List[Dict[str, Any]] = []
        sub_updates: List[Dict[str, Any]] = []
        phone_updates: List[Dict[str, Any]] = []
        for r in rows:
            tx = db.row_to_tx(r)
            updated, became = _apply_update(tx, TransactionUpdate(confirm_status="confirmed"), user_id=uid)
            confirmed_items.append(updated)
            if became:
                su, pu = _trigger_confirmed_side_effects(
                    updated, uid=uid, merged=len(updated.get("merged_sources") or []) > 1
                )
                if su:
                    sub_updates.append(su)
                if pu:
                    phone_updates.append(pu)
        return {
            "ok": True,
            "confirmed_count": len(confirmed_items),
            "items": confirmed_items,
            "subscription_updates": sub_updates,
            "phone_plan_updates": phone_updates,
        }

    @app.post("/api/transactions/by-client/{client_event_id}/confirm", response_model=ConfirmResponse)
    async def confirm_transaction_by_client_id(
        client_event_id: str,
        patch: Optional[TransactionUpdate] = Body(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> ConfirmResponse:
        uid = int(user["id"])
        tx = db.find_tx_by_client_event_id(client_event_id, user_id=uid)
        if not tx or tx["is_deleted"]:
            raise HTTPException(status_code=404, detail="账单不存在")
        was_confirmed = (tx.get("confirm_status") or "confirmed") == "confirmed"
        eff_patch = (patch.model_copy(update={"confirm_status": "confirmed"}) if patch is not None else TransactionUpdate(confirm_status="confirmed"))
        updated, became = _apply_update(tx, eff_patch, user_id=uid)
        sub_updated: Optional[Dict[str, Any]] = None
        phone_updated: Optional[Dict[str, Any]] = None
        if became:
            sub_updated, phone_updated = _trigger_confirmed_side_effects(
                updated, uid=uid, merged=len(updated.get("merged_sources") or []) > 1
            )
        return ConfirmResponse(
            ok=True,
            already_confirmed=was_confirmed,
            transaction=TransactionOut(**updated),
            subscription_updated=sub_updated,
            phone_plan_updated=phone_updated,
        )

    @app.post("/api/transactions/{tx_id}/confirm", response_model=ConfirmResponse)
    async def confirm_transaction(
        tx_id: int,
        patch: Optional[TransactionUpdate] = Body(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> ConfirmResponse:
        uid = int(user["id"])
        tx = db.find_tx_by_id(tx_id, user_id=uid)
        if not tx or tx["is_deleted"]:
            raise HTTPException(status_code=404, detail="账单不存在")
        was_confirmed = (tx.get("confirm_status") or "confirmed") == "confirmed"
        eff_patch = (patch.model_copy(update={"confirm_status": "confirmed"}) if patch is not None else TransactionUpdate(confirm_status="confirmed"))
        updated, became = _apply_update(tx, eff_patch, user_id=uid)
        sub_updated: Optional[Dict[str, Any]] = None
        phone_updated: Optional[Dict[str, Any]] = None
        if became:
            sub_updated, phone_updated = _trigger_confirmed_side_effects(
                updated, uid=uid, merged=len(updated.get("merged_sources") or []) > 1
            )
        return ConfirmResponse(
            ok=True,
            already_confirmed=was_confirmed,
            transaction=TransactionOut(**updated),
            subscription_updated=sub_updated,
            phone_plan_updated=phone_updated,
        )

    @app.patch("/api/transactions/{tx_id}", response_model=TransactionOut)
    async def update_transaction(
        tx_id: int,
        patch: TransactionUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> TransactionOut:
        uid = int(user["id"])
        tx = db.find_tx_by_id(tx_id, user_id=uid)
        if not tx or tx["is_deleted"]:
            raise HTTPException(status_code=404, detail="账单不存在")
        updated, became = _apply_update(tx, patch, user_id=uid)
        if became:
            _trigger_confirmed_side_effects(updated, uid=uid, merged=len(updated.get("merged_sources") or []) > 1)
        return TransactionOut(**updated)

    @app.patch("/api/transactions/by-client/{client_event_id}", response_model=TransactionOut)
    async def update_transaction_by_client_id(
        client_event_id: str,
        patch: TransactionUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> TransactionOut:
        uid = int(user["id"])
        tx = db.find_tx_by_client_event_id(client_event_id, user_id=uid)
        if not tx or tx["is_deleted"]:
            raise HTTPException(status_code=404, detail="账单不存在")
        updated, became = _apply_update(tx, patch, user_id=uid)
        if became:
            _trigger_confirmed_side_effects(updated, uid=uid, merged=len(updated.get("merged_sources") or []) > 1)
        return TransactionOut(**updated)

    @app.post("/api/transactions/{tx_id}/reimburse/settle", response_model=TransactionOut)
    async def settle_reimburse(
        tx_id: int,
        req: Optional[ReimburseSettleRequest] = Body(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> TransactionOut:
        uid = int(user["id"])
        tx = db.find_tx_by_id(tx_id, user_id=uid)
        if not tx or tx["is_deleted"]:
            raise HTTPException(status_code=404, detail="账单不存在")
        target_amt = int(tx.get("reimburse_amount_cents") or 0) or int(tx["amount_cents"])
        owed_people = int(tx.get("aa_owed_people") or 0)
        per_person = int(tx.get("aa_per_person_cents") or 0)
        cur_settled_people = int(tx.get("aa_settled_people") or 0)
        cur_settled_cents = int(tx.get("aa_settled_cents") or 0)

        if req is not None and req.settle_people is not None and owed_people > 1:
            add_people = max(1, int(req.settle_people))
            new_people = min(owed_people, cur_settled_people + add_people)
            if new_people >= owed_people:
                updated, _ = _apply_update(
                    tx,
                    TransactionUpdate(
                        reimburse_status="settled",
                        reimburse_amount_cents=target_amt,
                        aa_settled_people=owed_people,
                        aa_settled_cents=target_amt,
                    ),
                    user_id=uid,
                )
            else:
                add_cents = (
                    int(req.settle_amount_cents)
                    if (req.settle_amount_cents is not None and req.settle_amount_cents > 0)
                    else (per_person * add_people if per_person > 0 else (target_amt * add_people) // owed_people)
                )
                new_settled_cents = min(target_amt, cur_settled_cents + max(0, add_cents))
                updated, _ = _apply_update(
                    tx,
                    TransactionUpdate(
                        reimburse_status="pending",
                        reimburse_amount_cents=target_amt,
                        aa_settled_people=new_people,
                        aa_settled_cents=new_settled_cents,
                    ),
                    user_id=uid,
                )
            return TransactionOut(**updated)

        updated, _ = _apply_update(
            tx,
            TransactionUpdate(
                reimburse_status="settled",
                reimburse_amount_cents=target_amt,
                aa_settled_people=owed_people,
                aa_settled_cents=target_amt,
            ),
            user_id=uid,
        )
        return TransactionOut(**updated)

    @app.post("/api/reimburse/settle-batch")
    async def settle_reimburse_batch(
        req: ReimburseBatchSettleRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        settled_count = 0
        total_settled_cents = 0
        settled_items: List[Dict[str, Any]] = []
        for tx_id in dict.fromkeys(req.tx_ids):
            tx = db.find_tx_by_id(int(tx_id), user_id=uid)
            if not tx or tx["is_deleted"] or tx.get("reimburse_status") != "pending":
                continue
            target_amt = int(tx.get("reimburse_amount_cents") or 0) or int(tx["amount_cents"])
            cur_settled_c = int(tx.get("aa_settled_cents") or 0)
            owed_p = int(tx.get("aa_owed_people") or 0)
            updated, _ = _apply_update(
                tx,
                TransactionUpdate(
                    reimburse_status="settled",
                    reimburse_amount_cents=target_amt,
                    aa_settled_people=owed_p,
                    aa_settled_cents=target_amt,
                ),
                user_id=uid,
            )
            settled_count += 1
            total_settled_cents += max(0, target_amt - cur_settled_c)
            settled_items.append(updated)
        return {
            "ok": True,
            "settled_count": settled_count,
            "total_settled_cents": total_settled_cents,
            "total_settled_yuan": round(total_settled_cents / 100.0, 2),
            "items": settled_items,
        }

    @app.get("/api/reimburse/pending")
    async def list_pending_reimburse(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        with db.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND reimburse_status = 'pending'
                ORDER BY occurred_at DESC
                """,
                (uid,),
            ).fetchall()
        items = [db.row_to_tx(r) for r in rows]
        total_cents = sum(
            max(0, (int(t["reimburse_amount_cents"]) or int(t["amount_cents"])) - int(t.get("aa_settled_cents") or 0))
            for t in items
        )
        return {
            "count": len(items),
            "total_cents": total_cents,
            "total_yuan": round(total_cents / 100.0, 2),
            "items": items,
        }

    @app.delete("/api/transactions/{tx_id}")
    async def delete_transaction(tx_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        tx = db.find_tx_by_id(tx_id, user_id=uid)
        if not tx:
            raise HTTPException(status_code=404, detail="账单不存在")
        now = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute("UPDATE transactions SET is_deleted = 1, updated_at = ? WHERE id = ? AND user_id = ?", (now, tx_id, uid))
        return {"ok": True, "id": tx_id}

    @app.delete("/api/transactions/by-client/{client_event_id}")
    async def delete_transaction_by_client_id(
        client_event_id: str,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        tx = db.find_tx_by_client_event_id(client_event_id, user_id=uid)
        if not tx:
            raise HTTPException(status_code=404, detail="账单不存在")
        now = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute("UPDATE transactions SET is_deleted = 1, updated_at = ? WHERE id = ? AND user_id = ?", (now, tx["id"], uid))
        return {"ok": True, "id": tx["id"]}

    @app.get("/api/monthly-overview")
    async def monthly_overview(
        ym: Optional[str] = Query(default=None, description="YYYY-MM，默认本月"),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        """手机 App 首页 / 饼图 / 日历 / 较上月对比 / 亲属卡代管 一站式聚合接口（按账号完全隔离）"""
        uid = int(user["id"])
        ym_str, start_ms, end_ms, prev_start_ms, prev_end_ms, days_in_month = _parse_ym_bounds(ym)
        user_custody_name = str(user.get("custody_name") or "亲属卡/代管")

        with db.connection() as conn:
            month_rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND occurred_at >= ? AND occurred_at < ?
                ORDER BY occurred_at DESC, id DESC
                """,
                (uid, start_ms, end_ms),
            ).fetchall()
            prev_rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND owner = ? AND tx_kind = 'normal' AND direction = 'expense'
                  AND occurred_at >= ? AND occurred_at < ?
                """,
                (uid, owner, prev_start_ms, prev_end_ms),
            ).fetchall()
            pending_reimb_rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND reimburse_status = 'pending'
                ORDER BY occurred_at DESC
                """,
                (uid,),
            ).fetchall()
            pending_confirm_rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'pending' AND user_id = ?
                ORDER BY occurred_at DESC, id DESC
                """,
                (uid,),
            ).fetchall()

        all_month_txs = [db.row_to_tx(r) for r in month_rows]
        owner_txs = [t for t in all_month_txs if t["owner"] == owner]
        custody_month_txs = [t for t in all_month_txs if t["owner"] == "custody"]
        prev_txs = [db.row_to_tx(r) for r in prev_rows]
        pending_reimb_txs = [db.row_to_tx(r) for r in pending_reimb_rows]
        pending_confirm_txs = [db.row_to_tx(r) for r in pending_confirm_rows]

        # 统计当月个人或代管账单
        gross_expense_cents = 0
        net_expense_cents = 0
        reimbursed_cents = 0
        income_cents = 0
        expense_count = 0
        by_cat: Dict[str, Dict[str, int]] = {}
        by_day_map: Dict[int, Dict[str, int]] = {
            d: {"expense_cents": 0, "income_cents": 0, "count": 0}
            for d in range(1, days_in_month + 1)
        }
        expense_items_for_top: List[Dict[str, Any]] = []

        for t in owner_txs:
            day_num = dt.datetime.fromtimestamp(t["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).day
            if t["tx_kind"] == "normal" and t["direction"] == "expense":
                amt = int(t["amount_cents"])
                eff = _effective_expense_cents(t)
                gross_expense_cents += amt
                net_expense_cents += eff
                reimbursed_cents += (amt - eff)
                expense_count += 1

                if eff > 0:
                    entry = by_cat.setdefault(t["category"], {"amount_cents": 0, "count": 0})
                    entry["amount_cents"] += eff
                    entry["count"] += 1

                if day_num in by_day_map:
                    by_day_map[day_num]["expense_cents"] += eff
                    by_day_map[day_num]["count"] += 1

                expense_items_for_top.append({**t, "effective_cents": eff})
            elif t["tx_kind"] == "normal" and t["direction"] == "income":
                income_cents += int(t["amount_cents"])
                if day_num in by_day_map:
                    by_day_map[day_num]["income_cents"] += int(t["amount_cents"])
                    by_day_map[day_num]["count"] += 1

        prev_net_cents = sum(_effective_expense_cents(t) for t in prev_txs)
        mom_diff_cents = net_expense_cents - prev_net_cents
        mom_pct = round((mom_diff_cents / prev_net_cents * 100.0), 1) if prev_net_cents > 0 else None

        budget_cents = int(user.get("monthly_budget_cents") or 0) if owner == "me" else 0
        budget_remaining_cents = (budget_cents - net_expense_cents) if budget_cents > 0 else 0
        budget_ratio = round(net_expense_cents / budget_cents, 4) if budget_cents > 0 else 0.0

        by_category = []
        for cat, info in sorted(by_cat.items(), key=lambda x: x[1]["amount_cents"], reverse=True):
            pct = round((info["amount_cents"] / net_expense_cents * 100.0), 1) if net_expense_cents > 0 else 0.0
            by_category.append(
                {
                    "category": cat,
                    "amount_cents": info["amount_cents"],
                    "amount_yuan": round(info["amount_cents"] / 100.0, 2),
                    "percent": pct,
                    "count": info["count"],
                }
            )

        by_day = [
            {
                "day": d,
                "date": f"{ym_str}-{d:02d}",
                "expense_cents": by_day_map[d]["expense_cents"],
                "expense_yuan": round(by_day_map[d]["expense_cents"] / 100.0, 2),
                "income_cents": by_day_map[d]["income_cents"],
                "income_yuan": round(by_day_map[d]["income_cents"] / 100.0, 2),
                "count": by_day_map[d]["count"],
            }
            for d in range(1, days_in_month + 1)
        ]

        top_expenses = sorted(
            expense_items_for_top, key=lambda x: x["effective_cents"], reverse=True
        )[:5]

        # 独立代管/亲属卡账户总览（当前账号独立）
        custody_balance_cents = compute_custody_balance_cents(db, user_id=uid)
        fresh_user = db.find_user_by_id(uid) or user
        my_bal_base_at = int(fresh_user.get("my_balance_base_at") or 0)
        my_bal_calibrated = my_bal_base_at > 0
        # 默认从全量个人账单自动核算（收入 - 净支出）；若已手动校准，则以校准基线为起点自动叠加后续每笔个人收支
        my_bal_cents = int(fresh_user.get("my_balance_base_cents") or 0) if my_bal_calibrated else 0
        with db.connection() as conn:
            post_rows = conn.execute(
                """
                SELECT amount_cents, direction, tx_kind, reimburse_status, reimburse_amount_cents, aa_settled_cents
                FROM transactions
                WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND owner = 'me' AND tx_kind = 'normal' AND occurred_at > ?
                """,
                (uid, my_bal_base_at),
            ).fetchall()
        for r in post_rows:
            rd = dict(r)
            if rd["direction"] == "expense":
                my_bal_cents -= _effective_expense_cents(rd)
            elif rd["direction"] == "income":
                my_bal_cents += int(rd["amount_cents"])
        custody_month_deposit_cents = sum(
            int(t["amount_cents"]) for t in custody_month_txs if t["tx_kind"] == "custody_deposit"
        )
        custody_month_withdraw_cents = sum(
            int(t["amount_cents"]) for t in custody_month_txs if t["tx_kind"] == "custody_withdraw"
        )
        custody_month_expense_cents = sum(
            int(t["amount_cents"])
            for t in custody_month_txs
            if t["tx_kind"] == "normal" and t["direction"] == "expense"
        )

        pending_reimb_cents = sum(
            max(0, (int(t["reimburse_amount_cents"]) or int(t["amount_cents"])) - int(t.get("aa_settled_cents") or 0))
            for t in pending_reimb_txs
        )

        # 本月会员预扣 + 手动近期预付款（若上月未购买则自动顺延至当前月）+ 6大类月度预算进度
        upcoming_precharges = get_upcoming_precharges_for_month(db, ym_str, owner=owner, user_id=uid)
        subscription_precharge_cents = sum(int(x["amount_cents"]) for x in upcoming_precharges)
        planned_expenses = get_planned_expenses_for_month(db, ym_str, owner=owner, include_settled=False, user_id=uid)
        planned_expense_cents = sum(int(x["amount_cents"]) for x in planned_expenses)
        upcoming_precharge_cents = subscription_precharge_cents + planned_expense_cents
        projected_expense_cents = net_expense_cents + upcoming_precharge_cents

        budget_plan = compute_budget_plan(db, ym_str, owner=owner, user_id=uid)
        # 若该月设置了分大类预算且总预算未单设，自动用大类预算总和作为有效月度预算
        effective_budget_cents = budget_plan["total_planned_cents"] if budget_plan["has_saved_plan"] else budget_cents
        eff_budget_remaining_cents = (effective_budget_cents - net_expense_cents) if effective_budget_cents > 0 else 0
        projected_budget_remaining_cents = (effective_budget_cents - projected_expense_cents) if effective_budget_cents > 0 else 0
        eff_budget_ratio = round(projected_expense_cents / effective_budget_cents, 4) if effective_budget_cents > 0 else 0.0

        return {
            "ym": ym_str,
            "days_in_month": days_in_month,
            "owner": owner,
            "account": db.public_user_dict(user),
            "generated_at": int(time.time() * 1000),
            "summary": {
                "gross_expense_cents": gross_expense_cents,
                "gross_expense_yuan": round(gross_expense_cents / 100.0, 2),
                "reimbursed_cents": reimbursed_cents,
                "reimbursed_yuan": round(reimbursed_cents / 100.0, 2),
                "net_expense_cents": net_expense_cents,
                "net_expense_yuan": round(net_expense_cents / 100.0, 2),
                "subscription_precharge_cents": subscription_precharge_cents,
                "subscription_precharge_yuan": round(subscription_precharge_cents / 100.0, 2),
                "planned_expense_cents": planned_expense_cents,
                "planned_expense_yuan": round(planned_expense_cents / 100.0, 2),
                "upcoming_precharge_cents": upcoming_precharge_cents,
                "upcoming_precharge_yuan": round(upcoming_precharge_cents / 100.0, 2),
                "projected_expense_cents": projected_expense_cents,
                "projected_expense_yuan": round(projected_expense_cents / 100.0, 2),
                "income_cents": income_cents,
                "income_yuan": round(income_cents / 100.0, 2),
                "expense_count": expense_count,
                "total_count": len(owner_txs),
                "prev_month_expense_cents": prev_net_cents,
                "prev_month_expense_yuan": round(prev_net_cents / 100.0, 2),
                "mom_diff_cents": mom_diff_cents,
                "mom_diff_yuan": round(mom_diff_cents / 100.0, 2),
                "mom_pct": mom_pct,
                "monthly_budget_cents": effective_budget_cents,
                "monthly_budget_yuan": round(effective_budget_cents / 100.0, 2),
                "budget_remaining_cents": eff_budget_remaining_cents,
                "budget_remaining_yuan": round(eff_budget_remaining_cents / 100.0, 2),
                "projected_budget_remaining_cents": projected_budget_remaining_cents,
                "projected_budget_remaining_yuan": round(projected_budget_remaining_cents / 100.0, 2),
                "budget_ratio": eff_budget_ratio,
                "is_over_budget": effective_budget_cents > 0 and projected_expense_cents > effective_budget_cents,
                "pending_reimburse_count": len(pending_reimb_txs),
                "pending_reimburse_cents": pending_reimb_cents,
                "pending_reimburse_yuan": round(pending_reimb_cents / 100.0, 2),
                "pending_confirm_count": len(pending_confirm_txs),
                "pending_confirm_cents": sum(int(t["amount_cents"]) for t in pending_confirm_txs if t["direction"] == "expense"),
                "pending_confirm_yuan": round(sum(int(t["amount_cents"]) for t in pending_confirm_txs if t["direction"] == "expense") / 100.0, 2),
                "my_balance_configured": my_bal_calibrated,
                "my_balance_calibrated": my_bal_calibrated,
                "my_balance_cents": my_bal_cents,
                "my_balance_yuan": round(my_bal_cents / 100.0, 2),
                "my_balance_base_at": my_bal_base_at,
            },
            "custody_summary": {
                "name": user_custody_name,
                "balance_cents": custody_balance_cents,
                "balance_yuan": round(custody_balance_cents / 100.0, 2),
                "month_deposit_cents": custody_month_deposit_cents,
                "month_deposit_yuan": round(custody_month_deposit_cents / 100.0, 2),
                "month_withdraw_cents": custody_month_withdraw_cents,
                "month_withdraw_yuan": round(custody_month_withdraw_cents / 100.0, 2),
                "month_expense_cents": custody_month_expense_cents,
                "month_expense_yuan": round(custody_month_expense_cents / 100.0, 2),
            },
            "by_category": by_category,
            "by_day": by_day,
            "top_expenses": top_expenses,
            "transactions": owner_txs,
            "pending_confirm_items": pending_confirm_txs,
            "pending_reimburse_items": pending_reimb_txs,
            "upcoming_precharges": upcoming_precharges,
            "planned_expenses": planned_expenses,
            "budget_groups": budget_plan["groups"],
            "has_category_budget_plan": budget_plan["has_saved_plan"],
        }

    @app.get("/api/multi-month-trend")
    async def multi_month_trend(
        months: int = Query(default=6, ge=2, le=24),
        end_ym: Optional[str] = Query(default=None, description="截止月份 YYYY-MM，默认当前月"),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        """近半年 / 近一年多月收支趋势、月均消费与累计分类/商户复盘（仅统计已确认入账账单）"""
        uid = int(user["id"])
        end_ym_str, _, end_ms, _, _, _ = _parse_ym_bounds(end_ym)
        end_y, end_m = int(end_ym_str[:4]), int(end_ym_str[5:7])

        ym_list: List[str] = []
        for offset in range(months - 1, -1, -1):
            total_m = end_y * 12 + (end_m - 1) - offset
            y_i, m_i = divmod(total_m, 12)
            ym_list.append(f"{y_i:04d}-{m_i + 1:02d}")

        start_ym_str = ym_list[0]
        _, start_ms, _, _, _, _ = _parse_ym_bounds(start_ym_str)

        with db.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0
                  AND confirm_status = 'confirmed'
                  AND user_id = ?
                  AND owner = ?
                  AND tx_kind = 'normal'
                  AND occurred_at >= ?
                  AND occurred_at < ?
                ORDER BY occurred_at DESC, id DESC
                """,
                (uid, owner, start_ms, end_ms),
            ).fetchall()

        month_map: Dict[str, Dict[str, int]] = {
            ym_k: {"net_expense_cents": 0, "income_cents": 0, "expense_count": 0}
            for ym_k in ym_list
        }
        cat_map: Dict[str, Dict[str, int]] = {}
        merchant_map: Dict[str, Dict[str, int]] = {}
        total_expense_cents = 0
        total_income_cents = 0
        total_count = 0

        for r in rows:
            t = db.row_to_tx(r)
            ym_k = dt.datetime.fromtimestamp(t["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).strftime("%Y-%m")
            bucket = month_map.get(ym_k)
            if bucket is None:
                continue
            if t["direction"] == "expense":
                eff = _effective_expense_cents(t)
                bucket["net_expense_cents"] += eff
                bucket["expense_count"] += 1
                total_expense_cents += eff
                total_count += 1
                if eff > 0:
                    c_entry = cat_map.setdefault(t["category"], {"amount_cents": 0, "count": 0})
                    c_entry["amount_cents"] += eff
                    c_entry["count"] += 1
                    m_label = (t.get("merchant") or t.get("purpose") or "").strip()
                    if m_label:
                        m_entry = merchant_map.setdefault(m_label, {"amount_cents": 0, "count": 0})
                        m_entry["amount_cents"] += eff
                        m_entry["count"] += 1
            elif t["direction"] == "income":
                amt = int(t["amount_cents"])
                bucket["income_cents"] += amt
                total_income_cents += amt

        month_points: List[Dict[str, Any]] = []
        max_ym = ""
        max_cents = 0
        active_months = 0
        for ym_k in ym_list:
            info = month_map[ym_k]
            exp_c = info["net_expense_cents"]
            inc_c = info["income_cents"]
            if exp_c > 0:
                active_months += 1
            if exp_c > max_cents:
                max_cents = exp_c
                max_ym = ym_k
            month_points.append(
                {
                    "ym": ym_k,
                    "short_label": f"{int(ym_k[5:7])}月",
                    "net_expense_cents": exp_c,
                    "net_expense_yuan": round(exp_c / 100.0, 2),
                    "income_cents": inc_c,
                    "income_yuan": round(inc_c / 100.0, 2),
                    "expense_count": info["expense_count"],
                }
            )

        avg_cents = round(total_expense_cents / active_months) if active_months > 0 else 0
        top_categories = [
            {
                "category": cat,
                "amount_cents": info["amount_cents"],
                "amount_yuan": round(info["amount_cents"] / 100.0, 2),
                "percent": round(info["amount_cents"] / total_expense_cents * 100.0, 1) if total_expense_cents > 0 else 0.0,
                "count": info["count"],
            }
            for cat, info in sorted(cat_map.items(), key=lambda x: x[1]["amount_cents"], reverse=True)[:6]
        ]
        top_merchants = [
            {
                "merchant": m,
                "amount_cents": info["amount_cents"],
                "amount_yuan": round(info["amount_cents"] / 100.0, 2),
                "count": info["count"],
            }
            for m, info in sorted(merchant_map.items(), key=lambda x: x[1]["amount_cents"], reverse=True)[:5]
        ]

        return {
            "owner": owner,
            "months_requested": months,
            "start_ym": start_ym_str,
            "end_ym": end_ym_str,
            "total_expense_cents": total_expense_cents,
            "total_expense_yuan": round(total_expense_cents / 100.0, 2),
            "total_income_cents": total_income_cents,
            "total_income_yuan": round(total_income_cents / 100.0, 2),
            "avg_monthly_expense_cents": avg_cents,
            "avg_monthly_expense_yuan": round(avg_cents / 100.0, 2),
            "active_months_count": active_months,
            "total_count": total_count,
            "max_month_ym": max_ym,
            "max_month_cents": max_cents,
            "months": month_points,
            "top_categories": top_categories,
            "top_merchants": top_merchants,
        }

    # --- 6大类月度预算智能规划（基于上月花费习惯） ---
    @app.get("/api/budget-plan")
    async def get_budget_plan(
        ym: Optional[str] = Query(default=None),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        target_ym = ym.strip() if ym else dt.datetime.now(TZ_SHANGHAI).strftime("%Y-%m")
        return compute_budget_plan(db, target_ym, owner=owner, user_id=uid)

    @app.put("/api/budget-plan")
    async def save_budget_plan(
        payload: CategoryBudgetBatchUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        pairs = [(it.group_key, it.budget_cents) for it in payload.items]
        db.upsert_category_budgets(payload.ym, payload.owner, pairs, source="manual", user_id=uid)
        plan = compute_budget_plan(db, payload.ym, owner=payload.owner, user_id=uid)
        if payload.sync_global_budget and payload.owner == "me" and plan["total_planned_cents"] > 0:
            db.update_user_ledger_profile(uid, monthly_budget_cents=plan["total_planned_cents"])
            if user.get("is_admin"):
                db.set_setting("monthly_budget_cents", plan["total_planned_cents"])
        return {"ok": True, "plan": plan}

    @app.post("/api/budget-plan/apply-suggestion")
    async def apply_budget_suggestion(
        payload: BudgetApplySuggestionRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        plan = compute_budget_plan(db, payload.ym, owner=payload.owner, user_id=uid)
        pairs = [(g["group_key"], int(g["suggested_budget_cents"])) for g in plan["groups"]]
        db.upsert_category_budgets(payload.ym, payload.owner, pairs, source="auto_habit", user_id=uid)
        updated = compute_budget_plan(db, payload.ym, owner=payload.owner, user_id=uid)
        if payload.sync_global_budget and payload.owner == "me" and updated["total_planned_cents"] > 0:
            db.update_user_ledger_profile(uid, monthly_budget_cents=updated["total_planned_cents"])
            if user.get("is_admin"):
                db.set_setting("monthly_budget_cents", updated["total_planned_cents"])
        return {"ok": True, "plan": updated}

    # --- 近期手动计划预付款 / 待买备忘（支持月末未买自动顺延到下个月） ---
    @app.get("/api/planned-expenses")
    async def api_list_planned_expenses(
        ym: Optional[str] = Query(default=None),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        include_settled: bool = Query(default=False),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        rollover_overdue_planned_expenses(db, user_id=uid)
        if ym:
            items = get_planned_expenses_for_month(db, ym.strip(), owner=owner, include_settled=include_settled, user_id=uid)
        else:
            raw = db.list_planned_expenses(owner=owner, status=None if include_settled else "pending", user_id=uid)
            from .planning import GROUP_BY_KEY
            items = [
                {
                    **x,
                    "group_label": GROUP_BY_KEY.get(x["group_key"], GROUP_BY_KEY["other"])["label"],
                    "group_short_label": GROUP_BY_KEY.get(x["group_key"], GROUP_BY_KEY["other"])["short_label"],
                }
                for x in raw
            ]
        total_pending = sum(int(x["amount_cents"]) for x in items if x["status"] == "pending")
        return {"items": items, "total_pending_cents": total_pending}

    @app.post("/api/planned-expenses")
    async def api_create_planned_expense(
        payload: PlannedExpenseCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now = int(time.time() * 1000)
        cur_ym = dt.datetime.now(TZ_SHANGHAI).strftime("%Y-%m")
        target_ym = payload.target_ym or cur_ym
        cat = payload.category.strip() or default_category_for_group(payload.group_key)
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO planned_expenses (
                    user_id, title, amount_cents, group_key, category, owner,
                    target_ym, expected_date, status, auto_rollover, rollover_count,
                    note, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, 0, ?, ?, ?)
                """,
                (
                    uid,
                    payload.title.strip(),
                    payload.amount_cents,
                    payload.group_key,
                    cat,
                    payload.owner,
                    target_ym,
                    payload.expected_date.strip()[:10],
                    1 if payload.auto_rollover else 0,
                    payload.note.strip()[:160],
                    now,
                    now,
                ),
            )
            new_id = int(cur.lastrowid)
        item = db.find_planned_expense(new_id, user_id=uid)
        return {"ok": True, "item": item}

    @app.put("/api/planned-expenses/{item_id}")
    async def api_update_planned_expense(
        item_id: int,
        payload: PlannedExpenseUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_planned_expense(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="计划预付款不存在")
        data = payload.model_dump(exclude_none=True)
        if not data:
            return {"ok": True, "item": existing}
        if "auto_rollover" in data:
            data["auto_rollover"] = 1 if data["auto_rollover"] else 0
        if "group_key" in data and "category" not in data:
            data["category"] = default_category_for_group(data["group_key"])
        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(f"UPDATE planned_expenses SET {set_sql} WHERE id = ? AND user_id = ?", list(data.values()) + [item_id, uid])
        return {"ok": True, "item": db.find_planned_expense(item_id, user_id=uid)}

    @app.post("/api/planned-expenses/{item_id}/settle")
    async def api_settle_planned_expense(
        item_id: int,
        payload: PlannedExpenseSettleRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_planned_expense(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="计划预付款不存在")
        now = int(time.time() * 1000)
        linked_tx_id = existing.get("linked_tx_id")
        created_tx = None
        if payload.create_transaction and existing["status"] == "pending":
            amt = payload.actual_amount_cents or int(existing["amount_cents"])
            tx_payload = TransactionIngest(
                client_event_id=f"planned-{uid}-{item_id}-{uuid.uuid4().hex[:10]}",
                occurred_at=now,
                amount_cents=amt,
                direction="expense",
                channel="manual",
                payment_method="计划预付转实付",
                merchant=existing["title"],
                category=existing["category"] or default_category_for_group(existing["group_key"]),
                purpose=existing["title"],
                purpose_source="user",
                device_name="计划预付",
                owner=existing["owner"],
            )
            _, _, created_tx = await ingest_transaction(db, tx_payload, user_id=uid)
            linked_tx_id = created_tx["id"]

        with db.connection() as conn:
            conn.execute(
                "UPDATE planned_expenses SET status = 'paid', linked_tx_id = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                (linked_tx_id, now, item_id, uid),
            )
        return {"ok": True, "item": db.find_planned_expense(item_id, user_id=uid), "transaction": created_tx}

    @app.post("/api/planned-expenses/{item_id}/rollover-next")
    async def api_rollover_planned_next_month(
        item_id: int,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_planned_expense(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="计划预付款不存在")
        next_ym = shift_ym(existing["target_ym"], 1)
        now = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute(
                "UPDATE planned_expenses SET target_ym = ?, rollover_count = rollover_count + 1, status = 'pending', updated_at = ? WHERE id = ? AND user_id = ?",
                (next_ym, now, item_id, uid),
            )
        return {"ok": True, "item": db.find_planned_expense(item_id, user_id=uid)}

    @app.delete("/api/planned-expenses/{item_id}")
    async def api_delete_planned_expense(item_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_planned_expense(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="计划预付款不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM planned_expenses WHERE id = ? AND user_id = ?", (item_id, uid))
        return {"ok": True, "id": item_id}

    # --- 云端托管一键迁移：在线原子 SQLite 备份 & 完整迁移包导出（仅管理员，下载后自动粉碎 /tmp 临时文件） ---
    @app.get("/api/admin/backup")
    async def download_sqlite_backup(_: Dict[str, Any] = Depends(require_admin)) -> FileResponse:
        stamp = dt.datetime.now(TZ_SHANGHAI).strftime("%Y%m%d-%H%M")
        ext = ".db.enc" if db.is_encrypted else ".db"
        fd, tmp_path = tempfile.mkstemp(prefix=f"auto_ledger_backup_{stamp}_", suffix=ext)
        os.close(fd)
        os.chmod(tmp_path, 0o600)
        db.create_atomic_backup(tmp_path)
        os.chmod(tmp_path, 0o600)
        return FileResponse(
            tmp_path,
            media_type="application/octet-stream",
            filename=f"auto-ledger-backup-{stamp}{ext}",
            background=BackgroundTask(_safe_unlink, tmp_path),
        )

    @app.get("/api/admin/backups")
    async def admin_list_encrypted_backups(_: Dict[str, Any] = Depends(require_admin)) -> Dict[str, Any]:
        return {
            "encrypted": bool(db.is_encrypted),
            "backups": list_encrypted_snapshots(backups_dir),
        }

    @app.post("/api/admin/backups/now")
    async def admin_trigger_encrypted_backup(_: Dict[str, Any] = Depends(require_admin)) -> Dict[str, Any]:
        if not db.is_encrypted:
            raise HTTPException(status_code=400, detail="当前未开启 ALDB1 全库落盘加密，请使用 /api/admin/backup 导出")
        dest = create_encrypted_snapshot(db, backups_dir=backups_dir, keep_days=7)
        if dest is None or not dest.exists():
            raise HTTPException(status_code=500, detail="加密快照生成失败")
        st = dest.stat()
        return {
            "ok": True,
            "file_name": dest.name,
            "size_bytes": int(st.st_size),
            "modified_at": int(st.st_mtime * 1000),
            "backups": list_encrypted_snapshots(backups_dir),
        }

    @app.get("/api/admin/export-bundle")
    async def download_cloud_migration_bundle(_: Dict[str, Any] = Depends(require_admin)) -> FileResponse:
        stamp = dt.datetime.now(TZ_SHANGHAI).strftime("%Y%m%d-%H%M")
        ext = ".db.enc" if db.is_encrypted else ".db"
        fd_db, tmp_db = tempfile.mkstemp(prefix=f"bundle_db_{stamp}_", suffix=ext)
        os.close(fd_db)
        fd_tar, tmp_tar = tempfile.mkstemp(prefix=f"auto-ledger-cloud-bundle-{stamp}_", suffix=".tar.gz")
        os.close(fd_tar)
        try:
            os.chmod(tmp_db, 0o600)
            os.chmod(tmp_tar, 0o600)
            db.create_atomic_backup(tmp_db)
            with tarfile.open(tmp_tar, "w:gz") as tar:
                tar.add(tmp_db, arcname=f"data/auto_ledger{ext}")
                rules_file = updates_dir / "rules.json"
                if rules_file.exists():
                    tar.add(str(rules_file), arcname="data/updates/rules.json")
            os.chmod(tmp_tar, 0o600)
        finally:
            _safe_unlink(tmp_db)
        return FileResponse(
            tmp_tar,
            media_type="application/gzip",
            filename=f"auto-ledger-cloud-bundle-{stamp}.tar.gz",
            background=BackgroundTask(_safe_unlink, tmp_tar),
        )

    # --- 会员续费与到期提醒管理 ---
    @app.get("/api/subscriptions")
    async def list_subscriptions(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        items = [enrich_subscription(s) for s in db.list_subscriptions(user_id=uid)]
        items.sort(key=lambda x: (not x["enabled"], x["days_left"]))
        due_soon_count = sum(1 for x in items if x["is_due_soon"])
        monthly_auto_cents = sum(
            int(x["amount_cents"])
            if x["billing_cycle"] == "monthly"
            else (int(x["amount_cents"]) // 3 if x["billing_cycle"] == "quarterly" else (int(x["amount_cents"]) // 12 if x["billing_cycle"] == "yearly" else 0))
            for x in items
            if x["enabled"] and x["plan_renew"]
        )
        return {
            "items": items,
            "due_soon_count": due_soon_count,
            "monthly_auto_estimate_cents": monthly_auto_cents,
        }

    @app.post("/api/subscriptions/parse-screenshot")
    async def api_parse_subscription_screenshot(
        payload: ScreenshotParseRequest,
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        safe_base_url = ""
        if payload.client_llm_base_url.strip():
            try:
                safe_base_url = validate_public_https_url(payload.client_llm_base_url)
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=f"自定义大模型地址不安全：{exc}")
        settings = db.get_settings()
        parsed = await parse_subscription_screenshot(
            settings=settings,
            image_base64=payload.image_base64,
            mime_type=payload.mime_type,
            ocr_lines=payload.ocr_lines,
            client_api_key=payload.client_llm_api_key,
            client_base_url=safe_base_url,
            client_model=payload.client_llm_model,
        )
        return {"ok": True, "parsed": parsed}

    @app.post("/api/vision/smart-parse")
    async def api_smart_parse_screenshot(
        payload: ScreenshotParseRequest,
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        safe_base_url = ""
        if payload.client_llm_base_url.strip():
            try:
                safe_base_url = validate_public_https_url(payload.client_llm_base_url)
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=f"自定义大模型地址不安全：{exc}")
        settings = db.get_settings()
        parsed = await smart_parse_screenshot(
            settings=settings,
            image_base64=payload.image_base64,
            mime_type=payload.mime_type,
            ocr_lines=payload.ocr_lines,
            client_api_key=payload.client_llm_api_key,
            client_base_url=safe_base_url,
            client_model=payload.client_llm_model,
        )
        return {"ok": True, "result": parsed}

    @app.post("/api/subscriptions/estimate-price")
    async def api_estimate_subscription_price(
        payload: PriceEstimateRequest,
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        settings = db.get_settings()
        est = await estimate_subscription_price_online(
            name=payload.name.strip(),
            billing_cycle=payload.billing_cycle,
            settings=settings,
        )
        return {"ok": True, **est}

    @app.post("/api/subscriptions")
    async def create_subscription(
        payload: SubscriptionCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now = int(time.time() * 1000)
        renew_mode = payload.renew_mode or ("auto" if (payload.auto_renew is None or payload.auto_renew) else "manual")
        auto_renew_flag = renew_mode == "auto"
        plan_renew_flag = payload.plan_renew if payload.plan_renew is not None else auto_renew_flag

        amount_cents = payload.amount_cents
        price_estimated = payload.price_estimated
        price_source = payload.price_source.strip()[:120]

        # 若未填写续费价格（0元），自动联网抓取预估价
        if amount_cents <= 0:
            est = await estimate_subscription_price_online(
                name=payload.name.strip(),
                billing_cycle=payload.billing_cycle,
                settings=db.get_settings(),
            )
            if int(est.get("amount_cents") or 0) > 0:
                amount_cents = int(est["amount_cents"])
                price_estimated = True
                price_source = str(est.get("price_source") or "联网抓取预估")[:120]

        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO subscriptions (
                    user_id, name, amount_cents, billing_cycle, expire_date, auto_renew,
                    renew_mode, plan_renew, price_estimated, price_source,
                    remind_days_before, category, owner, note, enabled, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    uid,
                    payload.name.strip(),
                    amount_cents,
                    payload.billing_cycle,
                    payload.expire_date.strip(),
                    1 if auto_renew_flag else 0,
                    renew_mode,
                    1 if plan_renew_flag else 0,
                    1 if price_estimated else 0,
                    price_source,
                    payload.remind_days_before,
                    payload.category.strip() or "娱乐",
                    payload.owner,
                    payload.note.strip()[:160],
                    1 if payload.enabled else 0,
                    now,
                    now,
                ),
            )
            new_id = int(cur.lastrowid)
        sub = db.find_subscription(new_id, user_id=uid)
        return {"ok": True, "subscription": enrich_subscription(sub) if sub else None}

    @app.put("/api/subscriptions/{sub_id}")
    async def update_subscription(
        sub_id: int,
        payload: SubscriptionUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_subscription(sub_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="会员订阅不存在")
        data = payload.model_dump(exclude_none=True)
        if not data:
            return {"ok": True, "subscription": enrich_subscription(existing)}

        # 保持 renew_mode 与 auto_renew 严格同步
        if "renew_mode" in data:
            rm = data["renew_mode"]
            data["auto_renew"] = 1 if rm == "auto" else 0
            if "plan_renew" not in data:
                data["plan_renew"] = 1 if rm == "auto" else 0
        elif "auto_renew" in data:
            ar = bool(data["auto_renew"])
            data["auto_renew"] = 1 if ar else 0
            data["renew_mode"] = "auto" if ar else "manual"
            if "plan_renew" not in data:
                data["plan_renew"] = 1 if ar else 0

        if "plan_renew" in data:
            data["plan_renew"] = 1 if data["plan_renew"] else 0
        if "price_estimated" in data:
            data["price_estimated"] = 1 if data["price_estimated"] else 0
        if "enabled" in data:
            data["enabled"] = 1 if data["enabled"] else 0
        if "price_source" in data:
            data["price_source"] = str(data["price_source"]).strip()[:120]

        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(f"UPDATE subscriptions SET {set_sql} WHERE id = ? AND user_id = ?", list(data.values()) + [sub_id, uid])
        updated = db.find_subscription(sub_id, user_id=uid)
        return {"ok": True, "subscription": enrich_subscription(updated) if updated else None}

    @app.get("/api/subscriptions/{sub_id}/candidate-bills")
    async def list_subscription_candidate_bills(
        sub_id: int,
        days_back: int = Query(default=35, ge=1, le=90),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_subscription(sub_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="会员订阅不存在")
        today = dt.datetime.now(TZ_SHANGHAI).date()
        candidates = find_recent_candidate_bills_for_subscription(
            db, existing, user_id=uid, days_back=days_back, limit=5
        )
        default_next_expire = advance_expire_date(
            existing.get("expire_date", ""),
            existing.get("billing_cycle") or "monthly",
            today,
        )
        return {
            "ok": True,
            "subscription_id": sub_id,
            "default_next_expire_date": default_next_expire,
            "candidates": candidates,
        }

    @app.post("/api/subscriptions/{sub_id}/renew")
    async def renew_subscription_manually(
        sub_id: int,
        payload: SubscriptionRenewRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_subscription(sub_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="会员订阅不存在")

        today = dt.datetime.now(TZ_SHANGHAI).date()
        now_ms = int(time.time() * 1000)
        matched_tx: Optional[Dict[str, Any]] = None
        if payload.matched_tx_id is not None:
            with db.connection() as conn:
                row = conn.execute(
                    "SELECT * FROM transactions WHERE id = ? AND user_id = ? AND is_deleted = 0",
                    (payload.matched_tx_id, uid),
                ).fetchone()
            if not row:
                raise HTTPException(status_code=404, detail="关联的账单不存在或已删除")
            matched_tx = dict(row)

        if matched_tx is not None:
            tx_ts = int(matched_tx.get("occurred_at") or now_ms)
            tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
            actual_cents = (
                int(payload.amount_cents)
                if payload.amount_cents is not None and payload.amount_cents > 0
                else int(matched_tx.get("amount_cents") or existing.get("amount_cents") or 0)
            )
            merchant_label = (matched_tx.get("merchant") or "").strip()[:24]
            price_source = (
                f"关联账单「{merchant_label}」({tx_date.strftime('%Y-%m-%d')})"
                if merchant_label
                else f"关联账单校准 ({tx_date.strftime('%Y-%m-%d')})"
            )
            renewed_at_ms = tx_ts
        else:
            tx_date = today
            actual_cents = (
                int(payload.amount_cents)
                if payload.amount_cents is not None and payload.amount_cents > 0
                else int(existing.get("amount_cents") or 0)
            )
            price_source = f"手动确认续费 ({today.strftime('%Y-%m-%d')})"
            renewed_at_ms = now_ms

        renewal_info = apply_subscription_renewal(
            db,
            existing,
            actual_cents=actual_cents,
            tx_date=tx_date,
            renewed_at_ms=renewed_at_ms,
            price_source=price_source,
            new_expire_date=payload.new_expire_date,
        )

        # 若未关联已有账单且用户明确勾选“同时记一笔支出”，自动补记一笔（不再重复触发订阅顺延）
        created_tx: Optional[Dict[str, Any]] = None
        if matched_tx is None and payload.record_expense and actual_cents > 0:
            tx_payload = TransactionIngest(
                client_event_id=f"sub-renew-{sub_id}-{now_ms}-{secrets.token_hex(3)}",
                occurred_at=now_ms,
                amount_cents=actual_cents,
                direction="expense",
                channel="manual",
                payment_method=payload.payment_method.strip() or "会员续费",
                merchant=existing["name"],
                category=existing.get("category") or "娱乐",
                purpose=payload.note.strip() or f"会员续费 · {existing['name']}",
                purpose_source="user",
                device_name="subscription_renew",
                owner=existing.get("owner") or "me",
            )
            _, _, created_tx = await ingest_transaction(db, tx_payload, user_id=uid)

        updated = db.find_subscription(sub_id, user_id=uid)
        return {
            "ok": True,
            "renewal": renewal_info,
            "subscription": enrich_subscription(updated, today) if updated else None,
            "matched_tx_id": matched_tx["id"] if matched_tx else None,
            "created_transaction_id": created_tx["id"] if created_tx else None,
        }

    @app.delete("/api/subscriptions/{sub_id}")
    async def delete_subscription(sub_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_subscription(sub_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="会员订阅不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM subscriptions WHERE id = ? AND user_id = ?", (sub_id, uid))
        return {"ok": True, "id": sub_id}

    # --- 电话费与话费余额管理（归属会员订阅页，自动按扣费日扣月租 + 固定金额手动一键充值 + 联动首页预扣） ---
    @app.get("/api/phone-plans")
    async def list_phone_plans(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        sync_phone_plan_deductions(db, user_id=uid, today=today)
        items = [enrich_phone_plan(p, today) for p in db.list_phone_plans(user_id=uid)]
        return {"items": items}

    @app.post("/api/phone-plans")
    async def create_phone_plan(
        payload: PhonePlanCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        now = int(time.time() * 1000)
        cat = payload.category if payload.category in VALID_CATEGORIES else "居家"
        deduct_mode = payload.deduct_mode if payload.deduct_mode in ("monthly", "daily") else "monthly"
        init_ym = initial_deducted_ym(payload.billing_day, today)
        init_date = today.strftime("%Y-%m-%d") if deduct_mode == "daily" else ""
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO phone_plans (
                    user_id, name, carrier, phone_tail, plan_description,
                    monthly_fee_cents, recharge_amount_cents, balance_cents,
                    billing_day, deduct_mode, low_balance_threshold_cents, remind_days_before,
                    category, owner, note, enabled, last_deducted_ym, last_deducted_date,
                    last_recharged_at, last_recharged_tx_id, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                """,
                (
                    uid,
                    payload.name.strip(),
                    payload.carrier.strip(),
                    payload.phone_tail.strip(),
                    payload.plan_description.strip(),
                    payload.monthly_fee_cents,
                    payload.recharge_amount_cents,
                    payload.balance_cents,
                    payload.billing_day,
                    deduct_mode,
                    payload.low_balance_threshold_cents,
                    payload.remind_days_before,
                    cat,
                    payload.owner,
                    payload.note.strip(),
                    1 if payload.enabled else 0,
                    init_ym,
                    init_date,
                    now,
                    now,
                ),
            )
            pid = cur.lastrowid
        created = db.find_phone_plan(pid, user_id=uid)
        return {"ok": True, "phone_plan": enrich_phone_plan(created, today) if created else None}

    @app.put("/api/phone-plans/{plan_id}")
    async def update_phone_plan(
        plan_id: int,
        payload: PhonePlanUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_phone_plan(plan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="电话卡配置不存在")
        data = payload.model_dump(exclude_none=True)
        if not data:
            return {"ok": True, "phone_plan": enrich_phone_plan(existing)}

        today = dt.datetime.now(TZ_SHANGHAI).date()
        for str_key in ("name", "carrier", "phone_tail", "plan_description", "note"):
            if str_key in data:
                data[str_key] = str(data[str_key]).strip()
        if "category" in data and data["category"] not in VALID_CATEGORIES:
            data["category"] = "居家"
        if "enabled" in data:
            data["enabled"] = 1 if data["enabled"] else 0

        # 手动校准余额、更改扣费日或切换扣费模式时，同步重置扣费基准日/月，避免误触发回溯补扣
        if "balance_cents" in data or "billing_day" in data or "deduct_mode" in data:
            new_bday = int(data.get("billing_day", existing["billing_day"]))
            new_mode = str(data.get("deduct_mode", existing.get("deduct_mode") or "monthly"))
            data["last_deducted_ym"] = initial_deducted_ym(new_bday, today)
            if new_mode == "daily":
                data["last_deducted_date"] = today.strftime("%Y-%m-%d")

        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE phone_plans SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [plan_id, uid],
            )
        updated = db.find_phone_plan(plan_id, user_id=uid)
        return {"ok": True, "phone_plan": enrich_phone_plan(updated, today) if updated else None}

    @app.get("/api/phone-plans/{plan_id}/candidate-bills")
    async def list_phone_plan_candidate_bills(
        plan_id: int,
        days_back: int = Query(default=35, ge=1, le=90),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_phone_plan(plan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="电话卡配置不存在")
        candidates = find_recent_candidate_bills_for_phone_plan(
            db, existing, user_id=uid, days_back=days_back, limit=5
        )
        return {"ok": True, "phone_plan_id": plan_id, "candidates": candidates}

    @app.post("/api/phone-plans/{plan_id}/recharge")
    async def recharge_phone_plan(
        plan_id: int,
        payload: PhonePlanRechargeRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        sync_phone_plan_deductions(db, user_id=uid, today=today)
        existing = db.find_phone_plan(plan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="电话卡配置不存在")

        matched_tx: Optional[Dict[str, Any]] = None
        if payload.matched_tx_id is not None:
            with db.connection() as conn:
                row = conn.execute(
                    "SELECT * FROM transactions WHERE id = ? AND user_id = ? AND is_deleted = 0",
                    (payload.matched_tx_id, uid),
                ).fetchone()
            if not row:
                raise HTTPException(status_code=404, detail="关联的话费账单不存在或已删除")
            matched_tx = dict(row)

        if matched_tx is not None:
            inferred_face = infer_phone_recharge_face_cents(
                int(matched_tx.get("amount_cents") or 0),
                int(existing["recharge_amount_cents"]),
            )
            add_cents = int(payload.amount_cents or inferred_face or existing["recharge_amount_cents"])
        else:
            add_cents = int(payload.amount_cents or existing["recharge_amount_cents"])
        if add_cents <= 0:
            raise HTTPException(status_code=400, detail="充值金额必须大于 0")

        now_ms = int(time.time() * 1000)
        new_bal = int(existing["balance_cents"]) + add_cents
        linked_tx_id = int(matched_tx["id"]) if matched_tx else int(existing.get("last_recharged_tx_id") or 0)
        recharged_ts = int(matched_tx.get("occurred_at") or now_ms) if matched_tx else now_ms
        with db.connection() as conn:
            conn.execute(
                """
                UPDATE phone_plans
                SET balance_cents = ?,
                    last_recharged_at = ?,
                    last_recharged_tx_id = ?,
                    updated_at = ?
                WHERE id = ? AND user_id = ?
                """,
                (new_bal, recharged_ts, linked_tx_id, now_ms, plan_id, uid),
            )

        created_tx: Optional[Dict[str, Any]] = None
        if matched_tx is None and payload.record_expense:
            tx_payload = TransactionIngest(
                client_event_id=f"phone-recharge-{plan_id}-{now_ms}-{secrets.token_hex(3)}",
                occurred_at=now_ms,
                amount_cents=add_cents,
                direction="expense",
                channel="manual",
                payment_method=payload.payment_method.strip() or "话费充值",
                merchant=existing["carrier"] or existing["name"],
                category=existing["category"] or "居家",
                purpose=payload.note.strip() or f"话费充值 · {existing['name']}",
                purpose_source="user",
                device_name="phone_plan",
                owner=existing["owner"] or "me",
            )
            _, _, created_tx = await ingest_transaction(db, tx_payload, user_id=uid)

        updated = db.find_phone_plan(plan_id, user_id=uid)
        return {
            "ok": True,
            "recharged_cents": add_cents,
            "matched_tx_id": matched_tx["id"] if matched_tx else None,
            "phone_plan": enrich_phone_plan(updated, today) if updated else None,
            "transaction": created_tx,
            "created_transaction_id": created_tx["id"] if created_tx else None,
        }

    @app.delete("/api/phone-plans/{plan_id}")
    async def delete_phone_plan(plan_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_phone_plan(plan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="电话卡配置不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM phone_plans WHERE id = ? AND user_id = ?", (plan_id, uid))
        return {"ok": True, "id": plan_id}

    # --- 白条 / 月付 / 信用账单管理（展示在会员页，自动联动月账单待扣） ---
    @app.get("/api/credit-bills")
    async def list_credit_bills(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        items = [enrich_credit_bill(b, today) for b in db.list_credit_bills(user_id=uid)]
        return {"items": items}

    @app.post("/api/credit-bills")
    async def create_credit_bill(
        payload: CreditBillCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now_ms = int(time.time() * 1000)
        today = dt.datetime.now(TZ_SHANGHAI).date()
        norm_bills = normalize_monthly_bills([m.model_dump() for m in payload.monthly_bills], payload.repay_day)
        bills_json = json.dumps(
            [{"ym": m["ym"], "amount_cents": m["amount_cents"], "paid": m["paid"], "note": m["note"]} for m in norm_bills],
            ensure_ascii=False,
        )
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO credit_bills (
                    user_id, name, provider, repay_day, auto_repay, repay_account,
                    credit_limit_cents, available_limit_cents, monthly_bills_json,
                    remind_days_before, category, owner, note, enabled, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    uid,
                    payload.name.strip(),
                    payload.provider.strip(),
                    payload.repay_day,
                    1 if payload.auto_repay else 0,
                    payload.repay_account.strip(),
                    payload.credit_limit_cents,
                    payload.available_limit_cents,
                    bills_json,
                    payload.remind_days_before,
                    payload.category.strip() or "购物",
                    payload.owner,
                    payload.note.strip(),
                    1 if payload.enabled else 0,
                    now_ms,
                    now_ms,
                ),
            )
            bill_id = int(cur.lastrowid)
        created = db.find_credit_bill(bill_id, user_id=uid)
        return {"ok": True, "credit_bill": enrich_credit_bill(created, today) if created else None}

    @app.put("/api/credit-bills/{bill_id}")
    async def update_credit_bill(
        bill_id: int,
        payload: CreditBillUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_credit_bill(bill_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="信用账单不存在")
        data = payload.model_dump(exclude_none=True)
        eff_repay_day = int(data.get("repay_day") or existing["repay_day"] or 10)
        if "monthly_bills" in data:
            norm = normalize_monthly_bills(data.pop("monthly_bills"), eff_repay_day)
            data["monthly_bills_json"] = json.dumps(
                [{"ym": m["ym"], "amount_cents": m["amount_cents"], "paid": m["paid"], "note": m["note"]} for m in norm],
                ensure_ascii=False,
            )
        if "auto_repay" in data:
            data["auto_repay"] = 1 if data["auto_repay"] else 0
        if "enabled" in data:
            data["enabled"] = 1 if data["enabled"] else 0
        for key in ("name", "provider", "repay_account", "category", "note"):
            if key in data and isinstance(data[key], str):
                data[key] = data[key].strip()
        if not data:
            return {"ok": True, "credit_bill": enrich_credit_bill(existing)}
        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE credit_bills SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [bill_id, uid],
            )
        updated = db.find_credit_bill(bill_id, user_id=uid)
        return {"ok": True, "credit_bill": enrich_credit_bill(updated) if updated else None}

    @app.post("/api/credit-bills/{bill_id}/pay")
    async def pay_credit_bill(
        bill_id: int,
        payload: CreditBillPayRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_credit_bill(bill_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="信用账单不存在")
        today = dt.datetime.now(TZ_SHANGHAI).date()
        enriched = enrich_credit_bill(existing, today)
        bills = list(enriched["monthly_bills"])

        target_ym = (payload.ym or enriched["next_bill_ym"] or "").strip()
        target_item = next((m for m in bills if m["ym"] == target_ym and not m["paid"] and m["amount_cents"] > 0), None)
        if target_item is None:
            raise HTTPException(status_code=400, detail="没有找到待还账单期次")

        paid_cents = int(payload.amount_cents) if payload.amount_cents is not None else int(target_item["amount_cents"])
        if paid_cents >= int(target_item["amount_cents"]):
            paid_cents = int(target_item["amount_cents"])
            target_item["amount_cents"] = 0
            target_item["paid"] = True
        else:
            target_item["amount_cents"] = int(target_item["amount_cents"]) - paid_cents

        bills_json = json.dumps(
            [{"ym": m["ym"], "amount_cents": m["amount_cents"], "paid": m["paid"], "note": m["note"]} for m in bills],
            ensure_ascii=False,
        )
        now_ms = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute(
                "UPDATE credit_bills SET monthly_bills_json = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                (bills_json, now_ms, bill_id, uid),
            )

        created_tx: Optional[Dict[str, Any]] = None
        if payload.record_expense and paid_cents > 0:
            pm = payload.payment_method.strip() or existing.get("repay_account") or existing["name"]
            tx_payload = TransactionIngest(
                client_event_id=f"credit-pay-{bill_id}-{target_ym}-{now_ms}",
                occurred_at=now_ms,
                amount_cents=paid_cents,
                direction="expense",
                channel="manual",
                payment_method=pm,
                merchant=existing["name"],
                category=existing.get("category") or "购物",
                purpose=payload.note.strip() or f"{existing['name']} {target_ym} 还款",
                purpose_source="user",
                device_name="信用账单还款",
                owner=existing.get("owner") or "me",
            )
            _, _, created_tx = await ingest_transaction(db, tx_payload, user_id=uid)

        updated = db.find_credit_bill(bill_id, user_id=uid)
        return {
            "ok": True,
            "paid_ym": target_ym,
            "paid_cents": paid_cents,
            "credit_bill": enrich_credit_bill(updated, today) if updated else None,
            "transaction": created_tx,
            "created_transaction_id": created_tx["id"] if created_tx else None,
        }

    @app.delete("/api/credit-bills/{bill_id}")
    async def delete_credit_bill(bill_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_credit_bill(bill_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="信用账单不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM credit_bills WHERE id = ? AND user_id = ?", (bill_id, uid))
        return {"ok": True, "id": bill_id}

    # --- 朋友借账管理（单期待还，展示在会员页，未还且有预计还款月时自动联动月度应付总计） ---
    @app.get("/api/friend-loans")
    async def list_friend_loans(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        items = [enrich_friend_loan(row, today) for row in db.list_friend_loans(user_id=uid)]
        return {"items": items}

    @app.post("/api/friend-loans")
    async def create_friend_loan(
        payload: FriendLoanCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now_ms = int(time.time() * 1000)
        today = dt.datetime.now(TZ_SHANGHAI).date()
        due_ym, due_date = normalize_due_fields(payload.due_ym, payload.due_date)
        paid_at = now_ms if payload.is_paid else 0
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO friend_loans (
                    user_id, friend_name, title, amount_cents, due_ym, due_date,
                    is_paid, paid_at, remind_days_before, category, owner, note,
                    enabled, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    uid,
                    payload.friend_name.strip(),
                    payload.title.strip(),
                    payload.amount_cents,
                    due_ym,
                    due_date,
                    1 if payload.is_paid else 0,
                    paid_at,
                    payload.remind_days_before,
                    payload.category.strip() or "其他",
                    payload.owner,
                    payload.note.strip(),
                    1 if payload.enabled else 0,
                    now_ms,
                    now_ms,
                ),
            )
            loan_id = int(cur.lastrowid)
        created = db.find_friend_loan(loan_id, user_id=uid)
        return {"ok": True, "friend_loan": enrich_friend_loan(created, today) if created else None}

    @app.put("/api/friend-loans/{loan_id}")
    async def update_friend_loan(
        loan_id: int,
        payload: FriendLoanUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_friend_loan(loan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="朋友借账不存在")
        today = dt.datetime.now(TZ_SHANGHAI).date()
        now_ms = int(time.time() * 1000)
        data = payload.model_dump(exclude_none=True)

        if "due_ym" in data or "due_date" in data:
            raw_ym = data.get("due_ym", existing.get("due_ym", ""))
            raw_date = data.get("due_date", existing.get("due_date", ""))
            due_ym, due_date = normalize_due_fields(str(raw_ym), str(raw_date))
            data["due_ym"] = due_ym
            data["due_date"] = due_date

        if "is_paid" in data:
            is_paid_bool = bool(data["is_paid"])
            data["is_paid"] = 1 if is_paid_bool else 0
            data["paid_at"] = (existing.get("paid_at") or now_ms) if is_paid_bool else 0

        if "enabled" in data:
            data["enabled"] = 1 if data["enabled"] else 0

        for key in ("friend_name", "title", "category", "note"):
            if key in data and isinstance(data[key], str):
                data[key] = data[key].strip()

        if not data:
            return {"ok": True, "friend_loan": enrich_friend_loan(existing, today)}

        data["updated_at"] = now_ms
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE friend_loans SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [loan_id, uid],
            )
        updated = db.find_friend_loan(loan_id, user_id=uid)
        return {"ok": True, "friend_loan": enrich_friend_loan(updated, today) if updated else None}

    @app.post("/api/friend-loans/{loan_id}/status")
    async def set_friend_loan_status(
        loan_id: int,
        payload: FriendLoanStatusRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_friend_loan(loan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="朋友借账不存在")
        today = dt.datetime.now(TZ_SHANGHAI).date()
        now_ms = int(time.time() * 1000)
        is_paid_int = 1 if payload.is_paid else 0
        paid_at = now_ms if payload.is_paid else 0

        with db.connection() as conn:
            conn.execute(
                "UPDATE friend_loans SET is_paid = ?, paid_at = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                (is_paid_int, paid_at, now_ms, loan_id, uid),
            )

        created_tx: Optional[Dict[str, Any]] = None
        if payload.is_paid and payload.record_expense and int(existing.get("amount_cents") or 0) > 0:
            friend_name = str(existing.get("friend_name") or "朋友").strip()
            title = str(existing.get("title") or "").strip()
            purpose = payload.note.strip() or (f"还 {friend_name} · {title}" if title else f"还 {friend_name} 借账")
            tx_payload = TransactionIngest(
                client_event_id=f"friend-loan-pay-{loan_id}-{now_ms}",
                occurred_at=now_ms,
                amount_cents=int(existing["amount_cents"]),
                direction="expense",
                channel="manual",
                payment_method=payload.payment_method.strip() or "朋友还款",
                merchant=friend_name,
                category=existing.get("category") or "其他",
                purpose=purpose,
                purpose_source="user",
                device_name="朋友借账还款",
                owner=existing.get("owner") or "me",
            )
            _, _, created_tx = await ingest_transaction(db, tx_payload, user_id=uid)

        updated = db.find_friend_loan(loan_id, user_id=uid)
        return {
            "ok": True,
            "friend_loan": enrich_friend_loan(updated, today) if updated else None,
            "transaction": created_tx,
            "created_transaction_id": created_tx["id"] if created_tx else None,
        }

    @app.delete("/api/friend-loans/{loan_id}")
    async def delete_friend_loan(loan_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_friend_loan(loan_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="朋友借账不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM friend_loans WHERE id = ? AND user_id = ?", (loan_id, uid))
        return {"ok": True, "id": loan_id}

    # --- 快递取件码自动记住与首页管理（支持未取 / 已取双向切换 + 24h 防重） ---
    @app.get("/api/pickup-codes")
    async def list_pickup_codes(
        include_picked: bool = Query(default=True),
        limit: int = Query(default=80, ge=1, le=200),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        items = db.list_pickup_codes(user_id=uid, include_picked=include_picked, limit=limit)
        all_rows = items if include_picked else db.list_pickup_codes(user_id=uid, include_picked=True, limit=200)
        unpicked_count = sum(1 for x in all_rows if not x.get("is_picked"))
        picked_count = sum(1 for x in all_rows if x.get("is_picked"))
        return {
            "items": items,
            "unpicked_count": unpicked_count,
            "picked_count": picked_count,
        }

    @app.post("/api/pickup-codes")
    async def create_pickup_code(
        payload: PickupCodeCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now_ms = int(time.time() * 1000)
        norm_code = payload.code.strip()
        if not norm_code:
            raise HTTPException(status_code=400, detail="取件码不能为空")
        recv_at = int(payload.received_at) if payload.received_at and payload.received_at > 0 else now_ms

        dup = db.find_recent_duplicate_pickup_code(user_id=uid, code=norm_code, received_at=recv_at)
        if dup is not None:
            # 若已有同码未取记录但新来源补全了驿站/快递信息，则顺便补齐空字段
            patch_fields: Dict[str, Any] = {}
            if not dup.get("station") and payload.station.strip():
                patch_fields["station"] = payload.station.strip()
            if not dup.get("carrier") and payload.carrier.strip():
                patch_fields["carrier"] = payload.carrier.strip()
            if not dup.get("raw_text") and payload.raw_text.strip():
                patch_fields["raw_text"] = payload.raw_text.strip()[:500]
            if patch_fields:
                patch_fields["updated_at"] = now_ms
                set_sql = ", ".join(f"{k} = ?" for k in patch_fields.keys())
                with db.connection() as conn:
                    conn.execute(
                        f"UPDATE pickup_codes SET {set_sql} WHERE id = ? AND user_id = ?",
                        list(patch_fields.values()) + [dup["id"], uid],
                    )
                dup = db.find_pickup_code(dup["id"], user_id=uid) or dup
            return {"ok": True, "deduplicated": True, "pickup_code": dup}

        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO pickup_codes (
                    user_id, code, station, carrier, raw_text, sender,
                    source_device, received_at, is_picked, picked_at, note,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?, ?)
                """,
                (
                    uid,
                    norm_code,
                    payload.station.strip(),
                    payload.carrier.strip(),
                    payload.raw_text.strip()[:500],
                    payload.sender.strip(),
                    payload.source_device.strip(),
                    recv_at,
                    payload.note.strip(),
                    now_ms,
                    now_ms,
                ),
            )
            item_id = int(cur.lastrowid)
        created = db.find_pickup_code(item_id, user_id=uid)
        return {"ok": True, "deduplicated": False, "pickup_code": created}

    @app.put("/api/pickup-codes/{item_id}")
    async def update_pickup_code(
        item_id: int,
        payload: PickupCodeUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_pickup_code(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="取件码记录不存在")
        data = payload.model_dump(exclude_none=True)
        now_ms = int(time.time() * 1000)
        if "code" in data:
            data["code"] = data["code"].strip()
            if not data["code"]:
                raise HTTPException(status_code=400, detail="取件码不能为空")
        for key in ("station", "carrier", "note"):
            if key in data:
                data[key] = data[key].strip()
        if "is_picked" in data:
            is_picked = bool(data["is_picked"])
            data["is_picked"] = 1 if is_picked else 0
            data["picked_at"] = now_ms if is_picked else 0
        if not data:
            return {"ok": True, "pickup_code": existing}
        data["updated_at"] = now_ms
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE pickup_codes SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [item_id, uid],
            )
        updated = db.find_pickup_code(item_id, user_id=uid)
        return {"ok": True, "pickup_code": updated}

    @app.post("/api/pickup-codes/{item_id}/status")
    async def set_pickup_code_status(
        item_id: int,
        payload: PickupCodeStatusRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_pickup_code(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="取件码记录不存在")
        now_ms = int(time.time() * 1000)
        is_picked_int = 1 if payload.is_picked else 0
        picked_at = now_ms if payload.is_picked else 0
        with db.connection() as conn:
            conn.execute(
                "UPDATE pickup_codes SET is_picked = ?, picked_at = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                (is_picked_int, picked_at, now_ms, item_id, uid),
            )
        updated = db.find_pickup_code(item_id, user_id=uid)
        return {"ok": True, "pickup_code": updated}

    @app.delete("/api/pickup-codes/{item_id}")
    async def delete_pickup_code(item_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_pickup_code(item_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="取件码记录不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM pickup_codes WHERE id = ? AND user_id = ?", (item_id, uid))
        return {"ok": True, "id": item_id}

    @app.post("/api/pickup-codes/clear-picked")
    async def clear_picked_codes(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        with db.connection() as conn:
            cur = conn.execute("DELETE FROM pickup_codes WHERE user_id = ? AND is_picked = 1", (uid,))
            deleted = int(cur.rowcount or 0)
        return {"ok": True, "deleted": deleted}

    # --- 多截图历史账单导入（跨图自动去重合并 + 与软件内现有账本冲突比对，由用户决定保留版本） ---
    @app.post("/api/import/preview-screenshots")
    async def preview_history_import(
        payload: HistoryImportPreviewRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        screenshots_dicts = [s.model_dump() for s in payload.screenshots]

        raw_candidates: List[Dict[str, Any]] = []
        used_engine = "rule"
        if payload.use_llm:
            safe_client_url = ""
            if payload.client_llm_base_url.strip():
                try:
                    safe_client_url = validate_public_https_url(payload.client_llm_base_url)
                except ValueError as exc:
                    raise HTTPException(status_code=400, detail=f"自定义大模型地址不安全：{exc}")
            llm_items = await try_parse_screenshots_with_llm(
                screenshots=screenshots_dicts,
                db=db,
                owner=payload.owner,
                user_id=uid,
                today=today,
                client_api_key=payload.client_llm_api_key,
                client_base_url=safe_client_url,
                client_model=payload.client_llm_model,
            )
            if llm_items:
                raw_candidates = llm_items
                used_engine = "llm"

        if not raw_candidates:
            for s in screenshots_dicts:
                raw_candidates.extend(
                    parse_ocr_screenshot_lines(
                        image_index=int(s.get("image_index") or 1),
                        ocr_lines=list(s.get("ocr_lines") or []),
                        db=db,
                        owner=payload.owner,
                        user_id=uid,
                        today=today,
                    )
                )

        deduped, cross_dup_removed = deduplicate_candidates_across_screenshots(raw_candidates)
        preview_items = compare_candidates_with_ledger(
            db=db,
            candidates=deduped,
            owner=payload.owner,
            user_id=uid,
        )

        new_count = sum(1 for x in preview_items if x["status"] == "new")
        conflict_count = sum(1 for x in preview_items if x["status"] == "conflict")
        identical_count = sum(1 for x in preview_items if x["status"] == "identical")

        return {
            "ok": True,
            "engine": used_engine,
            "screenshot_count": len(screenshots_dicts),
            "raw_extracted_count": len(raw_candidates),
            "cross_screenshot_deduped": cross_dup_removed,
            "total_unique_count": len(preview_items),
            "new_count": new_count,
            "conflict_count": conflict_count,
            "identical_count": identical_count,
            "items": preview_items,
        }

    @app.post("/api/import/commit")
    async def commit_history_import(
        payload: HistoryImportCommitRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        summary = commit_history_import_decisions(
            db=db,
            decisions=[d.model_dump() for d in payload.decisions],
            owner=payload.owner,
            user_id=uid,
        )
        return {"ok": True, **summary}

    @app.get("/api/import/batches")
    async def get_history_import_batches(
        limit: int = Query(default=30, ge=1, le=100),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        items = list_import_batches(db=db, user_id=uid, limit=limit)
        rollbackable = sum(1 for x in items if x.get("can_rollback"))
        return {"ok": True, "items": items, "rollbackable_count": rollbackable}

    @app.post("/api/import/batches/{batch_key}/rollback")
    async def rollback_history_import_batch(
        batch_key: str,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        try:
            res = rollback_import_batch(db=db, batch_key=batch_key, user_id=uid)
        except LookupError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))
        return {"ok": True, **res}

    # --- 周期性固定账单管理 ---
    @app.get("/api/recurring")
    async def list_recurring(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        return {"items": db.list_recurring_rules(user_id=int(user["id"]))}

    @app.post("/api/recurring")
    async def create_recurring(
        payload: RecurringRuleCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now = int(time.time() * 1000)
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO recurring_rules (
                    user_id, name, amount_cents, direction, category, owner,
                    day_of_month, payment_method, enabled, last_run_ym, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, '', ?, ?)
                """,
                (
                    uid,
                    payload.name.strip(),
                    payload.amount_cents,
                    payload.direction,
                    payload.category.strip() or "居家",
                    payload.owner,
                    payload.day_of_month,
                    payload.payment_method.strip() or "固定账单",
                    1 if payload.enabled else 0,
                    now,
                    now,
                ),
            )
            new_id = int(cur.lastrowid)
        rule = db.find_recurring_rule(new_id, user_id=uid)
        return {"ok": True, "rule": rule}

    @app.put("/api/recurring/{rule_id}")
    async def update_recurring(
        rule_id: int,
        payload: RecurringRuleUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_recurring_rule(rule_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="固定账单规则不存在")
        data = payload.model_dump(exclude_none=True)
        if not data:
            return {"ok": True, "rule": existing}
        if "enabled" in data:
            data["enabled"] = 1 if data["enabled"] else 0
        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(f"UPDATE recurring_rules SET {set_sql} WHERE id = ? AND user_id = ?", list(data.values()) + [rule_id, uid])
        return {"ok": True, "rule": db.find_recurring_rule(rule_id, user_id=uid)}

    @app.delete("/api/recurring/{rule_id}")
    async def delete_recurring(rule_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_recurring_rule(rule_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="固定账单规则不存在")
        with db.connection() as conn:
            conn.execute("DELETE FROM recurring_rules WHERE id = ? AND user_id = ?", (rule_id, uid))
        return {"ok": True, "id": rule_id}

    @app.post("/api/recurring/{rule_id}/trigger")
    async def trigger_recurring_now(rule_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        rule = db.find_recurring_rule(rule_id, user_id=uid)
        if not rule:
            raise HTTPException(status_code=404, detail="固定账单规则不存在")
        tx = await execute_recurring_rule(db, rule, force=True)
        return {"ok": True, "transaction": tx}

    @app.get("/api/stats")
    async def get_stats(
        start_ms: Optional[int] = Query(default=None),
        end_ms: Optional[int] = Query(default=None),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now = dt.datetime.now(TZ_SHANGHAI)
        today_start = int(now.replace(hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)
        week_start = int(
            (now.replace(hour=0, minute=0, second=0, microsecond=0) - dt.timedelta(days=now.weekday())).timestamp() * 1000
        )
        month_start = int(now.replace(day=1, hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)

        q_start = start_ms if start_ms is not None else month_start
        q_end = end_ms if end_ms is not None else int(time.time() * 1000) + 86400_000

        with db.connection() as conn:
            today_rows = conn.execute(
                "SELECT * FROM transactions WHERE is_deleted=0 AND confirm_status='confirmed' AND user_id=? AND owner=? AND tx_kind='normal' AND direction='expense' AND occurred_at>=?",
                (uid, owner, today_start),
            ).fetchall()
            week_rows = conn.execute(
                "SELECT * FROM transactions WHERE is_deleted=0 AND confirm_status='confirmed' AND user_id=? AND owner=? AND tx_kind='normal' AND direction='expense' AND occurred_at>=?",
                (uid, owner, week_start),
            ).fetchall()
            month_rows = conn.execute(
                "SELECT * FROM transactions WHERE is_deleted=0 AND confirm_status='confirmed' AND user_id=? AND owner=? AND tx_kind='normal' AND occurred_at>=?",
                (uid, owner, month_start),
            ).fetchall()
            rows = conn.execute(
                "SELECT * FROM transactions WHERE is_deleted=0 AND confirm_status='confirmed' AND user_id=? AND owner=? AND occurred_at BETWEEN ? AND ?",
                (uid, owner, q_start, q_end),
            ).fetchall()

        today_exp = sum(_effective_expense_cents(db.row_to_tx(r)) for r in today_rows)
        week_exp = sum(_effective_expense_cents(db.row_to_tx(r)) for r in week_rows)
        month_txs = [db.row_to_tx(r) for r in month_rows]
        month_exp = sum(_effective_expense_cents(t) for t in month_txs if t["direction"] == "expense")
        month_inc = sum(int(t["amount_cents"]) for t in month_txs if t["direction"] == "income")

        txs = [db.row_to_tx(r) for r in rows]
        by_cat: Dict[str, int] = {}
        by_day: Dict[str, int] = {}
        by_channel: Dict[str, int] = {}
        merged_count = 0
        range_exp = 0
        range_inc = 0

        for t in txs:
            if len(t["merged_sources"]) > 1:
                merged_count += 1
            if t["tx_kind"] == "normal" and t["direction"] == "expense":
                eff = _effective_expense_cents(t)
                range_exp += eff
                if eff > 0:
                    by_cat[t["category"]] = by_cat.get(t["category"], 0) + eff
                    day_key = dt.datetime.fromtimestamp(t["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).strftime("%m-%d")
                    by_day[day_key] = by_day.get(day_key, 0) + eff
                    by_channel[t["channel"]] = by_channel.get(t["channel"], 0) + eff
            elif t["tx_kind"] == "normal" and t["direction"] == "income":
                range_inc += int(t["amount_cents"])

        categories_sorted = [
            {"category": k, "amount_cents": v, "amount_yuan": round(v / 100.0, 2)}
            for k, v in sorted(by_cat.items(), key=lambda x: x[1], reverse=True)
        ]
        daily_sorted = [
            {"date": k, "amount_cents": v, "amount_yuan": round(v / 100.0, 2)}
            for k, v in sorted(by_day.items())
        ]
        channels_sorted = [
            {"channel": k, "amount_cents": v, "amount_yuan": round(v / 100.0, 2)}
            for k, v in sorted(by_channel.items(), key=lambda x: x[1], reverse=True)
        ]
        custody_bal = compute_custody_balance_cents(db, user_id=uid)

        return {
            "today_expense_yuan": round(today_exp / 100.0, 2),
            "week_expense_yuan": round(week_exp / 100.0, 2),
            "month_expense_yuan": round(month_exp / 100.0, 2),
            "month_income_yuan": round(month_inc / 100.0, 2),
            "custody_balance_yuan": round(custody_bal / 100.0, 2),
            "range_expense_yuan": round(range_exp / 100.0, 2),
            "range_income_yuan": round(range_inc / 100.0, 2),
            "range_count": len(txs),
            "merged_count": merged_count,
            "by_category": categories_sorted,
            "by_day": daily_sorted,
            "by_channel": channels_sorted,
        }

    @app.get("/api/export.csv")
    async def export_csv(
        start_ms: Optional[int] = Query(default=None),
        end_ms: Optional[int] = Query(default=None),
        owner: Optional[str] = Query(default=None),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> StreamingResponse:
        uid = int(user["id"])
        where = ["is_deleted = 0", "confirm_status = 'confirmed'", "user_id = ?"]
        params: List[Any] = [uid]
        if start_ms is not None:
            where.append("occurred_at >= ?")
            params.append(start_ms)
        if end_ms is not None:
            where.append("occurred_at <= ?")
            params.append(end_ms)
        if owner in ("me", "custody"):
            where.append("owner = ?")
            params.append(owner)
        with db.connection() as conn:
            rows = conn.execute(
                f"SELECT * FROM transactions WHERE {' AND '.join(where)} ORDER BY occurred_at DESC",
                params,
            ).fetchall()

        buf = io.StringIO()
        buf.write("\ufeff")
        writer = csv.writer(buf)
        writer.writerow([
            "编号", "时间", "归属", "类型", "方向", "金额(元)", "分类",
            "花销目的/备注", "商户", "支付方式", "主渠道", "来源设备",
            "报销/AA状态", "应收金额(元)", "是否跨端合并"
        ])
        for r in rows:
            t = db.row_to_tx(r)
            tm = dt.datetime.fromtimestamp(t["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).strftime("%Y-%m-%d %H:%M:%S")
            dir_cn = {"expense": "支出", "income": "收入", "transfer": "互转"}.get(t["direction"], t["direction"])
            owner_cn = "我的" if t["owner"] == "me" else "亲属卡/代管"
            kind_cn = {"normal": "普通", "custody_deposit": "代管存入", "custody_withdraw": "代管取回"}.get(t["tx_kind"], t["tx_kind"])
            reimb_cn = {"none": "", "pending": "待报销/AA", "settled": "已核销"}.get(t["reimburse_status"], "")
            writer.writerow([
                t["id"],
                tm,
                owner_cn,
                kind_cn,
                dir_cn,
                f"{t['amount_yuan']:.2f}",
                t["category"],
                t["purpose"],
                t["merchant"],
                t["payment_method"],
                t["channel"],
                t["device_name"],
                reimb_cn,
                f"{t['reimburse_amount_yuan']:.2f}" if t["reimburse_amount_cents"] else "",
                "是" if len(t["merged_sources"]) > 1 else "否",
            ])

        filename = f"auto-ledger-{dt.datetime.now(TZ_SHANGHAI).strftime('%Y%m%d')}.csv"
        return StreamingResponse(
            iter([buf.getvalue()]),
            media_type="text/csv; charset=utf-8",
            headers={"Content-Disposition": f'attachment; filename="{filename}"'},
        )

    def _build_settings_response(user: Dict[str, Any]) -> Dict[str, Any]:
        s = db.get_settings()
        s["llm_api_key_set"] = bool(s["llm_api_key"])
        if s["llm_api_key"]:
            k = s["llm_api_key"]
            s["llm_api_key_masked"] = f"{k[:4]}***{k[-4:]}" if len(k) > 8 else "***"
        else:
            s["llm_api_key_masked"] = ""
        s.pop("llm_api_key", None)
        # 用当前账号自己的预算与代管账户名称覆盖返回，保持每个账号完全独立
        fresh_user = db.find_user_by_id(int(user["id"])) or user
        s["monthly_budget_cents"] = int(fresh_user.get("monthly_budget_cents") or 0)
        s["custody_name"] = str(fresh_user.get("custody_name") or "亲属卡/代管")
        s["is_admin"] = bool(fresh_user.get("is_admin"))
        if not fresh_user.get("is_admin"):
            s["qq_onebot_token"] = ""
            s["registration_invite_code"] = ""
        return s

    @app.get("/api/settings")
    async def get_settings(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        return _build_settings_response(user)

    @app.put("/api/settings")
    async def put_settings(
        payload: SettingsUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        data = payload.model_dump(exclude_none=True)
        # 账号专属配置：任何登录用户均可修改自己的月预算、代管账户名称与我的余额校准基线
        personal_budget = data.get("monthly_budget_cents")
        personal_custody = data.get("custody_name")
        personal_balance = data.pop("my_balance_cents", None)
        personal_balance_reset = bool(data.pop("my_balance_reset", False))
        if (
            personal_budget is not None
            or personal_custody is not None
            or personal_balance is not None
            or personal_balance_reset
        ):
            db.update_user_ledger_profile(
                uid,
                monthly_budget_cents=personal_budget,
                custody_name=personal_custody,
                my_balance_cents=personal_balance,
                my_balance_base_at=int(time.time() * 1000) if personal_balance is not None else None,
                reset_my_balance=personal_balance_reset,
            )

        global_keys = [k for k in data.keys() if k not in ("monthly_budget_cents", "custody_name")]
        if global_keys:
            if not user.get("is_admin"):
                raise HTTPException(status_code=403, detail="仅管理员可修改全局服务器/AI/QQ/邀请码配置")
            if data.get("llm_api_key") == "":
                data.pop("llm_api_key", None)
            elif data.get("llm_api_key") == "__CLEAR__":
                data["llm_api_key"] = ""
            if "llm_model" in data and "llm_vision_model" not in data and "flash" in str(data["llm_model"]).lower():
                data["llm_vision_model"] = data["llm_model"]
            db.update_settings(data)
        elif user.get("is_admin") and data:
            db.update_settings(data)
        return _build_settings_response(user)

    @app.post("/api/settings/test-llm")
    async def test_llm(_: Dict[str, Any] = Depends(require_admin)) -> Dict[str, Any]:
        settings = db.get_settings()
        settings["llm_enabled"] = True
        res = await call_llm_classify(
            settings=settings,
            merchant="瑞幸咖啡",
            amount_cents=990,
            direction="expense",
            channel="wechat",
            occurred_at_ms=int(time.time() * 1000),
        )
        if res is None:
            return {"ok": False, "message": "调用失败，请检查 Base URL、API Key、模型名及容器外网连通性"}
        return {"ok": True, "category": res[0], "purpose": res[1], "message": f"测试成功：{res[0]} / {res[1]}"}

    @app.post("/api/settings/test-qq")
    async def test_qq(
        mode: str = Query(default="ping", pattern="^(ping|daily_report)$"),
        user: Dict[str, Any] = Depends(require_admin),
    ) -> Dict[str, Any]:
        settings = db.get_settings()
        if mode == "daily_report":
            msg = build_summary_text(db, "today", owner="me", user_id=int(user["id"]))
        else:
            msg = "✅ AutoLedger 自动记账后端已成功连通你的 QQ 机器人！\n发送「今日账单」「亲属卡账单」或「账单帮助」试试吧。"
        ok, detail = await send_onebot_message(settings, msg)
        return {"ok": ok, "detail": detail}

    @app.get("/api/memories")
    async def list_memories(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        return {"items": db.list_merchant_memories(user_id=int(user["id"]))}

    @app.put("/api/memories")
    async def upsert_memory(
        req: MerchantMemoryUpsertRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        key = req.merchant_key.strip().lower()
        cat = req.category.strip() or "其他"
        purpose = req.purpose.strip()[:120]
        if len(key) < 2:
            raise HTTPException(status_code=400, detail="商户关键词至少 2 个字符")
        now_ms = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute(
                """
                INSERT INTO merchant_memory(user_id, merchant_key, category, purpose, hit_count, updated_at)
                VALUES (?, ?, ?, ?, 1, ?)
                ON CONFLICT(user_id, merchant_key) DO UPDATE SET
                    category = excluded.category,
                    purpose = excluded.purpose,
                    updated_at = excluded.updated_at
                """,
                (uid, key, cat, purpose, now_ms),
            )
        return {"ok": True, "merchant_key": key, "category": cat, "purpose": purpose}

    @app.delete("/api/memories/{merchant_key:path}")
    async def delete_memory(merchant_key: str, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        with db.connection() as conn:
            conn.execute("DELETE FROM merchant_memory WHERE user_id = ? AND merchant_key = ?", (uid, merchant_key.strip().lower()))
        return {"ok": True}

    # --- 课程表与考试/学习备忘 CRUD + 教务截图 AI 识别 ---

    @app.get("/api/schedule/bundle")
    async def get_schedule_bundle(user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        today = dt.datetime.now(TZ_SHANGHAI).date()
        settings = db.get_schedule_settings(user_id=uid)
        courses = db.list_courses(user_id=uid)
        memos = [enrich_study_memo(m, today) for m in db.list_study_memos(user_id=uid)]
        return {"settings": settings, "courses": courses, "memos": memos}

    @app.put("/api/schedule/settings")
    async def update_schedule_settings_api(
        payload: ScheduleSettingsUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        updated = db.upsert_schedule_settings(
            user_id=uid,
            term_name=payload.term_name,
            term_start_date=payload.term_start_date,
            total_weeks=payload.total_weeks,
            time_slots=[s.model_dump() for s in payload.time_slots] if payload.time_slots else None,
        )
        return {"ok": True, "settings": updated}

    def _insert_course_row(uid: int, payload: CourseItemCreate, now_ms: int) -> Dict[str, Any]:
        ew = max(payload.start_week, payload.end_week)
        color = payload.color_hex.strip()
        if not color.startswith("#") or len(color) != 7:
            color = pick_course_color(payload.name)
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO course_items(
                    user_id, name, room, teacher, day_of_week, start_node, step,
                    start_week, end_week, week_type, color_hex, note, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    uid,
                    payload.name.strip(),
                    payload.room.strip(),
                    payload.teacher.strip(),
                    payload.day_of_week,
                    payload.start_node,
                    payload.step,
                    payload.start_week,
                    ew,
                    payload.week_type,
                    color,
                    payload.note.strip(),
                    now_ms,
                    now_ms,
                ),
            )
            cid = int(cur.lastrowid)
        return db.find_course(cid, user_id=uid)  # type: ignore[return-value]

    @app.post("/api/schedule/courses")
    async def create_course_api(
        payload: CourseItemCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        created = _insert_course_row(uid, payload, int(time.time() * 1000))
        return {"ok": True, "course": created}

    @app.put("/api/schedule/courses/{course_id}")
    async def update_course_api(
        course_id: int,
        payload: CourseItemUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_course(course_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="课程不存在")
        data = payload.model_dump(exclude_none=True)
        for k in ("name", "room", "teacher", "color_hex", "note"):
            if k in data and isinstance(data[k], str):
                data[k] = data[k].strip()
        sw = int(data.get("start_week", existing["start_week"]))
        ew = int(data.get("end_week", existing["end_week"]))
        if ew < sw:
            data["end_week"] = sw
        if "color_hex" in data and (not str(data["color_hex"]).startswith("#") or len(str(data["color_hex"])) != 7):
            data["color_hex"] = pick_course_color(str(data.get("name") or existing["name"]))
        if not data:
            return {"ok": True, "course": existing}
        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE course_items SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [course_id, uid],
            )
        return {"ok": True, "course": db.find_course(course_id, user_id=uid)}

    @app.delete("/api/schedule/courses/{course_id}")
    async def delete_course_api(course_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        with db.connection() as conn:
            cur = conn.execute("DELETE FROM course_items WHERE id = ? AND user_id = ?", (course_id, uid))
        if cur.rowcount <= 0:
            raise HTTPException(status_code=404, detail="课程不存在")
        return {"ok": True}

    @app.post("/api/schedule/courses/import-batch")
    async def import_courses_batch_api(
        req: CourseBatchImportRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now_ms = int(time.time() * 1000)
        if req.term_name and req.term_name.strip():
            db.upsert_schedule_settings(user_id=uid, term_name=req.term_name.strip())
        if req.replace_all:
            with db.connection() as conn:
                conn.execute("DELETE FROM course_items WHERE user_id = ?", (uid,))
            existing_sigs = set()
        else:
            existing_sigs = {
                (
                    c["name"].strip().lower(),
                    int(c["day_of_week"]),
                    int(c["start_node"]),
                    c["week_type"],
                    int(c["start_week"]),
                    int(c["end_week"]),
                )
                for c in db.list_courses(user_id=uid)
            }
        inserted = 0
        skipped = 0
        for item in req.courses:
            sig = (
                item.name.strip().lower(),
                int(item.day_of_week),
                int(item.start_node),
                item.week_type,
                int(item.start_week),
                int(item.end_week),
            )
            if sig in existing_sigs:
                skipped += 1
                continue
            existing_sigs.add(sig)
            _insert_course_row(uid, item, now_ms)
            inserted += 1
        return {
            "ok": True,
            "inserted_count": inserted,
            "skipped_count": skipped,
            "courses": db.list_courses(user_id=uid),
        }

    def _insert_memo_row(uid: int, payload: StudyMemoCreate, now_ms: int) -> Dict[str, Any]:
        color = payload.color_hex.strip()
        if not color.startswith("#") or len(color) != 7:
            color = pick_course_color(payload.course_name or payload.title)
        with db.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO study_memos(
                    user_id, kind, course_name, title, exam_date, start_time, end_time,
                    location, seat, remind_days_before, is_done, color_hex, note, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    uid,
                    payload.kind,
                    payload.course_name.strip(),
                    payload.title.strip(),
                    payload.exam_date.strip(),
                    payload.start_time.strip(),
                    payload.end_time.strip(),
                    payload.location.strip(),
                    payload.seat.strip(),
                    payload.remind_days_before,
                    1 if payload.is_done else 0,
                    color,
                    payload.note.strip(),
                    now_ms,
                    now_ms,
                ),
            )
            mid = int(cur.lastrowid)
        today = dt.datetime.now(TZ_SHANGHAI).date()
        return enrich_study_memo(db.find_study_memo(mid, user_id=uid), today)  # type: ignore[arg-type]

    @app.post("/api/schedule/memos")
    async def create_study_memo_api(
        payload: StudyMemoCreate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        created = _insert_memo_row(uid, payload, int(time.time() * 1000))
        return {"ok": True, "memo": created}

    @app.put("/api/schedule/memos/{memo_id}")
    async def update_study_memo_api(
        memo_id: int,
        payload: StudyMemoUpdate,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        existing = db.find_study_memo(memo_id, user_id=uid)
        if not existing:
            raise HTTPException(status_code=404, detail="考试或备忘不存在")
        data = payload.model_dump(exclude_none=True)
        for k in ("course_name", "title", "exam_date", "start_time", "end_time", "location", "seat", "color_hex", "note"):
            if k in data and isinstance(data[k], str):
                data[k] = data[k].strip()
        if "is_done" in data:
            data["is_done"] = 1 if data["is_done"] else 0
        if not data:
            return {"ok": True, "memo": enrich_study_memo(existing, dt.datetime.now(TZ_SHANGHAI).date())}
        data["updated_at"] = int(time.time() * 1000)
        set_sql = ", ".join(f"{k} = ?" for k in data.keys())
        with db.connection() as conn:
            conn.execute(
                f"UPDATE study_memos SET {set_sql} WHERE id = ? AND user_id = ?",
                list(data.values()) + [memo_id, uid],
            )
        updated = db.find_study_memo(memo_id, user_id=uid)
        return {"ok": True, "memo": enrich_study_memo(updated, dt.datetime.now(TZ_SHANGHAI).date()) if updated else None}

    @app.delete("/api/schedule/memos/{memo_id}")
    async def delete_study_memo_api(memo_id: int, user: Dict[str, Any] = Depends(get_current_user)) -> Dict[str, Any]:
        uid = int(user["id"])
        with db.connection() as conn:
            cur = conn.execute("DELETE FROM study_memos WHERE id = ? AND user_id = ?", (memo_id, uid))
        if cur.rowcount <= 0:
            raise HTTPException(status_code=404, detail="考试或备忘不存在")
        return {"ok": True}

    @app.post("/api/schedule/memos/import-batch")
    async def import_study_memos_batch_api(
        req: StudyMemoBatchImportRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        uid = int(user["id"])
        now_ms = int(time.time() * 1000)
        today = dt.datetime.now(TZ_SHANGHAI).date()
        existing_sigs = {
            (m["title"].strip().lower(), m["exam_date"].strip(), m["start_time"].strip())
            for m in db.list_study_memos(user_id=uid)
        }
        inserted = 0
        skipped = 0
        for item in req.memos:
            sig = (item.title.strip().lower(), item.exam_date.strip(), item.start_time.strip())
            if sig in existing_sigs:
                skipped += 1
                continue
            existing_sigs.add(sig)
            _insert_memo_row(uid, item, now_ms)
            inserted += 1
        memos = [enrich_study_memo(m, today) for m in db.list_study_memos(user_id=uid)]
        return {"ok": True, "inserted_count": inserted, "skipped_count": skipped, "memos": memos}

    @app.post("/api/schedule/parse-screenshot")
    async def api_parse_schedule_screenshot(
        payload: ScheduleScreenshotParseRequest,
        _: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        safe_base_url = ""
        if payload.client_llm_base_url.strip():
            try:
                safe_base_url = validate_public_https_url(payload.client_llm_base_url)
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=f"自定义大模型地址不安全：{exc}")
        settings = db.get_settings()
        parsed = await parse_schedule_screenshot(
            settings=settings,
            image_base64=payload.image_base64,
            mime_type=payload.mime_type,
            ocr_lines=payload.ocr_lines,
            hint=payload.hint,
            client_api_key=payload.client_llm_api_key,
            client_base_url=safe_base_url,
            client_model=payload.client_llm_model,
        )
        return {"ok": True, "result": parsed}

    @app.get("/api/bot/summary")
    async def bot_summary(
        period: str = Query(default="today"),
        owner: str = Query(default="me", pattern="^(me|custody)$"),
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        return {"period": period, "owner": owner, "text": build_summary_text(db, period, owner=owner, user_id=int(user["id"]))}

    @app.post("/api/bot/command")
    async def bot_command(
        req: BotCommandRequest,
        user: Dict[str, Any] = Depends(get_current_user),
    ) -> Dict[str, Any]:
        reply = await handle_bot_command(db, req.text, user_id=int(user["id"]))
        return {"matched": reply is not None, "reply": reply or ""}

    @app.post("/api/bot/onebot-event")
    async def onebot_event(request: Request) -> JSONResponse:
        if resolved_token:
            auth = request.headers.get("authorization", "")
            x_tok = request.headers.get("x-api-token", "")
            q_tok = request.query_params.get("token", "")
            provided = auth[7:].strip() if auth.lower().startswith("bearer ") else (x_tok.strip() or q_tok.strip())
            onebot_tok = db.get_settings().get("qq_onebot_token", "").strip()
            if provided != resolved_token and (not onebot_tok or provided != onebot_tok):
                raise HTTPException(status_code=401, detail="Unauthorized")

        body = await request.json()
        if body.get("post_type") != "message":
            return JSONResponse({})
        raw_msg = str(body.get("raw_message") or "")
        settings = db.get_settings()
        target_id = str(settings.get("qq_target_id") or "").strip()
        if target_id:
            msg_type = body.get("message_type")
            sender_uid = str(body.get("user_id") or "")
            group_id = str(body.get("group_id") or "")
            if msg_type == "private" and sender_uid != target_id:
                return JSONResponse({})
            if msg_type == "group" and group_id != target_id and sender_uid != target_id:
                return JSONResponse({})

        reply = await handle_bot_command(db, raw_msg)
        if reply:
            return JSONResponse({"reply": reply, "auto_escape": False})
        return JSONResponse({})

    return app


app = create_app()
