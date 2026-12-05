from __future__ import annotations

from typing import Any, Dict, List, Optional
from pydantic import BaseModel, Field


class TransactionIngest(BaseModel):
    client_event_id: str = Field(..., min_length=1, max_length=128)
    occurred_at: int = Field(..., description="Unix timestamp in milliseconds")
    amount_cents: int = Field(..., gt=0, description="Amount in cents (分)")
    direction: str = Field(default="expense", pattern="^(expense|income|transfer)$")
    channel: str = Field(
        ...,
        description="wechat | alipay | sms_icbc | sms_cmb | manual | qq_bot | recurring",
    )
    payment_method: str = Field(default="")
    card_last4: str = Field(default="")
    merchant: str = Field(default="")
    category: str = Field(default="")
    purpose: str = Field(default="")
    purpose_source: str = Field(default="auto")  # user | memory | ai | auto
    device_name: str = Field(default="unknown")
    raw_text: str = Field(default="")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    tx_kind: str = Field(default="normal", pattern="^(normal|custody_deposit|custody_withdraw)$")
    reimburse_status: str = Field(default="none", pattern="^(none|pending|settled)$")
    reimburse_amount_cents: int = Field(default=0, ge=0)
    reimburse_note: str = Field(default="")
    aa_total_people: int = Field(default=0, ge=0, le=99)
    aa_include_self: bool = Field(default=True)
    aa_settled_people: int = Field(default=0, ge=0, le=99)
    aa_settled_cents: int = Field(default=0, ge=0)
    confirm_status: str = Field(default="confirmed", pattern="^(pending|confirmed)$")


class TransactionUpdate(BaseModel):
    merchant: Optional[str] = None
    category: Optional[str] = None
    purpose: Optional[str] = None
    purpose_source: Optional[str] = None
    payment_method: Optional[str] = None
    amount_cents: Optional[int] = Field(default=None, gt=0)
    direction: Optional[str] = Field(default=None, pattern="^(expense|income|transfer)$")
    occurred_at: Optional[int] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    tx_kind: Optional[str] = Field(default=None, pattern="^(normal|custody_deposit|custody_withdraw)$")
    reimburse_status: Optional[str] = Field(default=None, pattern="^(none|pending|settled)$")
    reimburse_amount_cents: Optional[int] = Field(default=None, ge=0)
    reimburse_note: Optional[str] = None
    aa_total_people: Optional[int] = Field(default=None, ge=0, le=99)
    aa_include_self: Optional[bool] = None
    aa_settled_people: Optional[int] = Field(default=None, ge=0, le=99)
    aa_settled_cents: Optional[int] = Field(default=None, ge=0)
    confirm_status: Optional[str] = Field(default=None, pattern="^(pending|confirmed)$")


class TransactionOut(BaseModel):
    id: int
    user_id: int = 1
    client_event_id: str
    occurred_at: int
    amount_cents: int
    amount_yuan: float
    direction: str
    channel: str
    payment_method: str
    card_last4: str
    merchant: str
    category: str
    purpose: str
    purpose_source: str
    device_name: str
    raw_text: str
    owner: str
    tx_kind: str
    reimburse_status: str
    reimburse_amount_cents: int
    reimburse_amount_yuan: float
    reimburse_note: str
    reimbursed_at: Optional[int] = None
    aa_total_people: int = 0
    aa_include_self: bool = True
    aa_settled_people: int = 0
    aa_settled_cents: int = 0
    aa_owed_people: int = 0
    aa_per_person_cents: int = 0
    aa_remaining_people: int = 0
    aa_remaining_cents: int = 0
    merged_sources: List[dict[str, Any]]
    merged_event_ids: List[str]
    confirm_status: str = "confirmed"
    is_deleted: bool
    created_at: int
    updated_at: int


class IngestResponse(BaseModel):
    status: str  # created | merged | duplicate | confirmed
    merged: bool
    transaction: TransactionOut
    subscription_updated: Optional[Dict[str, Any]] = None
    phone_plan_updated: Optional[Dict[str, Any]] = None


class ConfirmResponse(BaseModel):
    ok: bool = True
    already_confirmed: bool = False
    transaction: TransactionOut
    subscription_updated: Optional[Dict[str, Any]] = None
    phone_plan_updated: Optional[Dict[str, Any]] = None


class ConfirmBatchRequest(BaseModel):
    tx_ids: Optional[List[int]] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")


class ReimburseSettleRequest(BaseModel):
    settle_people: Optional[int] = Field(default=None, ge=1, le=99)
    settle_amount_cents: Optional[int] = Field(default=None, ge=1)


class ReimburseBatchSettleRequest(BaseModel):
    tx_ids: List[int] = Field(..., min_length=1, max_length=200)


class MerchantMemoryUpsertRequest(BaseModel):
    merchant_key: str = Field(..., min_length=1, max_length=64)
    category: str = Field(..., min_length=1, max_length=32)
    purpose: str = Field(default="", max_length=120)


class SettingsUpdate(BaseModel):
    llm_enabled: Optional[bool] = None
    llm_base_url: Optional[str] = None
    llm_api_key: Optional[str] = None
    llm_model: Optional[str] = None
    llm_vision_model: Optional[str] = None
    qq_bot_enabled: Optional[bool] = None
    qq_onebot_url: Optional[str] = None
    qq_onebot_token: Optional[str] = None
    qq_target_type: Optional[str] = None  # private | group
    qq_target_id: Optional[str] = None
    qq_notify_on_record: Optional[bool] = None
    qq_daily_report_enabled: Optional[bool] = None
    qq_daily_report_time: Optional[str] = None  # HH:MM
    dedup_window_seconds: Optional[int] = Field(default=None, ge=30, le=900)
    monthly_budget_cents: Optional[int] = Field(default=None, ge=0)
    custody_name: Optional[str] = None
    my_balance_cents: Optional[int] = Field(default=None, ge=-500000000, le=500000000)
    my_balance_reset: Optional[bool] = None
    registration_invite_code: Optional[str] = None


class RecurringRuleCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=64)
    amount_cents: int = Field(..., gt=0)
    direction: str = Field(default="expense", pattern="^(expense|income)$")
    category: str = Field(default="居家")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    day_of_month: int = Field(..., ge=1, le=31)
    payment_method: str = Field(default="固定账单")
    enabled: bool = Field(default=True)


class RecurringRuleUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=64)
    amount_cents: Optional[int] = Field(default=None, gt=0)
    direction: Optional[str] = Field(default=None, pattern="^(expense|income)$")
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    day_of_month: Optional[int] = Field(default=None, ge=1, le=31)
    payment_method: Optional[str] = None
    enabled: Optional[bool] = None


class BotCommandRequest(BaseModel):
    text: str
    sender_id: Optional[str] = None


class SubscriptionCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=64)
    amount_cents: int = Field(..., ge=0)
    billing_cycle: str = Field(default="monthly", pattern="^(monthly|quarterly|yearly|once)$")
    expire_date: str = Field(..., pattern=r"^\d{4}-\d{2}-\d{2}$", description="YYYY-MM-DD")
    auto_renew: Optional[bool] = None
    renew_mode: Optional[str] = Field(default=None, pattern="^(auto|manual)$")
    plan_renew: Optional[bool] = None
    price_estimated: bool = Field(default=False)
    price_source: str = Field(default="")
    remind_days_before: int = Field(default=5, ge=1, le=60)
    category: str = Field(default="娱乐")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    note: str = Field(default="")
    enabled: bool = Field(default=True)


class SubscriptionUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=64)
    amount_cents: Optional[int] = Field(default=None, ge=0)
    billing_cycle: Optional[str] = Field(default=None, pattern="^(monthly|quarterly|yearly|once)$")
    expire_date: Optional[str] = Field(default=None, pattern=r"^\d{4}-\d{2}-\d{2}$")
    auto_renew: Optional[bool] = None
    renew_mode: Optional[str] = Field(default=None, pattern="^(auto|manual)$")
    plan_renew: Optional[bool] = None
    price_estimated: Optional[bool] = None
    price_source: Optional[str] = None
    remind_days_before: Optional[int] = Field(default=None, ge=1, le=60)
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    note: Optional[str] = None
    enabled: Optional[bool] = None


class SubscriptionRenewRequest(BaseModel):
    amount_cents: Optional[int] = Field(default=None, ge=0, le=5000000)
    new_expire_date: Optional[str] = Field(default=None, pattern=r"^\d{4}-\d{2}-\d{2}$")
    matched_tx_id: Optional[int] = Field(default=None, ge=1)
    record_expense: bool = Field(default=False)
    payment_method: str = Field(default="会员续费", max_length=64)
    note: str = Field(default="", max_length=160)


class ScreenshotParseRequest(BaseModel):
    image_base64: str = Field(default="", description="Base64-encoded JPEG/PNG screenshot")
    mime_type: str = Field(default="image/jpeg")
    ocr_lines: List[str] = Field(default_factory=list)
    client_llm_api_key: str = Field(default="")
    client_llm_base_url: str = Field(default="")
    client_llm_model: str = Field(default="")


class PriceEstimateRequest(BaseModel):
    name: str = Field(..., min_length=1, max_length=64)
    billing_cycle: str = Field(default="monthly", pattern="^(monthly|quarterly|yearly|once)$")


class CategoryBudgetEntry(BaseModel):
    group_key: str = Field(..., pattern="^(food|transport|shopping|entertainment|living|other)$")
    budget_cents: int = Field(..., ge=0)


class CategoryBudgetBatchUpdate(BaseModel):
    ym: str = Field(..., pattern=r"^\d{4}-\d{2}$")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    items: List[CategoryBudgetEntry]
    sync_global_budget: bool = Field(default=True)


class BudgetApplySuggestionRequest(BaseModel):
    ym: str = Field(..., pattern=r"^\d{4}-\d{2}$")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    sync_global_budget: bool = Field(default=True)


class PlannedExpenseCreate(BaseModel):
    title: str = Field(..., min_length=1, max_length=64)
    amount_cents: int = Field(..., gt=0)
    group_key: str = Field(default="other", pattern="^(food|transport|shopping|entertainment|living|other)$")
    category: str = Field(default="")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    target_ym: Optional[str] = Field(default=None, pattern=r"^\d{4}-\d{2}$")
    expected_date: str = Field(default="")
    auto_rollover: bool = Field(default=True)
    note: str = Field(default="")


class PlannedExpenseUpdate(BaseModel):
    title: Optional[str] = Field(default=None, min_length=1, max_length=64)
    amount_cents: Optional[int] = Field(default=None, gt=0)
    group_key: Optional[str] = Field(default=None, pattern="^(food|transport|shopping|entertainment|living|other)$")
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    target_ym: Optional[str] = Field(default=None, pattern=r"^\d{4}-\d{2}$")
    expected_date: Optional[str] = None
    auto_rollover: Optional[bool] = None
    status: Optional[str] = Field(default=None, pattern="^(pending|paid|cancelled)$")
    note: Optional[str] = None


class PlannedExpenseSettleRequest(BaseModel):
    create_transaction: bool = Field(default=False)
    actual_amount_cents: Optional[int] = Field(default=None, gt=0)
    note: Optional[str] = None


class LoginRequest(BaseModel):
    username: str = Field(..., min_length=1, max_length=32)
    password: str = Field(..., min_length=1, max_length=128)
    device_name: str = Field(default="Android")


class RegisterRequest(BaseModel):
    username: str = Field(..., min_length=2, max_length=24)
    password: str = Field(..., min_length=6, max_length=128)
    display_name: str = Field(default="")
    invite_code: str = Field(..., min_length=1, max_length=64)
    device_name: str = Field(default="Android")


class ChangePasswordRequest(BaseModel):
    old_password: str = Field(..., min_length=1, max_length=128)
    new_password: str = Field(..., min_length=6, max_length=128)


class InviteCodeUpdateRequest(BaseModel):
    invite_code: str = Field(default="", max_length=64)


class OtpPushRequest(BaseModel):
    source_device: str = Field(default="Android", max_length=32)
    cipher: str = Field(default="chacha20-poly1305-pbkdf2-sha512", max_length=64)
    salt_b64: str = Field(..., min_length=8, max_length=128)
    nonce_b64: str = Field(..., min_length=8, max_length=128)
    ct_b64: str = Field(..., min_length=16, max_length=8192)
    ttl_seconds: int = Field(default=300, ge=30, le=600)


class OtpPullRequest(BaseModel):
    burn_after_read: bool = Field(default=True)


class PhonePlanCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=64)
    carrier: str = Field(default="", max_length=32)
    phone_tail: str = Field(default="", max_length=8)
    plan_description: str = Field(default="", max_length=240)
    monthly_fee_cents: int = Field(..., ge=0, le=500000)
    recharge_amount_cents: int = Field(..., gt=0, le=500000)
    balance_cents: int = Field(default=0, ge=-500000, le=5000000)
    billing_day: int = Field(default=1, ge=1, le=28)
    deduct_mode: str = Field(default="monthly", pattern="^(monthly|daily)$")
    low_balance_threshold_cents: int = Field(default=0, ge=0, le=500000)
    remind_days_before: int = Field(default=5, ge=1, le=60)
    category: str = Field(default="居家")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    note: str = Field(default="", max_length=240)
    enabled: bool = Field(default=True)


class PhonePlanUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=64)
    carrier: Optional[str] = Field(default=None, max_length=32)
    phone_tail: Optional[str] = Field(default=None, max_length=8)
    plan_description: Optional[str] = Field(default=None, max_length=240)
    monthly_fee_cents: Optional[int] = Field(default=None, ge=0, le=500000)
    recharge_amount_cents: Optional[int] = Field(default=None, gt=0, le=500000)
    balance_cents: Optional[int] = Field(default=None, ge=-500000, le=5000000)
    billing_day: Optional[int] = Field(default=None, ge=1, le=28)
    deduct_mode: Optional[str] = Field(default=None, pattern="^(monthly|daily)$")
    low_balance_threshold_cents: Optional[int] = Field(default=None, ge=0, le=500000)
    remind_days_before: Optional[int] = Field(default=None, ge=1, le=60)
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    note: Optional[str] = Field(default=None, max_length=240)
    enabled: Optional[bool] = None


class PhonePlanRechargeRequest(BaseModel):
    amount_cents: Optional[int] = Field(default=None, gt=0, le=500000)
    matched_tx_id: Optional[int] = Field(default=None, ge=1)
    record_expense: bool = Field(default=False)
    payment_method: str = Field(default="话费充值")
    note: str = Field(default="", max_length=120)


class CreditBillMonthInput(BaseModel):
    ym: str = Field(..., pattern=r"^\d{4}-\d{2}$")
    amount_cents: int = Field(..., ge=0, le=50000000)
    paid: bool = Field(default=False)
    note: str = Field(default="", max_length=80)


class CreditBillCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=64)
    provider: str = Field(default="", max_length=32)
    repay_day: int = Field(default=10, ge=1, le=28)
    auto_repay: bool = Field(default=False)
    repay_account: str = Field(default="", max_length=64)
    credit_limit_cents: int = Field(default=0, ge=0, le=50000000)
    available_limit_cents: int = Field(default=0, ge=0, le=50000000)
    monthly_bills: List[CreditBillMonthInput] = Field(default_factory=list)
    remind_days_before: int = Field(default=5, ge=1, le=60)
    category: str = Field(default="购物")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    note: str = Field(default="", max_length=240)
    enabled: bool = Field(default=True)


class CreditBillUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=64)
    provider: Optional[str] = Field(default=None, max_length=32)
    repay_day: Optional[int] = Field(default=None, ge=1, le=28)
    auto_repay: Optional[bool] = None
    repay_account: Optional[str] = Field(default=None, max_length=64)
    credit_limit_cents: Optional[int] = Field(default=None, ge=0, le=50000000)
    available_limit_cents: Optional[int] = Field(default=None, ge=0, le=50000000)
    monthly_bills: Optional[List[CreditBillMonthInput]] = None
    remind_days_before: Optional[int] = Field(default=None, ge=1, le=60)
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    note: Optional[str] = Field(default=None, max_length=240)
    enabled: Optional[bool] = None


class CreditBillPayRequest(BaseModel):
    ym: Optional[str] = Field(default=None, pattern=r"^\d{4}-\d{2}$")
    amount_cents: Optional[int] = Field(default=None, gt=0, le=50000000)
    record_expense: bool = Field(default=False)
    payment_method: str = Field(default="")
    note: str = Field(default="", max_length=120)


class FriendLoanCreate(BaseModel):
    friend_name: str = Field(..., min_length=1, max_length=64)
    title: str = Field(default="", max_length=80)
    amount_cents: int = Field(..., gt=0, le=50000000)
    due_ym: str = Field(default="", max_length=7)
    due_date: str = Field(default="", max_length=10)
    is_paid: bool = Field(default=False)
    remind_days_before: int = Field(default=5, ge=1, le=60)
    category: str = Field(default="其他")
    owner: str = Field(default="me", pattern="^(me|custody)$")
    note: str = Field(default="", max_length=240)
    enabled: bool = Field(default=True)


class FriendLoanUpdate(BaseModel):
    friend_name: Optional[str] = Field(default=None, min_length=1, max_length=64)
    title: Optional[str] = Field(default=None, max_length=80)
    amount_cents: Optional[int] = Field(default=None, gt=0, le=50000000)
    due_ym: Optional[str] = Field(default=None, max_length=7)
    due_date: Optional[str] = Field(default=None, max_length=10)
    is_paid: Optional[bool] = None
    remind_days_before: Optional[int] = Field(default=None, ge=1, le=60)
    category: Optional[str] = None
    owner: Optional[str] = Field(default=None, pattern="^(me|custody)$")
    note: Optional[str] = Field(default=None, max_length=240)
    enabled: Optional[bool] = None


class FriendLoanStatusRequest(BaseModel):
    is_paid: bool
    record_expense: bool = Field(default=False)
    payment_method: str = Field(default="朋友还款")
    note: str = Field(default="", max_length=120)


class PickupCodeCreate(BaseModel):
    code: str = Field(..., min_length=1, max_length=64)
    station: str = Field(default="", max_length=120)
    carrier: str = Field(default="", max_length=48)
    raw_text: str = Field(default="", max_length=500)
    sender: str = Field(default="", max_length=64)
    source_device: str = Field(default="", max_length=64)
    received_at: Optional[int] = None
    note: str = Field(default="", max_length=160)


class PickupCodeUpdate(BaseModel):
    code: Optional[str] = Field(default=None, min_length=1, max_length=64)
    station: Optional[str] = Field(default=None, max_length=120)
    carrier: Optional[str] = Field(default=None, max_length=48)
    note: Optional[str] = Field(default=None, max_length=160)
    is_picked: Optional[bool] = None


class PickupCodeStatusRequest(BaseModel):
    is_picked: bool


class HistoryScreenshotInput(BaseModel):
    image_index: int = Field(default=1, ge=1, le=50)
    ocr_lines: List[str] = Field(default_factory=list, max_length=400)


class HistoryImportPreviewRequest(BaseModel):
    screenshots: List[HistoryScreenshotInput] = Field(..., min_length=1, max_length=30)
    owner: str = Field(default="me", pattern="^(me|custody)$")
    use_llm: bool = Field(default=True)
    client_llm_api_key: str = Field(default="")
    client_llm_base_url: str = Field(default="")
    client_llm_model: str = Field(default="")


class HistoryImportDecisionItem(BaseModel):
    action: str = Field(..., pattern="^(insert|overwrite|use_imported|keep_existing|keep_both|skip)$")
    existing_id: Optional[int] = None
    merchant: str = Field(default="", max_length=64)
    amount_cents: int = Field(default=0, ge=0, le=50000000)
    direction: str = Field(default="expense", pattern="^(expense|income|transfer)$")
    occurred_at: int = Field(default=0, ge=0)
    channel: str = Field(default="manual", max_length=32)
    payment_method: str = Field(default="", max_length=48)
    category: str = Field(default="其他", max_length=32)
    purpose: str = Field(default="", max_length=80)
    owner: str = Field(default="me", pattern="^(me|custody)$")


class HistoryImportCommitRequest(BaseModel):
    owner: str = Field(default="me", pattern="^(me|custody)$")
    decisions: List[HistoryImportDecisionItem] = Field(..., min_length=1, max_length=500)


class TimeSlotItem(BaseModel):
    node: int = Field(..., ge=1, le=16)
    start: str = Field(..., pattern="^\\d{2}:\\d{2}$")
    end: str = Field(..., pattern="^\\d{2}:\\d{2}$")


class ScheduleSettingsUpdate(BaseModel):
    term_name: Optional[str] = Field(default=None, max_length=32)
    term_start_date: Optional[str] = Field(default=None, pattern="^\\d{4}-\\d{2}-\\d{2}$")
    total_weeks: Optional[int] = Field(default=None, ge=1, le=30)
    time_slots: Optional[List[TimeSlotItem]] = Field(default=None, min_length=1, max_length=16)


class CourseItemCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=60)
    room: str = Field(default="", max_length=60)
    teacher: str = Field(default="", max_length=40)
    day_of_week: int = Field(..., ge=1, le=7)
    start_node: int = Field(..., ge=1, le=14)
    step: int = Field(default=2, ge=1, le=6)
    start_week: int = Field(default=1, ge=1, le=30)
    end_week: int = Field(default=16, ge=1, le=30)
    week_type: str = Field(default="all", pattern="^(all|odd|even)$")
    color_hex: str = Field(default="", max_length=12)
    note: str = Field(default="", max_length=160)


class CourseItemUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=60)
    room: Optional[str] = Field(default=None, max_length=60)
    teacher: Optional[str] = Field(default=None, max_length=40)
    day_of_week: Optional[int] = Field(default=None, ge=1, le=7)
    start_node: Optional[int] = Field(default=None, ge=1, le=14)
    step: Optional[int] = Field(default=None, ge=1, le=6)
    start_week: Optional[int] = Field(default=None, ge=1, le=30)
    end_week: Optional[int] = Field(default=None, ge=1, le=30)
    week_type: Optional[str] = Field(default=None, pattern="^(all|odd|even)$")
    color_hex: Optional[str] = Field(default=None, max_length=12)
    note: Optional[str] = Field(default=None, max_length=160)


class CourseBatchImportRequest(BaseModel):
    replace_all: bool = False
    term_name: Optional[str] = Field(default=None, max_length=32)
    courses: List[CourseItemCreate] = Field(default_factory=list, max_length=100)


class StudyMemoCreate(BaseModel):
    kind: str = Field(default="exam", pattern="^(exam|memo)$")
    course_name: str = Field(default="", max_length=60)
    title: str = Field(..., min_length=1, max_length=80)
    exam_date: str = Field(..., pattern="^\\d{4}-\\d{2}-\\d{2}$")
    start_time: str = Field(default="", max_length=10)
    end_time: str = Field(default="", max_length=10)
    location: str = Field(default="", max_length=80)
    seat: str = Field(default="", max_length=24)
    remind_days_before: int = Field(default=3, ge=0, le=30)
    is_done: bool = False
    color_hex: str = Field(default="", max_length=12)
    note: str = Field(default="", max_length=160)


class StudyMemoUpdate(BaseModel):
    kind: Optional[str] = Field(default=None, pattern="^(exam|memo)$")
    course_name: Optional[str] = Field(default=None, max_length=60)
    title: Optional[str] = Field(default=None, min_length=1, max_length=80)
    exam_date: Optional[str] = Field(default=None, pattern="^\\d{4}-\\d{2}-\\d{2}$")
    start_time: Optional[str] = Field(default=None, max_length=10)
    end_time: Optional[str] = Field(default=None, max_length=10)
    location: Optional[str] = Field(default=None, max_length=80)
    seat: Optional[str] = Field(default=None, max_length=24)
    remind_days_before: Optional[int] = Field(default=None, ge=0, le=30)
    is_done: Optional[bool] = None
    color_hex: Optional[str] = Field(default=None, max_length=12)
    note: Optional[str] = Field(default=None, max_length=160)


class StudyMemoBatchImportRequest(BaseModel):
    memos: List[StudyMemoCreate] = Field(default_factory=list, max_length=60)


class ScheduleScreenshotParseRequest(BaseModel):
    image_base64: str = Field(default="", max_length=8_000_000)
    mime_type: str = Field(default="image/jpeg", max_length=32)
    ocr_lines: List[str] = Field(default_factory=list, max_length=400)
    hint: str = Field(default="auto", pattern="^(auto|timetable|weekly_only|exam)$")
    client_llm_api_key: str = Field(default="", max_length=256)
    client_llm_base_url: str = Field(default="", max_length=256)
    client_llm_model: str = Field(default="", max_length=64)
