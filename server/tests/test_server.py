from __future__ import annotations

import os
import tempfile
import time
import unittest

from fastapi.testclient import TestClient

from app.main import create_app


class AutoLedgerServerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        db_path = os.path.join(self.tmpdir.name, "test.db")
        self.token = "test-secret-123"
        self.app = create_app(db_path=db_path, api_token=self.token)
        self.client = TestClient(self.app)
        self.headers = {"Authorization": f"Bearer {self.token}"}

    def tearDown(self) -> None:
        self.tmpdir.cleanup()

    def test_health_and_auth(self) -> None:
        r = self.client.get("/health")
        self.assertEqual(r.status_code, 200)
        self.assertTrue(r.json()["ok"])

        # 未带 Token 应被拒绝
        r2 = self.client.get("/api/transactions")
        self.assertEqual(r2.status_code, 401)

        r3 = self.client.get("/api/transactions", headers=self.headers)
        self.assertEqual(r3.status_code, 200)

    def test_cross_device_merge_alipay_and_cmb_sms(self) -> None:
        """核心场景1：副机支付宝先上报，40秒后主机收到招行扣款短信上报 -> 自动合并为1笔"""
        base_ts = int(time.time() * 1000)

        # 副机 上报支付宝
        r1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "phoneb-alipay-001",
                "occurred_at": base_ts,
                "amount_cents": 3850,
                "direction": "expense",
                "channel": "alipay",
                "payment_method": "支付宝",
                "merchant": "麦当劳(中关村店)",
                "device_name": "PhoneB",
            },
        )
        self.assertEqual(r1.status_code, 200)
        d1 = r1.json()
        self.assertEqual(d1["status"], "created")
        self.assertFalse(d1["merged"])
        self.assertEqual(d1["transaction"]["category"], "餐饮")

        # 40秒后主机 收到招行短信上报
        r2 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "phonea-cmb-001",
                "occurred_at": base_ts + 40_000,
                "amount_cents": 3850,
                "direction": "expense",
                "channel": "sms_cmb",
                "payment_method": "招商银行(8888)",
                "card_last4": "8888",
                "merchant": "支付宝-快捷支付",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r2.status_code, 200)
        d2 = r2.json()
        self.assertEqual(d2["status"], "merged")
        self.assertTrue(d2["merged"])
        tx = d2["transaction"]
        self.assertEqual(tx["id"], d1["transaction"]["id"])
        self.assertEqual(tx["merchant"], "麦当劳(中关村店)")
        self.assertEqual(tx["payment_method"], "支付宝 · 招行(8888)")
        self.assertIn("PhoneB", tx["device_name"])
        self.assertIn("PhoneA", tx["device_name"])

        # 即使用被合并的主机 client_event_id 来修改花销目的，也必须能精准更新主账单！
        r3 = self.client.patch(
            "/api/transactions/by-client/phonea-cmb-001",
            headers=self.headers,
            json={"purpose": "加班吃麦当劳", "purpose_source": "user"},
        )
        self.assertEqual(r3.status_code, 200)
        self.assertEqual(r3.json()["purpose"], "加班吃麦当劳")
        self.assertEqual(r3.json()["id"], tx["id"])

        # 总账单数必须只有 1 条
        lst = self.client.get("/api/transactions", headers=self.headers).json()
        self.assertEqual(lst["total"], 1)

    def test_cross_device_merge_sms_arrives_first_offline_sync_later(self) -> None:
        """核心场景2：主机招行短信先入账，副机离线回家后才同步支付宝记录 -> 依然精准融合并补全商户名"""
        base_ts = int(time.time() * 1000)

        r1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "phonea-icbc-002",
                "occurred_at": base_ts + 5_000,
                "amount_cents": 1990,
                "direction": "expense",
                "channel": "sms_icbc",
                "payment_method": "工商银行(1234)",
                "card_last4": "1234",
                "merchant": "快捷支付",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r1.status_code, 200)
        self.assertEqual(r1.json()["transaction"]["channel"], "sms_icbc")

        # 稍后副机把支付宝记录补传上来（真实交易时间仅差5秒）
        r2 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "phoneb-alipay-002",
                "occurred_at": base_ts,
                "amount_cents": 1990,
                "direction": "expense",
                "channel": "alipay",
                "payment_method": "支付宝",
                "merchant": "瑞幸咖啡",
                "device_name": "PhoneB",
            },
        )
        self.assertEqual(r2.status_code, 200)
        d2 = r2.json()
        self.assertTrue(d2["merged"])
        self.assertEqual(d2["transaction"]["channel"], "alipay")
        self.assertEqual(d2["transaction"]["merchant"], "瑞幸咖啡")
        self.assertEqual(d2["transaction"]["category"], "餐饮")
        self.assertEqual(d2["transaction"]["payment_method"], "支付宝 · 工行(1234)")

    def test_consecutive_same_amount_not_false_merged(self) -> None:
        """连续两次同渠道同金额消费（间隔30秒，如连买两瓶水）不应误合并"""
        base_ts = int(time.time() * 1000)
        r1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "wx-water-1",
                "occurred_at": base_ts,
                "amount_cents": 300,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "便利店",
                "device_name": "PhoneA",
            },
        )
        r2 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "wx-water-2",
                "occurred_at": base_ts + 30_000,
                "amount_cents": 300,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "便利店",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r1.json()["status"], "created")
        self.assertEqual(r2.json()["status"], "created")
        lst = self.client.get("/api/transactions", headers=self.headers).json()
        self.assertEqual(lst["total"], 2)

    def test_merchant_memory_and_qq_bot_commands(self) -> None:
        base_ts = int(time.time() * 1000)
        # 1. 首次消费未知商户
        r1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "wx-mem-1",
                "occurred_at": base_ts,
                "amount_cents": 1500,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "楼下王阿姨摊位",
                "device_name": "PhoneA",
            },
        )
        tx1_id = r1.json()["transaction"]["id"]

        # 2. 通过 QQ 机器人指令修改备注并触发商户记忆学习
        cmd1 = self.client.post(
            "/api/bot/command",
            headers=self.headers,
            json={"text": f"备注 {tx1_id} 煎饼果子早餐"},
        )
        self.assertEqual(cmd1.status_code, 200)
        self.assertTrue(cmd1.json()["matched"])
        self.assertIn("煎饼果子早餐", cmd1.json()["reply"])

        # 3. 再次在同商户消费 -> 应自动命中商户记忆！
        r2 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "wx-mem-2",
                "occurred_at": base_ts + 86_400_000,
                "amount_cents": 1600,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "楼下王阿姨摊位",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r2.json()["transaction"]["purpose"], "煎饼果子早餐")
        self.assertEqual(r2.json()["transaction"]["purpose_source"], "memory")

        # 4. 测试 QQ 机器人查账与手动记账
        cmd_add = self.client.post(
            "/api/bot/command",
            headers=self.headers,
            json={"text": "记账 买猫粮 128.5"},
        )
        self.assertTrue(cmd_add.json()["matched"])
        self.assertIn("128.50", cmd_add.json()["reply"])

        cmd_sum = self.client.post(
            "/api/bot/command",
            headers=self.headers,
            json={"text": "今日账单"},
        )
        self.assertTrue(cmd_sum.json()["matched"])
        self.assertIn("净支出", cmd_sum.json()["reply"])

        # 5. 测试 CSV 导出
        csv_resp = self.client.get(f"/api/export.csv?token={self.token}")
        self.assertEqual(csv_resp.status_code, 200)
        self.assertIn("楼下王阿姨摊位", csv_resp.text)

    def test_onebot_webhook_settings_and_undo(self) -> None:
        # 1. 热更新 QQ 机器人与大模型配置
        upd = self.client.put(
            "/api/settings",
            headers=self.headers,
            json={
                "qq_bot_enabled": True,
                "qq_target_type": "private",
                "qq_target_id": "10086",
                "qq_daily_report_time": "22:30",
                "dedup_window_seconds": 240,
            },
        )
        self.assertEqual(upd.status_code, 200)
        self.assertEqual(upd.json()["qq_target_id"], "10086")
        self.assertEqual(upd.json()["dedup_window_seconds"], 240)

        # 2. OneBot v11 反向 HTTP 上报记账 & 查账（允许目标 QQ）
        ev_add = self.client.post(
            f"/api/bot/onebot-event?token={self.token}",
            json={
                "post_type": "message",
                "message_type": "private",
                "user_id": 10086,
                "raw_message": "记账 买咖啡 18.8",
            },
        )
        self.assertEqual(ev_add.status_code, 200)
        self.assertIn("18.80", ev_add.json().get("reply", ""))

        # 陌生人消息不应回复
        ev_stranger = self.client.post(
            f"/api/bot/onebot-event?token={self.token}",
            json={
                "post_type": "message",
                "message_type": "private",
                "user_id": 999999,
                "raw_message": "今日账单",
            },
        )
        self.assertEqual(ev_stranger.status_code, 200)
        self.assertEqual(ev_stranger.json(), {})

        # 3. 手机通知栏「误记撤销」(by-client DELETE)
        base_ts = int(time.time() * 1000)
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "phonea-undo-001",
                "occurred_at": base_ts,
                "amount_cents": 9900,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "测试误记",
                "device_name": "PhoneA",
            },
        )
        del_r = self.client.delete("/api/transactions/by-client/phonea-undo-001", headers=self.headers)
        self.assertEqual(del_r.status_code, 200)
        self.assertTrue(del_r.json()["ok"])

    def test_v130_custody_budget_reimburse_and_recurring(self) -> None:
        """v1.3.0 完整测试：独立亲属卡/代管账户、个人预算进度、报销AA一键核销、周期固定账单"""
        # 1. 设置本月预算 1000 元
        self.client.put(
            "/api/settings",
            headers=self.headers,
            json={"monthly_budget_cents": 100_000, "custody_name": "家人亲属卡"},
        )
        base_ts = int(time.time() * 1000)

        # 2. 对方存钱 2000 元 -> 增加代管余额，不计入我的收入或支出
        r_dep = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "dep-1",
                "occurred_at": base_ts,
                "amount_cents": 200_000,
                "direction": "income",
                "channel": "manual",
                "owner": "custody",
                "tx_kind": "custody_deposit",
                "purpose": "存钱给小金库",
            },
        )
        self.assertEqual(r_dep.status_code, 200)

        # 3. 微信亲属卡消费 150 元（不显式传 owner，靠支付方式自动识别为 custody！）
        r_fc = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "wx-family-1",
                "occurred_at": base_ts + 1000,
                "amount_cents": 15_000,
                "direction": "expense",
                "channel": "wechat",
                "payment_method": "微信 · 亲属卡",
                "merchant": "盒马鲜生",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_fc.json()["transaction"]["owner"], "custody")

        # 4. 我的消费 200 元（其中 AA 待收款 100 元）
        r_me = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "me-aa-1",
                "occurred_at": base_ts + 2000,
                "amount_cents": 20_000,
                "direction": "expense",
                "channel": "alipay",
                "merchant": "海底捞",
                "reimburse_status": "pending",
                "reimburse_amount_cents": 10_000,
                "reimburse_note": "和朋友AA",
                "device_name": "PhoneB",
            },
        )
        me_tx_id = r_me.json()["transaction"]["id"]

        # 校验我的月度总览：净支出 200（亲属卡 150 不计入我的支出！），代管余额 = 2000 - 150 = 1850
        ov1 = self.client.get("/api/monthly-overview?owner=me", headers=self.headers).json()
        self.assertEqual(ov1["summary"]["net_expense_cents"], 20_000)
        self.assertEqual(ov1["summary"]["monthly_budget_cents"], 100_000)
        self.assertEqual(ov1["summary"]["budget_remaining_cents"], 80_000)
        self.assertEqual(ov1["summary"]["pending_reimburse_cents"], 10_000)
        self.assertEqual(ov1["custody_summary"]["balance_cents"], 185_000)
        self.assertEqual(ov1["custody_summary"]["month_expense_cents"], 15_000)

        # 5. 一键核销 AA 100 元 -> 我的净支出降为 100 元！
        settle = self.client.post(f"/api/transactions/{me_tx_id}/reimburse/settle", headers=self.headers)
        self.assertEqual(settle.status_code, 200)
        ov2 = self.client.get("/api/monthly-overview?owner=me", headers=self.headers).json()
        self.assertEqual(ov2["summary"]["net_expense_cents"], 10_000)
        self.assertEqual(ov2["summary"]["reimbursed_cents"], 10_000)

        # 6. 周期固定账单创建 + 手动触发
        rec = self.client.post(
            "/api/recurring",
            headers=self.headers,
            json={"name": "宽带月费", "amount_cents": 5000, "day_of_month": 5, "category": "居家"},
        ).json()
        rule_id = rec["rule"]["id"]
        trig = self.client.post(f"/api/recurring/{rule_id}/trigger", headers=self.headers)
        self.assertEqual(trig.status_code, 200)
        ov3 = self.client.get("/api/monthly-overview?owner=me", headers=self.headers).json()
        self.assertEqual(ov3["summary"]["net_expense_cents"], 15_000)

    def test_v150_subscriptions_and_precharge_in_monthly_overview(self) -> None:
        import datetime as dt
        today = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).date()
        # 构造一个 3 天后到期的自动续费会员（5 天内应触发 is_due_soon）
        due_date = today + dt.timedelta(days=3)
        r1 = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "B站大会员",
                "amount_cents": 1500,
                "billing_cycle": "monthly",
                "expire_date": due_date.strftime("%Y-%m-%d"),
                "auto_renew": True,
                "remind_days_before": 5,
                "category": "娱乐",
            },
        )
        self.assertEqual(r1.status_code, 200)
        sub = r1.json()["subscription"]
        self.assertTrue(sub["is_due_soon"])
        self.assertEqual(sub["days_left"], 3)

        # 关闭自动续费的会员不应算入预扣费
        r2 = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "爱奇艺VIP",
                "amount_cents": 2500,
                "billing_cycle": "monthly",
                "expire_date": due_date.strftime("%Y-%m-%d"),
                "auto_renew": False,
                "remind_days_before": 5,
            },
        )
        self.assertEqual(r2.status_code, 200)

        target_ym = due_date.strftime("%Y-%m")
        ov = self.client.get(f"/api/monthly-overview?ym={target_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov["summary"]["upcoming_precharge_cents"], 1500)
        self.assertEqual(len(ov["upcoming_precharges"]), 1)
        self.assertEqual(ov["upcoming_precharges"][0]["name"], "B站大会员")

    def test_v160_manual_renew_plan_price_estimate_and_auto_calibrate(self) -> None:
        import datetime as dt
        today = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).date()
        due_date = today + dt.timedelta(days=4)
        due_str = due_date.strftime("%Y-%m-%d")
        target_ym = due_date.strftime("%Y-%m")

        # 1. 创建无标价的手动续费会员（京东PLUS会员，amount_cents=0 -> 自动填充预估价，plan_renew=False 不入账单）
        r_create = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "京东PLUS会员",
                "amount_cents": 0,
                "billing_cycle": "yearly",
                "expire_date": due_str,
                "renew_mode": "manual",
                "plan_renew": False,
                "category": "购物",
            },
        )
        self.assertEqual(r_create.status_code, 200)
        sub = r_create.json()["subscription"]
        sub_id = sub["id"]
        self.assertEqual(sub["renew_mode"], "manual")
        self.assertFalse(sub["plan_renew"])
        self.assertTrue(sub["price_estimated"])
        self.assertGreater(sub["amount_cents"], 0)

        # 未选“计划续费”时，不应出现在月账单预扣中
        ov0 = self.client.get(f"/api/monthly-overview?ym={target_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov0["summary"]["upcoming_precharge_cents"], 0)

        # 2. 用户点「准备续费（计入预扣账单）」-> 立刻出现在月账单预扣中
        r_plan = self.client.put(
            f"/api/subscriptions/{sub_id}",
            headers=self.headers,
            json={"plan_renew": True},
        )
        self.assertEqual(r_plan.status_code, 200)
        ov1 = self.client.get(f"/api/monthly-overview?ym={target_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov1["summary"]["upcoming_precharge_cents"], sub["amount_cents"])
        self.assertTrue(ov1["upcoming_precharges"][0]["price_estimated"])
        self.assertEqual(ov1["upcoming_precharges"][0]["renew_mode"], "manual")

        # 3. 真实付款（京东PLUS年卡 ¥89.00）到达 -> 自动校准价格为 8900、取消预估标记、到期日顺延 1 年、手动续费下期 plan_renew 重置为 False！
        now_ms = int(time.time() * 1000)
        r_tx = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "jd-plus-renew-001",
                "occurred_at": now_ms,
                "amount_cents": 8900,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "京东PLUS会员续费",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_tx.status_code, 200)
        sub_upd = r_tx.json().get("subscription_updated")
        self.assertIsNotNone(sub_upd)
        self.assertEqual(sub_upd["new_amount_cents"], 8900)
        self.assertEqual(sub_upd["new_expire_date"][:4], str(due_date.year + 1))

        subs_after = self.client.get("/api/subscriptions", headers=self.headers).json()["items"]
        matched = [x for x in subs_after if x["id"] == sub_id][0]
        self.assertEqual(matched["amount_cents"], 8900)
        self.assertFalse(matched["price_estimated"])
        self.assertFalse(matched["plan_renew"])

        # 4. 测试截图 OCR 兜底解析（覆盖真实截图难点：两位年份、百度网盘防广告、骑行卡待生效叠加）
        r_ocr_jd = self.client.post(
            "/api/subscriptions/parse-screenshot",
            headers=self.headers,
            json={
                "ocr_lines": ["PLUS会员", "年卡", "本期已省65.25元", "27.09.04到期", "0元领星巴克可叠加18元外卖券"],
            },
        )
        self.assertEqual(r_ocr_jd.status_code, 200)
        p_jd = r_ocr_jd.json()["parsed"]
        self.assertEqual(p_jd["name"], "京东PLUS会员")
        self.assertEqual(p_jd["expire_date"], "2027-09-04")
        self.assertTrue(p_jd["price_estimated"])
        self.assertNotEqual(p_jd["amount_cents"], 6525)
        self.assertNotEqual(p_jd["amount_cents"], 1800)

        r_ocr_bike = self.client.post(
            "/api/subscriptions/parse-screenshot",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "我的骑行卡",
                    "单车天津市时长卡·5天",
                    "有效期 2026-11-28",
                    "单车全国时长卡·30天",
                    "前置卡用完后自动生效",
                    "待生效",
                    "单车天津市时长卡·0天",
                    "有效期 2026-10-28",
                    "已过期",
                ],
            },
        )
        p_bike = r_ocr_bike.json()["parsed"]
        self.assertEqual(p_bike["name"], "共享单车骑行卡")
        self.assertEqual(p_bike["expire_date"], "2026-12-28")

        r_ocr_bili = self.client.post(
            "/api/subscriptions/parse-screenshot",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "大会员2027.09.06到期",
                    "连续包年",
                    "¥148",
                    "每年按168元自动续费，可随时取消自动续费",
                    "联合会员 大会员+QQ音乐 ¥268",
                ],
            },
        )
        p_bili = r_ocr_bili.json()["parsed"]
        self.assertEqual(p_bili["name"], "B站大会员")
        self.assertEqual(p_bili["expire_date"], "2027-09-06")
        self.assertEqual(p_bili["amount_cents"], 16800)
        self.assertFalse(p_bili["price_estimated"])

    def test_v170_ota_app_update_and_hot_rules(self) -> None:
        import json
        # 初始无更新包
        r0 = self.client.get("/api/app-update/latest", headers=self.headers)
        self.assertEqual(r0.status_code, 200)
        self.assertFalse(r0.json()["available"])

        # 放入模拟更新包与 latest.json + rules.json
        updates_dir = os.path.join(self.tmpdir.name, "updates")
        os.makedirs(updates_dir, exist_ok=True)
        apk_bytes = b"PK\x03\x04fake-autoledger-apk-payload"
        with open(os.path.join(updates_dir, "AutoLedger-v1.7.0.apk"), "wb") as f:
            f.write(apk_bytes)
        with open(os.path.join(updates_dir, "latest.json"), "w", encoding="utf-8") as f:
            json.dump(
                {
                    "version_code": 9,
                    "version_name": "1.7.0",
                    "file_name": "AutoLedger-v1.7.0.apk",
                    "changelog": "支持局域网 OTA 增量/直连更新",
                },
                f,
            )
        with open(os.path.join(updates_dir, "rules.json"), "w", encoding="utf-8") as f:
            json.dump({"rules_version": 2, "extra_chat_list_markers": ["测试屏蔽词"]}, f)

        r1 = self.client.get("/api/app-update/latest", headers=self.headers)
        self.assertEqual(r1.status_code, 200)
        j1 = r1.json()
        self.assertTrue(j1["available"])
        self.assertEqual(j1["version_code"], 9)
        self.assertEqual(j1["size_bytes"], len(apk_bytes))
        self.assertEqual(len(j1["sha256"]), 64)

        r_dl = self.client.get("/api/app-update/download", headers=self.headers)
        self.assertEqual(r_dl.status_code, 200)
        self.assertEqual(r_dl.content, apk_bytes)

        r_rules = self.client.get("/api/app-update/rules", headers=self.headers)
        self.assertEqual(r_rules.status_code, 200)
        self.assertEqual(r_rules.json()["rules_version"], 2)

    def test_v180_budget_plan_planned_expenses_rollover_and_cloud_backup(self) -> None:
        import datetime as dt
        tz = dt.timezone(dt.timedelta(hours=8))
        now = dt.datetime.now(tz)
        cur_ym = now.strftime("%Y-%m")
        prev_y = now.year - 1 if now.month == 1 else now.year
        prev_m = 12 if now.month == 1 else now.month - 1
        prev_ym = f"{prev_y:04d}-{prev_m:02d}"
        next_y = now.year + 1 if now.month == 12 else now.year
        next_m = 1 if now.month == 12 else now.month + 1
        next_ym = f"{next_y:04d}-{next_m:02d}"

        # 1. 在上个月插入两笔消费：餐饮 620 元 + 交通 140 元
        prev_ts = int(dt.datetime(prev_y, prev_m, 10, 12, 0, tzinfo=tz).timestamp() * 1000)
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "prev-food-1",
                "occurred_at": prev_ts,
                "amount_cents": 62000,
                "direction": "expense",
                "channel": "wechat",
                "category": "餐饮",
                "merchant": "食堂",
                "purpose": "上月餐饮",
                "purpose_source": "user",
            },
        )
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "prev-trans-1",
                "occurred_at": prev_ts + 3600_000,
                "amount_cents": 14000,
                "direction": "expense",
                "channel": "alipay",
                "category": "交通",
                "merchant": "地铁",
                "purpose": "上月通勤",
                "purpose_source": "user",
            },
        )

        # 2. 手动填入一笔「上个月原本计划买但月底未买」的预付款 -> 查询本月时必须自动顺延到当前月且 rollover_count=1！
        r_old_plan = self.client.post(
            "/api/planned-expenses",
            headers=self.headers,
            json={
                "title": "买冬季羽绒服",
                "amount_cents": 50000,
                "group_key": "shopping",
                "target_ym": prev_ym,
                "auto_rollover": True,
                "note": "等降价",
            },
        )
        self.assertEqual(r_old_plan.status_code, 200)
        plan_id = r_old_plan.json()["item"]["id"]

        # 拉取本月总览：羽绒服 500 元应已自动顺延到本月，并计入 upcoming_precharge_cents / planned_expense_cents！
        ov = self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov["summary"]["planned_expense_cents"], 50000)
        self.assertEqual(ov["summary"]["upcoming_precharge_cents"], 50000)
        self.assertEqual(len(ov["planned_expenses"]), 1)
        self.assertEqual(ov["planned_expenses"][0]["target_ym"], cur_ym)
        self.assertEqual(ov["planned_expenses"][0]["rollover_count"], 1)

        # 3. 检查 6 大类习惯预算建议（基于上月餐饮 620 / 交通 140 + 本月购物预付款 500）
        bp = self.client.get(f"/api/budget-plan?ym={cur_ym}&owner=me", headers=self.headers).json()
        groups = {g["group_key"]: g for g in bp["groups"]}
        self.assertEqual(len(groups), 6)
        self.assertGreaterEqual(groups["food"]["suggested_budget_cents"], 65000)
        self.assertGreaterEqual(groups["shopping"]["suggested_budget_cents"], 50000)

        # 一键应用习惯建议预算
        apply_r = self.client.post(
            "/api/budget-plan/apply-suggestion",
            headers=self.headers,
            json={"ym": cur_ym, "owner": "me", "sync_global_budget": True},
        )
        self.assertEqual(apply_r.status_code, 200)
        self.assertTrue(apply_r.json()["plan"]["has_saved_plan"])

        # 4. 手动将羽绒服「顺延至下月」-> 本月预付款归零，下月出现该备忘！
        roll_r = self.client.post(f"/api/planned-expenses/{plan_id}/rollover-next", headers=self.headers)
        self.assertEqual(roll_r.status_code, 200)
        self.assertEqual(roll_r.json()["item"]["target_ym"], next_ym)
        ov_after_roll = self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov_after_roll["summary"]["planned_expense_cents"], 0)

        # 5. 核销预付款（不重复记账模式）
        settle_r = self.client.post(
            f"/api/planned-expenses/{plan_id}/settle",
            headers=self.headers,
            json={"create_transaction": False},
        )
        self.assertEqual(settle_r.status_code, 200)
        self.assertEqual(settle_r.json()["item"]["status"], "paid")

        # 6. 测试在线原子 SQLite 备份与云端迁移压缩包下载
        bk = self.client.get("/api/admin/backup", headers=self.headers)
        self.assertEqual(bk.status_code, 200)
        self.assertTrue(bk.content.startswith(b"SQLite format 3\x00"))
        bundle = self.client.get("/api/admin/export-bundle", headers=self.headers)
        self.assertEqual(bundle.status_code, 200)
        self.assertGreater(len(bundle.content), 100)

    def test_v190_multi_user_accounts_invite_code_and_isolation(self) -> None:
        now_ms = int(time.time() * 1000)

        # 1. 默认存在管理员「admin」，且旧版 API_TOKEN 零断档映射到「admin」
        me_legacy = self.client.get("/api/auth/me", headers=self.headers)
        self.assertEqual(me_legacy.status_code, 200)
        me_j = me_legacy.json()
        self.assertEqual(me_j["user"]["username"], "admin")
        self.assertTrue(me_j["user"]["is_admin"])
        self.assertEqual(me_j["auth_mode"], "legacy_token")
        self.assertEqual(me_j["registration_invite_code"], "changeme-invite")

        # 用旧 Token 记一笔账，应自动归属admin (user_id=1)
        r_tx1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "xg-tx-1",
                "occurred_at": now_ms,
                "amount_cents": 8800,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "admin咖啡馆",
                "purpose": "admin专属咖啡",
                "purpose_source": "user",
            },
        )
        self.assertEqual(r_tx1.status_code, 200)
        xg_tx_id = r_tx1.json()["transaction"]["id"]
        self.assertEqual(r_tx1.json()["transaction"]["user_id"], 1)

        # admin添加一个订阅与计划预付款
        r_sub1 = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "adminB站大会员",
                "amount_cents": 16800,
                "billing_cycle": "yearly",
                "expire_date": "2027-01-01",
            },
        )
        self.assertEqual(r_sub1.status_code, 200)
        xg_sub_id = r_sub1.json()["subscription"]["id"]

        r_pe1 = self.client.post(
            "/api/planned-expenses",
            headers=self.headers,
            json={"title": "admin换电脑", "amount_cents": 500000, "group_key": "entertainment"},
        )
        self.assertEqual(r_pe1.status_code, 200)
        xg_pe_id = r_pe1.json()["item"]["id"]

        # 2. admin使用初始密码登录并修改密码
        login_xg = self.client.post(
            "/api/auth/login",
            json={"username": "admin", "password": "changeme123456", "device_name": "PhoneA"},
        )
        self.assertEqual(login_xg.status_code, 200)
        xg_token = login_xg.json()["token"]
        self.assertTrue(xg_token.startswith("alu_"))
        xg_headers = {"Authorization": f"Bearer {xg_token}"}

        ch_pwd = self.client.post(
            "/api/auth/change-password",
            headers=xg_headers,
            json={"old_password": "changeme123456", "new_password": "newpass2026"},
        )
        self.assertEqual(ch_pwd.status_code, 200)
        # 旧密码应失败，新密码应成功
        self.assertEqual(
            self.client.post("/api/auth/login", json={"username": "admin", "password": "changeme123456"}).status_code,
            401,
        )
        self.assertEqual(
            self.client.post("/api/auth/login", json={"username": "admin", "password": "newpass2026"}).status_code,
            200,
        )

        # 3. 邀请码校验：错误邀请码被拒绝，正确邀请码注册新账号「小红」
        bad_reg = self.client.post(
            "/api/auth/register",
            json={
                "username": "小红",
                "password": "user123456",
                "invite_code": "wrong-code",
            },
        )
        self.assertEqual(bad_reg.status_code, 403)

        ok_reg = self.client.post(
            "/api/auth/register",
            json={
                "username": "小红",
                "display_name": "小红同学",
                "password": "user123456",
                "invite_code": "changeme-invite",
                "device_name": "iPhone",
            },
        )
        self.assertEqual(ok_reg.status_code, 200)
        xh_token = ok_reg.json()["token"]
        xh_uid = ok_reg.json()["user"]["id"]
        self.assertFalse(ok_reg.json()["user"]["is_admin"])
        xh_headers = {"Authorization": f"Bearer {xh_token}"}

        # 4. 严格数据隔离：小红完全看不到admin的账单/订阅/预付款/总览，也不能删改admin的数据或调用管理员接口
        xh_list = self.client.get("/api/transactions", headers=xh_headers).json()
        self.assertEqual(xh_list["total"], 0)
        xh_subs = self.client.get("/api/subscriptions", headers=xh_headers).json()
        self.assertEqual(len(xh_subs["items"]), 0)
        xh_pes = self.client.get("/api/planned-expenses", headers=xh_headers).json()
        self.assertEqual(len(xh_pes["items"]), 0)

        # 越权修改/删除admin记录必须返回 404
        self.assertEqual(
            self.client.patch(f"/api/transactions/{xg_tx_id}", headers=xh_headers, json={"purpose": "篡改"}).status_code,
            404,
        )
        self.assertEqual(self.client.delete(f"/api/transactions/{xg_tx_id}", headers=xh_headers).status_code, 404)
        self.assertEqual(self.client.delete(f"/api/subscriptions/{xg_sub_id}", headers=xh_headers).status_code, 404)
        self.assertEqual(self.client.delete(f"/api/planned-expenses/{xg_pe_id}", headers=xh_headers).status_code, 404)

        # 非管理员无权备份、修改邀请码、查看用户列表或改全局 LLM 配置
        self.assertEqual(self.client.get("/api/admin/backup", headers=xh_headers).status_code, 403)
        self.assertEqual(
            self.client.put("/api/auth/invite-code", headers=xh_headers, json={"invite_code": "hack"}).status_code,
            403,
        )
        self.assertEqual(self.client.get("/api/auth/users", headers=xh_headers).status_code, 403)
        self.assertEqual(
            self.client.put("/api/settings", headers=xh_headers, json={"llm_enabled": True}).status_code,
            403,
        )

        # 但小红可以正常记自己的账单、修改自己的月预算，且绝不污染admin
        r_xh_tx = self.client.post(
            "/api/transactions",
            headers=xh_headers,
            json={
                "client_event_id": "xh-tx-1",
                "occurred_at": now_ms,
                "amount_cents": 3500,
                "direction": "expense",
                "channel": "alipay",
                "merchant": "小红奶茶",
                "purpose": "小红奶茶",
                "purpose_source": "user",
            },
        )
        self.assertEqual(r_xh_tx.status_code, 200)
        self.assertEqual(r_xh_tx.json()["transaction"]["user_id"], xh_uid)

        r_xh_budget = self.client.put("/api/settings", headers=xh_headers, json={"monthly_budget_cents": 150000})
        self.assertEqual(r_xh_budget.status_code, 200)
        self.assertEqual(r_xh_budget.json()["monthly_budget_cents"], 150000)

        # admin只看到自己的 1 笔，小红只看到自己的 1 笔
        self.assertEqual(self.client.get("/api/transactions", headers=xg_headers).json()["total"], 1)
        self.assertEqual(self.client.get("/api/transactions", headers=xh_headers).json()["total"], 1)

        # 5. admin清空邀请码可暂停新注册，并能看到全部账号统计
        pause_r = self.client.put("/api/auth/invite-code", headers=xg_headers, json={"invite_code": ""})
        self.assertEqual(pause_r.status_code, 200)
        self.assertFalse(pause_r.json()["registration_open"])
        self.assertEqual(
            self.client.post(
                "/api/auth/register",
                json={"username": "小蓝", "password": "user123456", "invite_code": "changeme-invite"},
            ).status_code,
            403,
        )
        users_r = self.client.get("/api/auth/users", headers=xg_headers).json()["users"]
        self.assertEqual(len(users_r), 2)
        self.assertEqual(users_r[0]["username"], "admin")
        self.assertEqual(users_r[0]["tx_count"], 1)
        self.assertEqual(users_r[1]["username"], "小红")
        self.assertEqual(users_r[1]["tx_count"], 1)

        # 6. 登出后会话令牌立即失效
        self.assertEqual(self.client.post("/api/auth/logout", headers=xh_headers).status_code, 200)
        self.assertEqual(self.client.get("/api/auth/me", headers=xh_headers).status_code, 401)

    def test_v195_encrypted_transport_rpc_replay_protection_and_enforcement(self) -> None:
        import base64
        import json
        import uuid
        from app.crypto_transport import decrypt_envelope, encrypt_envelope

        sec_dir = tempfile.TemporaryDirectory()
        self.addCleanup(sec_dir.cleanup)
        secret = "demo-cloud-aes256-secret-2026"
        sec_app = create_app(
            db_path=os.path.join(sec_dir.name, "enc.db"),
            api_token="cloud-tok",
            transport_secret=secret,
            require_encrypted_transport=True,
        )
        sec_client = TestClient(sec_app)

        # 1. /health 保持可探测并宣告强制加密状态
        h = sec_client.get("/health").json()
        self.assertTrue(h["encrypted_transport_enabled"])
        self.assertTrue(h["encrypted_transport_required"])

        # 2. 明文直调业务接口必须被 426 拒绝（防止账单/登录密码在公网 HTTP 裸奔）
        self.assertEqual(
            sec_client.get("/api/auth/me", headers={"Authorization": "Bearer cloud-tok"}).status_code,
            426,
        )
        self.assertEqual(
            sec_client.post("/api/auth/login", json={"username": "admin", "password": "changeme123456"}).status_code,
            426,
        )

        def call_encrypted(method: str, path: str, query: str = "", auth: str = "", body_obj=None, ts_override=None, nonce_override=None):
            raw_body = json.dumps(body_obj).encode("utf-8") if body_obj is not None else b""
            env = encrypt_envelope(
                secret,
                {
                    "method": method,
                    "path": path,
                    "query": query,
                    "auth": auth,
                    "content_type": "application/json; charset=utf-8" if body_obj is not None else "",
                    "body_b64": base64.b64encode(raw_body).decode("ascii"),
                    "ts": ts_override if ts_override is not None else int(time.time() * 1000),
                    "nonce": nonce_override if nonce_override is not None else uuid.uuid4().hex,
                },
            )
            r = sec_client.post("/api/e2e/rpc", json=env)
            return r, env

        # 3. 通过加密信道登录admin + 记一笔加密账单 + 查询月总览
        r_login, env_login = call_encrypted(
            "POST", "/api/auth/login", body_obj={"username": "admin", "password": "changeme123456"}
        )
        self.assertEqual(r_login.status_code, 200)
        dec_login = decrypt_envelope(secret, r_login.json())
        self.assertEqual(dec_login["status"], 200)
        login_json = json.loads(base64.b64decode(dec_login["body_b64"]).decode("utf-8"))
        self.assertTrue(login_json["ok"])
        alu_tok = login_json["token"]

        # 4. 重放完全相同的加密信封必须被防重放拦截 (400)
        r_replay = sec_client.post("/api/e2e/rpc", json=env_login)
        self.assertEqual(r_replay.status_code, 400)

        # 5. 过期时间戳（10分钟前）必须被拒绝 (400)
        r_old, _ = call_encrypted(
            "GET", "/api/auth/me", auth=f"Bearer {alu_tok}", ts_override=int(time.time() * 1000) - 600_000
        )
        self.assertEqual(r_old.status_code, 400)

        # 6. 错误密钥加密的信封必须被 GCM 认证拒绝 (400)
        bad_env = encrypt_envelope(
            "wrong-secret-key",
            {"method": "GET", "path": "/api/auth/me", "ts": int(time.time() * 1000), "nonce": uuid.uuid4().hex},
        )
        self.assertEqual(sec_client.post("/api/e2e/rpc", json=bad_env).status_code, 400)

        # 7. 加密写入账单并在云端实时解密聚合
        r_tx, _ = call_encrypted(
            "POST",
            "/api/transactions",
            auth=f"Bearer {alu_tok}",
            body_obj={
                "client_event_id": "e2e-tx-1",
                "occurred_at": int(time.time() * 1000),
                "amount_cents": 4500,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "加密咖啡店",
                "purpose": "本地加密云端解密测试",
                "purpose_source": "user",
            },
        )
        self.assertEqual(r_tx.status_code, 200)
        dec_tx = decrypt_envelope(secret, r_tx.json())
        self.assertEqual(dec_tx["status"], 200)
        tx_json = json.loads(base64.b64decode(dec_tx["body_b64"]).decode("utf-8"))
        self.assertEqual(tx_json["transaction"]["merchant"], "加密咖啡店")
        self.assertEqual(tx_json["transaction"]["amount_cents"], 4500)

        # 8. OTA 短效下载票据可在不暴露明文 Token 的情况下下载更新包，且伪造票据会被拦截
        upd_dir = os.path.join(sec_dir.name, "updates")
        os.makedirs(upd_dir, exist_ok=True)
        apk_bytes = b"PK\x03\x04e2e-ota-test"
        with open(os.path.join(upd_dir, "AutoLedger-test.apk"), "wb") as f:
            f.write(apk_bytes)
        with open(os.path.join(upd_dir, "latest.json"), "w", encoding="utf-8") as f:
            json.dump({"version_code": 99, "version_name": "9.9.9", "file_name": "AutoLedger-test.apk"}, f)

        r_ota, _ = call_encrypted("GET", "/api/app-update/latest", auth=f"Bearer {alu_tok}")
        ota_meta = json.loads(base64.b64decode(decrypt_envelope(secret, r_ota.json())["body_b64"]).decode("utf-8"))
        self.assertIn("dl_ticket=", ota_meta["download_path"])
        # 用短效票据下载（不带 Authorization 头）成功
        r_dl = sec_client.get(ota_meta["download_path"])
        self.assertEqual(r_dl.status_code, 200)
        self.assertEqual(r_dl.content, apk_bytes)
        # 无票据/伪造票据下载被 426 拦截
        self.assertEqual(sec_client.get("/api/app-update/download?dl_ticket=9999999999.bad").status_code, 426)

    def test_v200_encrypted_sms_otp_relay_isolation_ttl_and_burn(self) -> None:
        # 1. 初始状态为空
        st0 = self.client.get("/api/otp/status", headers=self.headers).json()
        self.assertFalse(st0["has_new"])
        self.assertEqual(st0["count"], 0)

        # 2. PhoneA 推送一条本地 ChaCha20-Poly1305 加密后的密文包
        push_r = self.client.post(
            "/api/otp/push",
            headers=self.headers,
            json={
                "source_device": "PhoneA",
                "cipher": "chacha20-poly1305-pbkdf2-sha512",
                "salt_b64": "MTIzNDU2Nzg5MDEyMzQ1Ng==",
                "nonce_b64": "MTIzNDU2Nzg5MDEy",
                "ct_b64": "b3BhcXVlLWVuY3J5cHRlZC1vdHAtYmxvYi1vbmx5",
                "ttl_seconds": 300,
            },
        )
        self.assertEqual(push_r.status_code, 200)
        otp_id = push_r.json()["id"]

        # 3. /api/otp/status 只返回到达信号，绝不泄露密文或密钥材料；/api/otp/wait 立刻返回新到达信号
        st1 = self.client.get("/api/otp/status", headers=self.headers).json()
        self.assertTrue(st1["has_new"])
        self.assertEqual(st1["count"], 1)
        self.assertEqual(st1["latest_source_device"], "PhoneA")
        self.assertNotIn("ct_b64", st1["items"][0])
        self.assertNotIn("salt_b64", st1["items"][0])

        w_new = self.client.get("/api/otp/wait?since_id=&timeout=1", headers=self.headers).json()
        self.assertTrue(w_new["changed"])
        self.assertEqual(w_new["latest_id"], otp_id)
        w_same = self.client.get(f"/api/otp/wait?since_id={otp_id}&timeout=1", headers=self.headers).json()
        self.assertFalse(w_same["changed"])

        # 4. 其他账号（小红）完全看不到也拉不到admin的加密验证码
        reg_xh = self.client.post(
            "/api/auth/register",
            json={"username": "小红OTP测试", "password": "user123456", "invite_code": "changeme-invite"},
        ).json()
        xh_headers = {"Authorization": f"Bearer {reg_xh['token']}"}
        self.assertEqual(self.client.get("/api/otp/status", headers=xh_headers).json()["count"], 0)
        self.assertEqual(self.client.post(f"/api/otp/{otp_id}/pull", headers=xh_headers, json={"burn_after_read": True}).status_code, 404)

        # 5. 授权设备手动拉取（先不阅后即焚 -> 仍保留；再阅后即焚 -> 立刻销毁）
        pull_keep = self.client.post(f"/api/otp/{otp_id}/pull", headers=self.headers, json={"burn_after_read": False}).json()
        self.assertTrue(pull_keep["found"])
        self.assertFalse(pull_keep["item"]["burned"])
        self.assertEqual(pull_keep["item"]["ct_b64"], "b3BhcXVlLWVuY3J5cHRlZC1vdHAtYmxvYi1vbmx5")
        self.assertEqual(self.client.get("/api/otp/status", headers=self.headers).json()["count"], 1)

        pull_burn = self.client.post("/api/otp/pull-latest", headers=self.headers, json={"burn_after_read": True}).json()
        self.assertTrue(pull_burn["found"])
        self.assertTrue(pull_burn["item"]["burned"])
        self.assertEqual(self.client.get("/api/otp/status", headers=self.headers).json()["count"], 0)
        self.assertEqual(self.client.post(f"/api/otp/{otp_id}/pull", headers=self.headers, json={"burn_after_read": True}).status_code, 404)

    def test_v203_security_hardening_ssrf_sessions_cloud_surface_and_waiters(self) -> None:
        # 1. SSRF 防护：拦截内网 IP、云厂商元数据 100.100.100.200、非 HTTPS 地址
        for bad_url in (
            "http://127.0.0.1:8765",
            "https://127.0.0.1:8765",
            "https://100.100.100.200/latest/meta-data/",
            "https://169.254.169.254/latest/meta-data/",
            "https://10.0.0.1/v1",
            "http://api.deepseek.com/v1",
            "https://localhost/v1",
        ):
            r = self.client.post(
                "/api/subscriptions/parse-screenshot",
                headers=self.headers,
                json={"ocr_lines": ["88VIP"], "client_llm_base_url": bad_url},
            )
            self.assertEqual(r.status_code, 400, f"应拦截不安全地址: {bad_url}")

        # 2. 修改密码后自动吊销其他设备的旧会话令牌（仅保留当前设备）
        tok_a = self.client.post(
            "/api/auth/login", json={"username": "admin", "password": "changeme123456", "device_name": "PhoneA"}
        ).json()["token"]
        tok_b = self.client.post(
            "/api/auth/login", json={"username": "admin", "password": "changeme123456", "device_name": "OldPhone"}
        ).json()["token"]
        ch = self.client.post(
            "/api/auth/change-password",
            headers={"Authorization": f"Bearer {tok_a}"},
            json={"old_password": "changeme123456", "new_password": "hardened2026"},
        )
        self.assertEqual(ch.status_code, 200)
        self.assertGreaterEqual(ch.json()["revoked_other_sessions"], 1)
        # 当前会话仍有效，其他旧设备会话立即 401 失效
        self.assertEqual(self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {tok_a}"}).status_code, 200)
        self.assertEqual(self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {tok_b}"}).status_code, 401)

        # 3. 严格云端模式：关闭旧版 Web 看板 / 与 OpenAPI 文档、隐藏 /health 版本号指纹、支持禁用旧 API_TOKEN
        sec_dir = tempfile.TemporaryDirectory()
        self.addCleanup(sec_dir.cleanup)
        sec_app = create_app(
            db_path=os.path.join(sec_dir.name, "strict.db"),
            api_token="legacy-tok",
            transport_secret="strict-secret-2026",
            require_encrypted_transport=True,
            disable_legacy_api_token=True,
        )
        sc = TestClient(sec_app)
        self.assertEqual(sc.get("/").status_code, 404)
        self.assertEqual(sc.get("/docs").status_code, 404)
        h = sc.get("/health").json()
        self.assertTrue(h["ok"])
        self.assertTrue(h["encrypted_transport_required"])
        self.assertNotIn("version", h)
        self.assertNotIn("service", h)

        # 禁用旧 API_TOKEN 时，即使走加密网关也拒绝旧 API_TOKEN（仅允许独立账号会话令牌）
        import base64, json, uuid
        from app.crypto_transport import decrypt_envelope, encrypt_envelope

        env = encrypt_envelope(
            "strict-secret-2026",
            {
                "method": "GET",
                "path": "/api/auth/me",
                "auth": "Bearer legacy-tok",
                "ts": int(time.time() * 1000),
                "nonce": uuid.uuid4().hex,
            },
        )
        r_leg = sc.post("/api/e2e/rpc", json=env)
        self.assertEqual(r_leg.status_code, 200)
        self.assertEqual(decrypt_envelope("strict-secret-2026", r_leg.json())["status"], 401)

        # 4. 验证 OtpRelayStore 并发监听上限（超过 max_waiters 自动淘汰最旧 waiter）
        import asyncio
        from app.otp_relay import OtpRelayStore

        store = OtpRelayStore(max_waiters_per_user=2)

        async def _test_waiters():
            t1 = asyncio.create_task(store.wait_for_new(1, since_id="", timeout_seconds=5))
            await asyncio.sleep(0.02)
            t2 = asyncio.create_task(store.wait_for_new(1, since_id="", timeout_seconds=5))
            await asyncio.sleep(0.02)
            t3 = asyncio.create_task(store.wait_for_new(1, since_id="", timeout_seconds=1))
            # t1 被自动淘汰，应当立刻返回而非死等 5 秒
            r1 = await asyncio.wait_for(t1, timeout=0.5)
            self.assertFalse(r1["changed"])
            t2.cancel()
            t3.cancel()

        asyncio.run(_test_waiters())

    def test_v205_phone_plans_balance_deduction_recharge_and_precharge(self) -> None:
        import datetime as dt
        from app.phone_plans import enrich_phone_plan, get_upcoming_phone_precharges_for_month, sync_phone_plan_deductions
        from app.qq_bot import TZ_SHANGHAI

        today = dt.datetime.now(TZ_SHANGHAI).date()
        cur_ym = f"{today.year:04d}-{today.month:02d}"

        # 1. 创建两张电话卡：主卡余额足够撑多期，副卡余额低于预警/月租应立即触发首页本月预扣
        r1 = self.client.post(
            "/api/phone-plans",
            headers=self.headers,
            json={
                "name": "中国移动主卡",
                "carrier": "中国移动",
                "phone_tail": "8866",
                "plan_description": "8元保号套餐 + 20元30G流量包",
                "monthly_fee_cents": 2800,
                "recharge_amount_cents": 10000,
                "balance_cents": 8500,
                "billing_day": 1,
                "low_balance_threshold_cents": 1000,
                "remind_days_before": 5,
                "category": "居家",
                "owner": "me",
            },
        )
        self.assertEqual(r1.status_code, 200)
        p1 = r1.json()["phone_plan"]
        self.assertEqual(p1["balance_cents"], 8500)
        self.assertEqual(p1["monthly_fee_cents"], 2800)
        self.assertEqual(p1["recharge_amount_cents"], 10000)
        self.assertEqual(p1["months_covered"], 3)
        self.assertFalse(p1["is_due_soon"])

        r2 = self.client.post(
            "/api/phone-plans",
            headers=self.headers,
            json={
                "name": "中国联通流量副卡",
                "carrier": "中国联通",
                "phone_tail": "3319",
                "plan_description": "29元100G通用+30G定向",
                "monthly_fee_cents": 2900,
                "recharge_amount_cents": 5000,
                "balance_cents": 1200,
                "billing_day": 15,
                "low_balance_threshold_cents": 1500,
                "remind_days_before": 5,
                "category": "居家",
                "owner": "me",
            },
        )
        self.assertEqual(r2.status_code, 200)
        p2 = r2.json()["phone_plan"]
        self.assertTrue(p2["is_low_balance"])
        self.assertTrue(p2["is_due_soon"])

        # 2. 首页月账单「本月待扣 / 预扣费」应自动包含余额不足的副卡（按固定充值金额 ¥50 预扣）
        ov = self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers)
        self.assertEqual(ov.status_code, 200)
        precharges = ov.json()["upcoming_precharges"]
        phone_pre = [x for x in precharges if x.get("item_type") == "phone_plan"]
        self.assertEqual(len(phone_pre), 1)
        self.assertEqual(phone_pre[0]["phone_plan_id"], p2["id"])
        self.assertEqual(phone_pre[0]["amount_cents"], 5000)
        self.assertEqual(phone_pre[0]["billing_cycle"], "phone_recharge")
        self.assertGreaterEqual(ov.json()["summary"]["upcoming_precharge_cents"], 5000)

        # 3. 模拟时间推进 2 个扣费周期，验证幂等自动扣月租（含不重复扣费）
        db = self.app.state.db
        p1_raw = db.find_phone_plan(p1["id"], user_id=1)
        self.assertIsNotNone(p1_raw)
        # 人为把基准月回退 2 个月再执行两次 sync，验证恰好扣 2 次月租且第二次幂等为 0
        y, m = today.year, today.month
        for _ in range(2):
            y, m = (y - 1, 12) if m == 1 else (y, m - 1)
        with db.connection() as conn:
            conn.execute("UPDATE phone_plans SET last_deducted_ym = ? WHERE id = ?", (f"{y:04d}-{m:02d}", p1["id"]))
        sim_ref = dt.date(today.year, today.month, 28)
        d_first = sync_phone_plan_deductions(db, user_id=1, today=sim_ref)
        self.assertGreaterEqual(d_first, 2)
        d_second = sync_phone_plan_deductions(db, user_id=1, today=sim_ref)
        self.assertEqual(d_second, 0)
        p1_after_deduct = db.find_phone_plan(p1["id"], user_id=1)
        self.assertEqual(p1_after_deduct["balance_cents"], 8500 - 2 * 2800)  # 2900 分 = ¥29.00

        # 4. 手动按固定充值金额一键充值（默认不重复记支出账单；勾选记账时才入账单）
        p2_before_recharge = db.find_phone_plan(p2["id"], user_id=1)["balance_cents"]
        tx_before = len(self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers).json()["transactions"])
        rec_no_tx = self.client.post(
            f"/api/phone-plans/{p2['id']}/recharge",
            headers=self.headers,
            json={"record_expense": False},
        )
        self.assertEqual(rec_no_tx.status_code, 200)
        p2_after = rec_no_tx.json()["phone_plan"]
        self.assertEqual(p2_after["balance_cents"], p2_before_recharge + 5000)
        self.assertFalse(p2_after["is_low_balance"])
        tx_after_no = len(self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers).json()["transactions"])
        self.assertEqual(tx_after_no, tx_before)

        # 再次充值并显式勾选 record_expense=True，验证自动生成一笔消费账单
        rec_with_tx = self.client.post(
            f"/api/phone-plans/{p1['id']}/recharge",
            headers=self.headers,
            json={"amount_cents": 10000, "record_expense": True},
        )
        self.assertEqual(rec_with_tx.status_code, 200)
        self.assertIsNotNone(rec_with_tx.json()["created_transaction_id"])
        tx_after_yes = len(self.client.get(f"/api/monthly-overview?ym={cur_ym}&owner=me", headers=self.headers).json()["transactions"])
        self.assertEqual(tx_after_yes, tx_before + 1)

        # 5. 多账号完全隔离：新注册用户看不到、也不能操作管理员的电话卡
        reg_u2 = self.client.post(
            "/api/auth/register",
            json={
                "username": "phone_user_b",
                "password": "password123",
                "display_name": "测试B",
                "invite_code": "changeme-invite",
                "device_name": "PhoneB",
            },
        )
        self.assertEqual(reg_u2.status_code, 200)
        u2_headers = {"Authorization": f"Bearer {reg_u2.json()['token']}"}
        self.assertEqual(self.client.get("/api/phone-plans", headers=u2_headers).json()["items"], [])
        self.assertEqual(
            self.client.post(f"/api/phone-plans/{p1['id']}/recharge", headers=u2_headers, json={}).status_code,
            404,
        )

        # 6. 编辑校准与删除
        upd = self.client.put(
            f"/api/phone-plans/{p2['id']}",
            headers=self.headers,
            json={"balance_cents": 9900, "plan_description": "已升级29元150G大流量卡"},
        )
        self.assertEqual(upd.status_code, 200)
        self.assertEqual(upd.json()["phone_plan"]["balance_cents"], 9900)
        self.assertEqual(upd.json()["phone_plan"]["plan_description"], "已升级29元150G大流量卡")

        del_r = self.client.delete(f"/api/phone-plans/{p2['id']}", headers=self.headers)
        self.assertEqual(del_r.status_code, 200)
        remaining = self.client.get("/api/phone-plans", headers=self.headers).json()["items"]
        self.assertEqual(len(remaining), 1)

    def test_v208_credit_bills_jd_baitiao_douyin_pay_and_precharge(self) -> None:
        from app.credit_bills import seed_default_credit_bills_if_needed

        # 1. 创建京东白条（3 期账单合计 1007.88）与抖音月付（2 期账单合计 86.22，总额 1000，可用 913.78）
        r_jd = self.client.post(
            "/api/credit-bills",
            headers=self.headers,
            json={
                "name": "京东白条",
                "provider": "jd_baitiao",
                "repay_day": 11,
                "auto_repay": False,
                "monthly_bills": [
                    {"ym": "2026-12", "amount_cents": 46451, "paid": False},
                    {"ym": "2027-01", "amount_cents": 46451, "paid": False},
                    {"ym": "2027-02", "amount_cents": 7886, "paid": False},
                ],
                "remind_days_before": 5,
                "category": "购物",
                "owner": "me",
            },
        )
        self.assertEqual(r_jd.status_code, 200)
        jd = r_jd.json()["credit_bill"]
        self.assertEqual(jd["total_outstanding_cents"], 100788)
        self.assertEqual(jd["next_bill_ym"], "2026-12")
        self.assertEqual(jd["next_repay_date"], "2026-12-11")
        self.assertEqual(jd["next_bill_amount_cents"], 46451)
        self.assertEqual(jd["unpaid_months_count"], 3)

        r_dy = self.client.post(
            "/api/credit-bills",
            headers=self.headers,
            json={
                "name": "抖音月付",
                "provider": "douyin_pay",
                "repay_day": 6,
                "auto_repay": True,
                "repay_account": "示例银行(0000)",
                "credit_limit_cents": 100000,
                "monthly_bills": [
                    {"ym": "2026-12", "amount_cents": 6159, "paid": False},
                    {"ym": "2027-01", "amount_cents": 2463, "paid": False},
                ],
                "remind_days_before": 5,
                "category": "购物",
                "owner": "me",
            },
        )
        self.assertEqual(r_dy.status_code, 200)
        dy = r_dy.json()["credit_bill"]
        self.assertEqual(dy["total_outstanding_cents"], 8622)
        self.assertEqual(dy["available_limit_cents"], 91378)
        self.assertEqual(dy["next_repay_date"], "2026-12-06")

        # 2. 联动 2026-12 月账单「本月待扣 / 预付款」：应包含京东白条 464.51 + 抖音月付 61.59 = 526.10
        ov12 = self.client.get("/api/monthly-overview?ym=2026-12&owner=me", headers=self.headers).json()
        credit_pres = [x for x in ov12["upcoming_precharges"] if x.get("item_type") == "credit_bill"]
        self.assertEqual(len(credit_pres), 2)
        self.assertEqual(sum(x["amount_cents"] for x in credit_pres), 46451 + 6159)

        # 3. 标记抖音月付 2026-12 已还（默认不记账防重复）-> 全部待还变为 24.63，可用额度恢复为 975.37
        pay_r = self.client.post(
            f"/api/credit-bills/{dy['id']}/pay",
            headers=self.headers,
            json={"ym": "2026-12", "record_expense": False},
        )
        self.assertEqual(pay_r.status_code, 200)
        dy_after = pay_r.json()["credit_bill"]
        self.assertEqual(dy_after["total_outstanding_cents"], 2463)
        self.assertEqual(dy_after["available_limit_cents"], 97537)
        self.assertEqual(dy_after["next_bill_ym"], "2027-01")
        self.assertIsNone(pay_r.json()["created_transaction_id"])

        # 4. 标记京东白条 2026-12 已还并勾选记账 -> 剩余 543.37 且创建消费记录
        pay_jd = self.client.post(
            f"/api/credit-bills/{jd['id']}/pay",
            headers=self.headers,
            json={"ym": "2026-12", "record_expense": True},
        )
        self.assertEqual(pay_jd.status_code, 200)
        self.assertEqual(pay_jd.json()["credit_bill"]["total_outstanding_cents"], 46451 + 7886)
        self.assertIsNotNone(pay_jd.json()["created_transaction_id"])

        # 5. 验证云端幂等初始化函数：已有账单时不会重复写入；空库仅写入一次（2 条）
        self.assertEqual(seed_default_credit_bills_if_needed(self.app.state.db, user_id=1), 0)
        self.assertEqual(self.client.delete(f"/api/credit-bills/{jd['id']}", headers=self.headers).status_code, 200)
        self.assertEqual(self.client.delete(f"/api/credit-bills/{dy['id']}", headers=self.headers).status_code, 200)
        # 已被标记 credit_bills_seeded_v208=1，即使用户全部删光也不会重新生成
        self.assertEqual(seed_default_credit_bills_if_needed(self.app.state.db, user_id=1), 0)

    def test_v210_monthly_commitment_summary_hot_config_and_delta_ota(self) -> None:
        import base64
        import datetime as dt
        import hashlib
        import json
        import uuid
        from pathlib import Path
        from apk_delta import apply_delta_patch, create_delta_patch
        from app.crypto_transport import decrypt_envelope, encrypt_envelope
        from app.planning import shift_ym
        from app.qq_bot import TZ_SHANGHAI

        today = dt.datetime.now(TZ_SHANGHAI).date()
        cur_ym = f"{today.year:04d}-{today.month:02d}"
        next_ym = shift_ym(cur_ym, 1)
        next_year, next_month = [int(x) for x in next_ym.split("-")]

        # 1. 创建全部 5 类应付项目，验证 /api/commitments/monthly-summary 在下个月聚合精准无重复
        # (1) 信用账单：next_ym 有待还 464.51
        self.assertEqual(
            self.client.post(
                "/api/credit-bills",
                headers=self.headers,
                json={
                    "name": "京东白条",
                    "provider": "jd_baitiao",
                    "repay_day": 11,
                    "monthly_bills": [{"ym": next_ym, "amount_cents": 46451, "paid": False}],
                    "owner": "me",
                },
            ).status_code,
            200,
        )
        # (2) 电话卡：月租 30，余额 25（本月已扣过），下个月余额不足月租应触发固定充值 50
        self.assertEqual(
            self.client.post(
                "/api/phone-plans",
                headers=self.headers,
                json={
                    "name": "联通主卡",
                    "carrier": "中国联通",
                    "monthly_fee_cents": 3000,
                    "recharge_amount_cents": 5000,
                    "balance_cents": 2500,
                    "billing_day": 1,
                    "low_balance_threshold_cents": 0,
                    "owner": "me",
                },
            ).status_code,
            200,
        )
        # (3) 会员订阅：1 项自动续费(30元) + 1 项手动不续费(99元，不应计入)
        self.assertEqual(
            self.client.post(
                "/api/subscriptions",
                headers=self.headers,
                json={
                    "name": "B站大会员",
                    "amount_cents": 3000,
                    "billing_cycle": "monthly",
                    "expire_date": f"{next_year:04d}-{next_month:02d}-15",
                    "auto_renew": True,
                    "renew_mode": "auto",
                    "plan_renew": True,
                    "owner": "me",
                },
            ).status_code,
            200,
        )
        self.assertEqual(
            self.client.post(
                "/api/subscriptions",
                headers=self.headers,
                json={
                    "name": "不续费会员",
                    "amount_cents": 9900,
                    "billing_cycle": "yearly",
                    "expire_date": f"{next_year:04d}-{next_month:02d}-18",
                    "auto_renew": False,
                    "renew_mode": "manual",
                    "plan_renew": False,
                    "owner": "me",
                },
            ).status_code,
            200,
        )
        # (4) 固定账单：房租/宽带 39 元
        rec_r = self.client.post(
            "/api/recurring",
            headers=self.headers,
            json={
                "name": "宽带月租",
                "amount_cents": 3900,
                "direction": "expense",
                "category": "居家",
                "owner": "me",
                "day_of_month": 5,
                "enabled": True,
            },
        )
        self.assertEqual(rec_r.status_code, 200)
        rec_id = rec_r.json()["rule"]["id"]
        # 标记本月固定账单已自动入账：校验本月跳过该规则，但下个月仍正常计入
        with self.app.state.db.connection() as conn:
            conn.execute("UPDATE recurring_rules SET last_run_ym = ? WHERE id = ?", (cur_ym, rec_id))

        # (5) 近期预付款：下月计划购买冬衣 200 元
        self.assertEqual(
            self.client.post(
                "/api/planned-expenses",
                headers=self.headers,
                json={
                    "title": "过冬外套",
                    "amount_cents": 20000,
                    "group_key": "shopping",
                    "target_ym": next_ym,
                    "expected_date": f"{next_year:04d}-{next_month:02d}-20",
                    "owner": "me",
                },
            ).status_code,
            200,
        )

        # 验证本月：固定账单已入账被跳过，不应重复统计
        cur_sum = self.client.get(f"/api/commitments/monthly-summary?ym={cur_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(cur_sum["ym"], cur_ym)
        self.assertFalse(any(it["item_type"] == "recurring" and it["ref_id"] == rec_id for it in cur_sum["items"]))

        # 验证下月：精确汇总全部 5 类 = 46451 + 5000 + 3000 + 3900 + 20000 = 78351 分
        nxt_sum = self.client.get(f"/api/commitments/monthly-summary?ym={next_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(nxt_sum["ym"], next_ym)
        self.assertEqual(nxt_sum["total_due_cents"], 46451 + 5000 + 3000 + 3900 + 20000)
        self.assertEqual(nxt_sum["item_count"], 5)
        types_present = {it["item_type"] for it in nxt_sum["items"]}
        self.assertEqual(types_present, {"credit_bill", "phone_plan", "subscription", "recurring", "planned"})
        # 未勾选续费的手动会员绝不混入
        self.assertFalse(any("不续费会员" in it["name"] for it in nxt_sum["items"]))

        # 2. 验证 /api/app-update/rules 返回默认热配置 ui_config（运营商/白条预设/充值档位）
        rules_res = self.client.get("/api/app-update/rules", headers=self.headers).json()
        self.assertGreaterEqual(rules_res["rules_version"], 1)
        self.assertIn("ui_config", rules_res)
        self.assertTrue(len(rules_res["ui_config"]["credit_bill_presets"]) >= 2)
        self.assertIn("中国移动", rules_res["ui_config"]["carrier_presets"])

        # 3. 验证 apk_delta 二进制增量补丁精确还原 + 严格加密模式下的 /api/app-update/download-patch
        sec_dir = tempfile.TemporaryDirectory()
        self.addCleanup(sec_dir.cleanup)
        secret = "delta-ota-secret-2026"
        sec_app = create_app(
            db_path=os.path.join(sec_dir.name, "delta.db"),
            api_token="delta-tok",
            transport_secret=secret,
            require_encrypted_transport=True,
        )
        sc = TestClient(sec_app)
        upd_dir = Path(sec_dir.name) / "updates"
        upd_dir.mkdir(parents=True, exist_ok=True)

        # 模拟两个 300KB 的 APK：大部分 ZIP 条目完全一致，仅中部偏移变化且插入 8KB 新 DEX 数据
        shared_model = b"PK\x03\x04MLKIT_MODEL_DATA_" + os.urandom(250_000)
        old_apk = upd_dir / "old.apk"
        new_apk = upd_dir / "AutoLedger-v2.1.0.apk"
        patch_file = upd_dir / "AutoLedger-v2.0.8-to-v2.1.0.patch"
        old_apk.write_bytes(b"PK\x03\x04OLD_DEX_" + (b"A" * 12_000) + shared_model + b"TAIL_OLD")
        new_apk.write_bytes(b"PK\x03\x04NEW_DEX_SHIFTED_" + (b"B" * 12_345) + shared_model + b"TAIL_NEW")

        info = create_delta_patch(old_apk, new_apk, patch_file, verify=True)
        # 250KB 共享模型被 COPY 复用，补丁体积远小于全量包
        self.assertLess(info["patch_size_bytes"], 20_000)
        rebuilt = Path(sec_dir.name) / "rebuilt.apk"
        self.assertEqual(apply_delta_patch(old_apk, patch_file, rebuilt), info["target_sha256"])
        self.assertEqual(rebuilt.read_bytes(), new_apk.read_bytes())

        (upd_dir / "latest.json").write_text(
            json.dumps(
                {
                    "version_code": 24,
                    "version_name": "2.1.0",
                    "file_name": new_apk.name,
                    "sha256": info["target_sha256"],
                    "size_bytes": info["target_size_bytes"],
                    "patches": [
                        {
                            "base_version_code": 23,
                            "base_version_name": "2.0.8",
                            "base_sha256": info["base_sha256"],
                            "patch_file": patch_file.name,
                            "patch_size_bytes": info["patch_size_bytes"],
                            "patch_sha256": info["patch_sha256"],
                        }
                    ],
                }
            ),
            encoding="utf-8",
        )

        # 通过加密网关携带本机 base_sha256 查询 -> 必须命中 patch_available=True 及带 dl_ticket 的补丁下载地址
        env = encrypt_envelope(
            secret,
            {
                "method": "GET",
                "path": "/api/app-update/latest",
                "query": f"base_version_code=23&base_sha256={info['base_sha256']}",
                "auth": "Bearer delta-tok",
                "ts": int(time.time() * 1000),
                "nonce": uuid.uuid4().hex,
            },
        )
        r_meta = sc.post("/api/e2e/rpc", json=env)
        self.assertEqual(r_meta.status_code, 200)
        meta_json = json.loads(base64.b64decode(decrypt_envelope(secret, r_meta.json())["body_b64"]).decode("utf-8"))
        self.assertTrue(meta_json["patch_available"])
        self.assertEqual(meta_json["patch_file_name"], patch_file.name)
        self.assertIn("dl_ticket=", meta_json["patch_download_path"])

        # 用合法短效票据下载补丁成功；伪造票据或路径穿越被拒绝
        r_p = sc.get(meta_json["patch_download_path"])
        self.assertEqual(r_p.status_code, 200)
        self.assertEqual(hashlib.sha256(r_p.content).hexdigest(), info["patch_sha256"])
        self.assertEqual(
            sc.get(f"/api/app-update/download-patch?file={patch_file.name}&dl_ticket=9999999999.bad").status_code,
            426,
        )
        self.assertEqual(
            sc.get(meta_json["patch_download_path"].replace(patch_file.name, "../secret.patch")).status_code,
            400,
        )

    def test_v212_friend_loans_and_commitment_linkage(self) -> None:
        import datetime as dt
        from app.qq_bot import TZ_SHANGHAI

        now_cn = dt.datetime.now(TZ_SHANGHAI).date()
        cur_ym = f"{now_cn.year:04d}-{now_cn.month:02d}"
        next_year = now_cn.year + (1 if now_cn.month == 12 else 0)
        next_month = 1 if now_cn.month == 12 else now_cn.month + 1
        next_ym = f"{next_year:04d}-{next_month:02d}"

        # 1. 新增两笔朋友借账：一笔填了下月日期（应计入下月应付总计），一笔不填日期（仅单独展示，不计入月汇总）
        r1 = self.client.post(
            "/api/friend-loans",
            headers=self.headers,
            json={
                "friend_name": "老王",
                "title": "周五聚餐代付",
                "amount_cents": 18800,
                "due_date": f"{next_ym}-15",
                "is_paid": False,
                "note": "发工资还",
            },
        )
        self.assertEqual(r1.status_code, 200)
        loan1 = r1.json()["friend_loan"]
        self.assertEqual(loan1["due_ym"], next_ym)
        self.assertFalse(loan1["is_paid"])

        r2 = self.client.post(
            "/api/friend-loans",
            headers=self.headers,
            json={
                "friend_name": "小李",
                "title": "临时周转",
                "amount_cents": 50000,
                "is_paid": False,
            },
        )
        self.assertEqual(r2.status_code, 200)
        loan2 = r2.json()["friend_loan"]
        self.assertEqual(loan2["due_ym"], "")
        self.assertEqual(loan2["due_date"], "")

        # 2. 校验下月应付总计：只计入填了下月日期的 188 元，绝不混入无日期的 500 元
        nxt_sum = self.client.get(f"/api/commitments/monthly-summary?ym={next_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(nxt_sum["total_due_cents"], 18800)
        self.assertEqual(nxt_sum["item_count"], 1)
        self.assertEqual(nxt_sum["items"][0]["item_type"], "friend_loan")
        self.assertEqual(nxt_sum["items"][0]["ref_id"], loan1["id"])

        # 校验本月应付总计：不应混入无日期借账
        cur_sum = self.client.get(f"/api/commitments/monthly-summary?ym={cur_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(cur_sum["total_due_cents"], 0)

        # 3. 切换状态：标为「已还」-> 自动移出下月应付总计，但保留原金额不被清零；再切回「未还」-> 重新计入！
        st_paid = self.client.post(
            f"/api/friend-loans/{loan1['id']}/status",
            headers=self.headers,
            json={"is_paid": True, "record_expense": False},
        )
        self.assertEqual(st_paid.status_code, 200)
        self.assertTrue(st_paid.json()["friend_loan"]["is_paid"])
        self.assertEqual(st_paid.json()["friend_loan"]["amount_cents"], 18800)
        nxt_after_paid = self.client.get(f"/api/commitments/monthly-summary?ym={next_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(nxt_after_paid["total_due_cents"], 0)

        st_unpaid = self.client.post(
            f"/api/friend-loans/{loan1['id']}/status",
            headers=self.headers,
            json={"is_paid": False},
        )
        self.assertEqual(st_unpaid.status_code, 200)
        self.assertFalse(st_unpaid.json()["friend_loan"]["is_paid"])
        nxt_after_revert = self.client.get(f"/api/commitments/monthly-summary?ym={next_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(nxt_after_revert["total_due_cents"], 18800)

        # 4. 标为已还且勾选「同时记入消费账单」-> 产生真实支出记录
        st_paid_tx = self.client.post(
            f"/api/friend-loans/{loan2['id']}/status",
            headers=self.headers,
            json={"is_paid": True, "record_expense": True},
        )
        self.assertEqual(st_paid_tx.status_code, 200)
        self.assertIsNotNone(st_paid_tx.json()["created_transaction_id"])

        # 5. 编辑与删除
        upd = self.client.put(
            f"/api/friend-loans/{loan1['id']}",
            headers=self.headers,
            json={"amount_cents": 20000, "due_ym": next_ym, "due_date": ""},
        )
        self.assertEqual(upd.status_code, 200)
        self.assertEqual(upd.json()["friend_loan"]["amount_cents"], 20000)
        self.assertEqual(upd.json()["friend_loan"]["due_ym"], next_ym)
        self.assertEqual(upd.json()["friend_loan"]["due_date"], "")

        d_res = self.client.delete(f"/api/friend-loans/{loan1['id']}", headers=self.headers)
        self.assertEqual(d_res.status_code, 200)
        remaining = self.client.get("/api/friend-loans", headers=self.headers).json()["items"]
        self.assertEqual(len(remaining), 1)

    def test_v213_pickup_codes_dedup_toggle_and_clear(self):
        now_ms = int(time.time() * 1000)

        # 1. 创建取件码（模拟短信捕获上报）
        r1 = self.client.post(
            "/api/pickup-codes",
            headers=self.headers,
            json={
                "code": "12-3-4567",
                "station": "阳光小区菜鸟驿站",
                "carrier": "菜鸟驿站",
                "raw_text": "【菜鸟驿站】您的包裹已到阳光小区菜鸟驿站，凭取件码12-3-4567到店领取",
                "sender": "106900001234",
                "source_device": "主力机",
                "received_at": now_ms,
            },
        )
        self.assertEqual(r1.status_code, 200)
        self.assertFalse(r1.json()["deduplicated"])
        item1 = r1.json()["pickup_code"]
        self.assertEqual(item1["code"], "12-3-4567")
        self.assertFalse(item1["is_picked"])

        # 2. 三路并发（广播+短信箱+通知栏）上报同一取件码 -> 24小时内自动防重，不生成重复记录
        r1_dup = self.client.post(
            "/api/pickup-codes",
            headers=self.headers,
            json={
                "code": "12-3-4567",
                "station": "阳光小区菜鸟驿站",
                "carrier": "菜鸟驿站",
                "received_at": now_ms + 3000,
            },
        )
        self.assertEqual(r1_dup.status_code, 200)
        self.assertTrue(r1_dup.json()["deduplicated"])
        self.assertEqual(r1_dup.json()["pickup_code"]["id"], item1["id"])

        # 3. 再创建第二条取件码（丰巢）
        r2 = self.client.post(
            "/api/pickup-codes",
            headers=self.headers,
            json={
                "code": "839201",
                "station": "小区东门丰巢柜",
                "carrier": "丰巢",
                "received_at": now_ms + 60_000,
            },
        )
        self.assertEqual(r2.status_code, 200)
        item2 = r2.json()["pickup_code"]

        listing = self.client.get("/api/pickup-codes", headers=self.headers).json()
        self.assertEqual(listing["unpicked_count"], 2)
        self.assertEqual(listing["picked_count"], 0)
        self.assertEqual(listing["items"][0]["id"], item2["id"])  # 最新未取排最前

        # 4. 切换状态：标为「已取」-> 排序自动沉底；再切回「未取」-> 恢复未取
        st_picked = self.client.post(
            f"/api/pickup-codes/{item2['id']}/status",
            headers=self.headers,
            json={"is_picked": True},
        )
        self.assertEqual(st_picked.status_code, 200)
        self.assertTrue(st_picked.json()["pickup_code"]["is_picked"])
        self.assertGreater(st_picked.json()["pickup_code"]["picked_at"], 0)

        after_pick = self.client.get("/api/pickup-codes", headers=self.headers).json()
        self.assertEqual(after_pick["unpicked_count"], 1)
        self.assertEqual(after_pick["picked_count"], 1)
        self.assertEqual(after_pick["items"][0]["id"], item1["id"])  # 未取置顶

        st_revert = self.client.post(
            f"/api/pickup-codes/{item2['id']}/status",
            headers=self.headers,
            json={"is_picked": False},
        )
        self.assertEqual(st_revert.status_code, 200)
        self.assertFalse(st_revert.json()["pickup_code"]["is_picked"])
        self.assertEqual(st_revert.json()["pickup_code"]["picked_at"], 0)

        # 5. 编辑、清理已取与删除
        upd = self.client.put(
            f"/api/pickup-codes/{item1['id']}",
            headers=self.headers,
            json={"station": "北门菜鸟驿站", "note": "大件"},
        )
        self.assertEqual(upd.status_code, 200)
        self.assertEqual(upd.json()["pickup_code"]["station"], "北门菜鸟驿站")
        self.assertEqual(upd.json()["pickup_code"]["note"], "大件")

        self.client.post(f"/api/pickup-codes/{item1['id']}/status", headers=self.headers, json={"is_picked": True})
        cleared = self.client.post("/api/pickup-codes/clear-picked", headers=self.headers).json()
        self.assertEqual(cleared["deleted"], 1)

        rem = self.client.get("/api/pickup-codes", headers=self.headers).json()
        self.assertEqual(len(rem["items"]), 1)
        self.assertEqual(rem["items"][0]["id"], item2["id"])

        del_res = self.client.delete(f"/api/pickup-codes/{item2['id']}", headers=self.headers)
        self.assertEqual(del_res.status_code, 200)
        self.assertEqual(len(self.client.get("/api/pickup-codes", headers=self.headers).json()["items"]), 0)

    def test_v215_history_import_multi_screenshot_dedup_and_conflict_resolution(self):
        import datetime as dt
        from app.qq_bot import TZ_SHANGHAI

        # 1. 软件内先写入两条历史记录：
        #    - 一条完全一致（瑞幸咖啡 18.00）
        #    - 一条与新导入有冲突（金额时间相同 35.00，但软件里商户为「扫码消费」分类为「其他」，截图里为「海底捞」分类「餐饮」）
        t_luckin = int(dt.datetime(2026, 11, 20, 9, 15, tzinfo=TZ_SHANGHAI).timestamp() * 1000)
        t_hotpot = int(dt.datetime(2026, 11, 20, 18, 30, tzinfo=TZ_SHANGHAI).timestamp() * 1000)

        r_ex1 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "hist-ex-1",
                "occurred_at": t_luckin,
                "amount_cents": 1800,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "瑞幸咖啡",
                "category": "餐饮",
                "purpose": "咖啡/饮品",
            },
        )
        self.assertEqual(r_ex1.status_code, 200)

        r_ex2 = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "hist-ex-2",
                "occurred_at": t_hotpot,
                "amount_cents": 3500,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "扫码消费",
                "category": "其他",
                "purpose": "旧备注",
            },
        )
        self.assertEqual(r_ex2.status_code, 200)
        conflict_existing_id = r_ex2.json()["transaction"]["id"]

        # 2. 模拟 2 张有重叠区域的滚动截图 OCR 文本（两张图都包含「星巴克 42.00」，且含月度汇总噪音行）
        preview_res = self.client.post(
            "/api/import/preview-screenshots",
            headers=self.headers,
            json={
                "owner": "me",
                "use_llm": False,
                "screenshots": [
                    {
                        "image_index": 1,
                        "ocr_lines": [
                            "微信账单",
                            "2026年11月",
                            "支出¥999.00 收入¥0.00",
                            "海底捞",
                            "-35.00",
                            "2026-11-20 18:30",
                            "零钱",
                            "星巴克",
                            "-42.00",
                            "2026-11-20 14:20",
                        ],
                    },
                    {
                        "image_index": 2,
                        "ocr_lines": [
                            "微信账单",
                            "星巴克",
                            "-42.00",
                            "2026-11-20 14:20",
                            "瑞幸咖啡",
                            "-18.00",
                            "2026-11-20 09:15",
                            "全家便利店",
                            "-12.50",
                            "2026-11-19 20:05",
                        ],
                    },
                ],
            },
        )
        self.assertEqual(preview_res.status_code, 200)
        p = preview_res.json()
        self.assertEqual(p["raw_extracted_count"], 5)
        self.assertEqual(p["cross_screenshot_deduped"], 1)  # 两张图重叠的星巴克自动去重合并
        self.assertEqual(p["total_unique_count"], 4)
        self.assertEqual(p["new_count"], 2)       # 星巴克 + 全家便利店
        self.assertEqual(p["conflict_count"], 1)  # 海底捞 vs 扫码消费
        self.assertEqual(p["identical_count"], 1) # 瑞幸咖啡完全一致

        by_merchant = {it["imported"]["merchant"]: it for it in p["items"]}
        self.assertEqual(by_merchant["星巴克"]["imported"]["source_images"], [1, 2])
        self.assertEqual(by_merchant["海底捞"]["status"], "conflict")
        self.assertEqual(by_merchant["海底捞"]["existing"]["id"], conflict_existing_id)
        self.assertIn("merchant", by_merchant["海底捞"]["diff_fields"])
        self.assertIn("category", by_merchant["海底捞"]["diff_fields"])
        self.assertEqual(by_merchant["瑞幸咖啡"]["status"], "identical")

        # 3. 模拟用户决策：新记录导入、冲突项选择「用新导入覆盖」、完全一致项跳过
        decisions = []
        for it in p["items"]:
            imp = it["imported"]
            if it["status"] == "new":
                decisions.append({"action": "insert", **imp})
            elif it["status"] == "conflict":
                decisions.append({"action": "overwrite", "existing_id": it["existing"]["id"], **imp})
            else:
                decisions.append({"action": "skip", **imp})

        commit_res = self.client.post(
            "/api/import/commit",
            headers=self.headers,
            json={"owner": "me", "decisions": decisions},
        )
        self.assertEqual(commit_res.status_code, 200)
        c = commit_res.json()
        self.assertEqual(c["inserted"], 2)
        self.assertEqual(c["overwritten"], 1)
        self.assertEqual(c["skipped"], 1)

        # 4. 校验最终账本：共 4 笔（原 2 笔 + 新增 2 笔，冲突那笔已就地覆盖为「海底捞/餐饮」无重复）
        all_txs = self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"]
        self.assertEqual(len(all_txs), 4)
        overwritten_tx = next(t for t in all_txs if t["id"] == conflict_existing_id)
        self.assertEqual(overwritten_tx["merchant"], "海底捞")
        self.assertEqual(overwritten_tx["category"], "餐饮")

        # 5. 校验批次列表与一键无损撤回（删除新增 2 笔 + 覆盖的 1 笔精确还原回导入前原貌）
        batch_key = c["batch_key"]
        self.assertTrue(batch_key.startswith("impb_"))
        batches_res = self.client.get("/api/import/batches", headers=self.headers)
        self.assertEqual(batches_res.status_code, 200)
        bdata = batches_res.json()
        self.assertEqual(bdata["rollbackable_count"], 1)
        b0 = bdata["items"][0]
        self.assertEqual(b0["batch_key"], batch_key)
        self.assertEqual(b0["inserted_count"], 2)
        self.assertEqual(b0["overwritten_count"], 1)
        self.assertTrue(b0["can_rollback"])

        rb_res = self.client.post(f"/api/import/batches/{batch_key}/rollback", headers=self.headers)
        self.assertEqual(rb_res.status_code, 200)
        rb = rb_res.json()
        self.assertEqual(rb["deleted_inserted"], 2)
        self.assertEqual(rb["restored_overwritten"], 1)

        # 撤回后应完全恢复为导入前的 2 笔记录，且被覆盖的那笔恢复原商户、原分类与原备注
        after_rb_txs = self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"]
        self.assertEqual(len(after_rb_txs), 2)
        restored_tx = next(t for t in after_rb_txs if t["id"] == conflict_existing_id)
        self.assertEqual(restored_tx["merchant"], "扫码消费")
        self.assertEqual(restored_tx["category"], "其他")
        self.assertEqual(restored_tx["purpose"], "旧备注")

        # 重复撤回同一批次应安全拦截返回 400
        dup_rb = self.client.post(f"/api/import/batches/{batch_key}/rollback", headers=self.headers)
        self.assertEqual(dup_rb.status_code, 400)

    def test_v220_legacy_import_batch_discovery_and_rollback(self):
        """校验升级 v2.2.0 之前已手动导入（无 import_batches 记录）的旧版账单仍可被自动聚合识别并一键撤回。"""
        import sqlite3

        legacy_ts = 1764000000000
        db_path = os.path.join(self.tmpdir.name, "test.db")
        with sqlite3.connect(db_path) as conn:
            for idx, (m, amt) in enumerate([("示例便利店", 1500), ("示例奶茶", 2200)]):
                conn.execute(
                    """
                    INSERT INTO transactions (
                        user_id, client_event_id, occurred_at, amount_cents, direction,
                        channel, payment_method, card_last4, merchant, category,
                        purpose, purpose_source, device_name, raw_text, merged_sources,
                        owner, tx_kind, reimburse_status, reimburse_amount_cents,
                        reimburse_note, created_at, updated_at
                    ) VALUES (1, ?, ?, ?, 'expense', 'wechat', '零钱', '', ?, '餐饮', '', 'import',
                              '历史截图导入', '', '["import:wechat"]', 'me', 'normal', 'none', 0, '', ?, ?)
                    """,
                    (f"import-1-{legacy_ts}-{amt}-leg{idx}", legacy_ts, amt, m, legacy_ts + idx * 100, legacy_ts + idx * 100),
                )
            # 同时放一条正常自动记账，确认撤回旧版导入时绝不会误删正常账单
            conn.execute(
                """
                INSERT INTO transactions (
                    user_id, client_event_id, occurred_at, amount_cents, direction,
                    channel, payment_method, card_last4, merchant, category,
                    purpose, purpose_source, device_name, raw_text, merged_sources,
                    owner, tx_kind, reimburse_status, reimburse_amount_cents,
                    reimburse_note, created_at, updated_at
                ) VALUES (1, 'normal-tx-keep', ?, 3000, 'expense', 'wechat', '零钱', '', '正常消费', '餐饮',
                          '午饭', 'auto', 'Android', '', '["wechat"]', 'me', 'normal', 'none', 0, '', ?, ?)
                """,
                (legacy_ts, legacy_ts, legacy_ts),
            )

        res = self.client.get("/api/import/batches", headers=self.headers)
        self.assertEqual(res.status_code, 200)
        items = res.json()["items"]
        self.assertEqual(len(items), 1)
        leg = items[0]
        self.assertTrue(leg["is_legacy"])
        self.assertEqual(leg["inserted_count"], 2)
        self.assertTrue(leg["batch_key"].startswith("legacy_"))

        rb = self.client.post(f"/api/import/batches/{leg['batch_key']}/rollback", headers=self.headers)
        self.assertEqual(rb.status_code, 200)
        self.assertEqual(rb.json()["deleted_inserted"], 2)

        rem = self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"]
        self.assertEqual(len(rem), 1)
        self.assertEqual(rem[0]["merchant"], "正常消费")

    def test_v225_subscription_auto_match_and_manual_renew(self) -> None:
        import datetime as dt

        today = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).date()
        due_date = today + dt.timedelta(days=2)
        due_str = due_date.strftime("%Y-%m-%d")
        target_ym = due_date.strftime("%Y-%m")
        now_ms = int(time.time() * 1000)

        # 1. 创建「中兴网费」（手动续费 + 已加入预扣），验证品牌词根匹配（商户名为「中兴物联科技」而非完整「中兴网费」）
        r_zte = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "中兴网费",
                "amount_cents": 2990,
                "billing_cycle": "monthly",
                "expire_date": due_str,
                "renew_mode": "manual",
                "plan_renew": True,
                "category": "居家",
            },
        )
        self.assertEqual(r_zte.status_code, 200)
        zte_id = r_zte.json()["subscription"]["id"]

        # 无关商户同金额消费不应误触自动续费
        r_unrelated = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "unrelated-shop-2990",
                "occurred_at": now_ms - 3600_000,
                "amount_cents": 2990,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "街角便利店",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_unrelated.status_code, 200)
        self.assertIsNone(r_unrelated.json().get("subscription_updated"))

        # 同品牌词根账单入账 -> 自动识别续费、校准金额、顺延 1 个月并移出当月待扣
        r_zte_pay = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "zte-wifi-renew-001",
                "occurred_at": now_ms,
                "amount_cents": 2890,
                "direction": "expense",
                "channel": "alipay",
                "merchant": "深圳市中兴物联科技有限公司",
                "purpose": "随身WiFi流量充值",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_zte_pay.status_code, 200)
        sub_upd = r_zte_pay.json().get("subscription_updated")
        self.assertIsNotNone(sub_upd)
        self.assertEqual(sub_upd["subscription_id"], zte_id)
        self.assertEqual(sub_upd["new_amount_cents"], 2890)
        self.assertNotEqual(sub_upd["new_expire_date"], due_str)

        ov_after = self.client.get(f"/api/monthly-overview?ym={target_ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov_after["summary"]["upcoming_precharge_cents"], 0)

        # 2. 创建另一项订阅用于验证「候选账单推荐 + 手动我已续费关联已有账单（不重复记账）」
        r_sub2 = self.client.post(
            "/api/subscriptions",
            headers=self.headers,
            json={
                "name": "云端笔记会员",
                "amount_cents": 1800,
                "billing_cycle": "monthly",
                "expire_date": due_str,
                "renew_mode": "manual",
                "plan_renew": True,
                "category": "数码",
            },
        )
        self.assertEqual(r_sub2.status_code, 200)
        sub2_id = r_sub2.json()["subscription"]["id"]

        # 模拟一笔此前已存在、商户名不标准但金额完全吻合的支出账单
        r_pre_tx = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "manual-cloud-note-1800",
                "occurred_at": now_ms - 1800_000,
                "amount_cents": 1800,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "第三方代充小店",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_pre_tx.status_code, 200)
        pre_tx_id = r_pre_tx.json()["transaction"]["id"]
        self.assertIsNone(r_pre_tx.json().get("subscription_updated"))

        # 候选账单接口应能召回该笔同金额临期账单
        r_cand = self.client.get(f"/api/subscriptions/{sub2_id}/candidate-bills", headers=self.headers)
        self.assertEqual(r_cand.status_code, 200)
        cands = r_cand.json()["candidates"]
        self.assertTrue(any(c["id"] == pre_tx_id for c in cands))

        tx_count_before = len(self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"])

        # 用户点击「我已续费」并关联该笔账单 -> 顺延到期日、移出待扣、且不重复新增交易
        r_renew_link = self.client.post(
            f"/api/subscriptions/{sub2_id}/renew",
            headers=self.headers,
            json={"matched_tx_id": pre_tx_id, "record_expense": True},
        )
        self.assertEqual(r_renew_link.status_code, 200)
        body_link = r_renew_link.json()
        self.assertEqual(body_link["matched_tx_id"], pre_tx_id)
        self.assertIsNone(body_link["created_transaction_id"])
        self.assertFalse(body_link["subscription"]["plan_renew"])
        self.assertNotEqual(body_link["subscription"]["expire_date"], due_str)

        tx_count_after_link = len(self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"])
        self.assertEqual(tx_count_after_link, tx_count_before)

        # 3. 验证「手动我已续费 + 勾选同时记一笔支出」会补记 1 笔消费并再次顺延周期
        r_renew_add = self.client.post(
            f"/api/subscriptions/{sub2_id}/renew",
            headers=self.headers,
            json={"amount_cents": 1900, "record_expense": True, "note": "现金代付续费"},
        )
        self.assertEqual(r_renew_add.status_code, 200)
        self.assertIsNotNone(r_renew_add.json()["created_transaction_id"])
        self.assertEqual(r_renew_add.json()["subscription"]["amount_cents"], 1900)
        tx_count_after_add = len(self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"])
        self.assertEqual(tx_count_after_add, tx_count_before + 1)

    def test_v226_phone_daily_deduction_and_promo_recharge_match(self) -> None:
        import calendar
        import datetime as dt
        from app.phone_plans import (
            _daily_fee_on_date,
            infer_phone_recharge_face_cents,
            sync_phone_plan_deductions,
        )

        # 1. 优惠实付 -> 整数到账面额推断验证
        self.assertEqual(infer_phone_recharge_face_cents(4989, 5000), 5000)
        self.assertEqual(infer_phone_recharge_face_cents(4950, 5000), 5000)
        self.assertEqual(infer_phone_recharge_face_cents(9920, 10000), 10000)
        self.assertEqual(infer_phone_recharge_face_cents(2970, 3000), 3000)
        self.assertEqual(infer_phone_recharge_face_cents(1985, 2000), 2000)
        self.assertEqual(infer_phone_recharge_face_cents(5000, 5000), 5000)

        # 2. 按天均摊月租整月加总零误差校验（31 天 & 28 天）
        for year, month in ((2026, 12), (2026, 2), (2026, 11)):
            dim = calendar.monthrange(year, month)[1]
            total_deducted = sum(_daily_fee_on_date(2900, dt.date(year, month, d)) for d in range(1, dim + 1))
            self.assertEqual(total_deducted, 2900)

        # 3. 创建两张卡：中国电信（按天均摊扣费）+ 中国移动（按月扣费）
        r_ct = self.client.post(
            "/api/phone-plans",
            headers=self.headers,
            json={
                "name": "电信主卡",
                "carrier": "中国电信",
                "phone_tail": "6688",
                "monthly_fee_cents": 2900,
                "recharge_amount_cents": 5000,
                "balance_cents": 2000,
                "billing_day": 1,
                "deduct_mode": "daily",
                "low_balance_threshold_cents": 500,
                "remind_days_before": 5,
            },
        )
        self.assertEqual(r_ct.status_code, 200)
        ct_plan = r_ct.json()["phone_plan"]
        self.assertEqual(ct_plan["deduct_mode"], "daily")
        self.assertGreater(ct_plan["daily_fee_cents"], 0)
        self.assertGreater(ct_plan["days_covered"], 10)
        self.assertFalse(ct_plan["is_low_balance"])

        r_cm = self.client.post(
            "/api/phone-plans",
            headers=self.headers,
            json={
                "name": "移动保号卡",
                "carrier": "中国移动",
                "phone_tail": "1122",
                "monthly_fee_cents": 800,
                "recharge_amount_cents": 3000,
                "balance_cents": 3000,
                "billing_day": 1,
                "deduct_mode": "monthly",
            },
        )
        self.assertEqual(r_cm.status_code, 200)
        cm_plan = r_cm.json()["phone_plan"]

        # 4. 模拟按天扣费推进 10 天，核对幂等且余额减少恰好 10 天均摊额
        db = self.app.state.db
        base_dt = dt.date(2026, 12, 1)
        with db.connection() as conn:
            conn.execute(
                "UPDATE phone_plans SET balance_cents = 2900, last_deducted_date = ? WHERE id = ?",
                (base_dt.strftime("%Y-%m-%d"), ct_plan["id"]),
            )
        ten_days_later = dt.date(2026, 12, 11)
        expected_10d = sum(_daily_fee_on_date(2900, dt.date(2026, 12, d)) for d in range(2, 12))
        d1 = sync_phone_plan_deductions(db, user_id=1, today=ten_days_later)
        self.assertEqual(d1, 10)
        self.assertEqual(db.find_phone_plan(ct_plan["id"], user_id=1)["balance_cents"], 2900 - expected_10d)
        self.assertEqual(sync_phone_plan_deductions(db, user_id=1, today=ten_days_later), 0)

        # 5. 优惠实付 ¥49.89 电信话费账单入账 -> 自动匹配电信卡按整数面额 +¥50.00，不误伤移动卡，跨端合并也不重复入账
        ct_bal_before = db.find_phone_plan(ct_plan["id"], user_id=1)["balance_cents"]
        cm_bal_before = db.find_phone_plan(cm_plan["id"], user_id=1)["balance_cents"]
        now_ms = int(time.time() * 1000)
        r_pay = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "ct-topup-4989-alipay",
                "occurred_at": now_ms,
                "amount_cents": 4989,
                "direction": "expense",
                "channel": "alipay",
                "merchant": "中国电信话费充值",
                "purpose": "手机充值 6688",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_pay.status_code, 200)
        pp_upd = r_pay.json().get("phone_plan_updated")
        self.assertIsNotNone(pp_upd)
        self.assertEqual(pp_upd["phone_plan_id"], ct_plan["id"])
        self.assertEqual(pp_upd["paid_cents"], 4989)
        self.assertEqual(pp_upd["credited_cents"], 5000)
        self.assertEqual(db.find_phone_plan(ct_plan["id"], user_id=1)["balance_cents"], ct_bal_before + 5000)
        self.assertEqual(db.find_phone_plan(cm_plan["id"], user_id=1)["balance_cents"], cm_bal_before)

        # 跨端短信几秒后合并进同一笔交易 -> 严禁二次入账
        r_merge = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "ct-topup-4989-sms",
                "occurred_at": now_ms + 4000,
                "amount_cents": 4989,
                "direction": "expense",
                "channel": "cmb_sms",
                "merchant": "财付通-话费充值",
                "device_name": "PhoneB",
            },
        )
        self.assertEqual(r_merge.status_code, 200)
        self.assertIsNone(r_merge.json().get("phone_plan_updated"))
        self.assertEqual(db.find_phone_plan(ct_plan["id"], user_id=1)["balance_cents"], ct_bal_before + 5000)

        # 6. 验证「候选话费账单 + 手动关联账单按整数面额充值（不重复记账）」
        # 场景：多张电话卡共存时，收到一笔未标运营商且非固定档位的优惠话费账单（实付 ¥99.20 -> 推算面额 ¥100），
        # 系统谨慎不盲猜自动入账，而是将其排在候选账单中供用户一键关联！
        r_cm_bill = self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "cm-topup-9920-manual-link",
                "occurred_at": now_ms - 86400_000,
                "amount_cents": 9920,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "手机话费充值",
                "device_name": "PhoneA",
            },
        )
        self.assertEqual(r_cm_bill.status_code, 200)
        self.assertIsNone(r_cm_bill.json().get("phone_plan_updated"))
        cm_tx_id = r_cm_bill.json()["transaction"]["id"]

        r_cands = self.client.get(f"/api/phone-plans/{cm_plan['id']}/candidate-bills", headers=self.headers)
        self.assertEqual(r_cands.status_code, 200)
        matched_cands = [c for c in r_cands.json()["candidates"] if c["id"] == cm_tx_id]
        self.assertEqual(len(matched_cands), 1)
        self.assertEqual(matched_cands[0]["paid_amount_cents"], 9920)
        self.assertEqual(matched_cands[0]["inferred_face_cents"], 10000)

        # 手动关联该笔账单 -> 按整数面额 ¥100.00 (10000 分) 入账，且不新增重复消费交易
        tx_cnt_before = len(self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"])
        bal_before_link = db.find_phone_plan(cm_plan["id"], user_id=1)["balance_cents"]
        r_link = self.client.post(
            f"/api/phone-plans/{cm_plan['id']}/recharge",
            headers=self.headers,
            json={"matched_tx_id": cm_tx_id, "record_expense": True},
        )
        self.assertEqual(r_link.status_code, 200)
        self.assertEqual(r_link.json()["recharged_cents"], 10000)
        self.assertIsNone(r_link.json()["created_transaction_id"])
        self.assertEqual(db.find_phone_plan(cm_plan["id"], user_id=1)["balance_cents"], bal_before_link + 10000)
        tx_cnt_after = len(self.client.get("/api/transactions?limit=50", headers=self.headers).json()["items"])
        self.assertEqual(tx_cnt_after, tx_cnt_before)

    def test_v227_personal_balance_calibration_and_auto_tracking(self) -> None:
        import datetime as dt

        ym = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).strftime("%Y-%m")
        now_ms = int(time.time() * 1000)

        # 1. 未手动校准前，默认自动从所有个人收支核算余额（收入 - 净支出）
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-init-inc",
                "occurred_at": now_ms - 60_000,
                "amount_cents": 200000,
                "direction": "income",
                "channel": "manual",
                "merchant": "生活费",
                "device_name": "PhoneA",
            },
        )
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-init-exp",
                "occurred_at": now_ms - 30_000,
                "amount_cents": 4500,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "日常消费",
                "device_name": "PhoneA",
            },
        )
        ov0 = self.client.get(f"/api/monthly-overview?ym={ym}&owner=me", headers=self.headers).json()
        self.assertFalse(ov0["summary"]["my_balance_calibrated"])
        self.assertEqual(ov0["summary"]["my_balance_cents"], 200000 - 4500)

        # 2. 手动校准当前我的余额为 ¥5,000.00
        r_set = self.client.put(
            "/api/settings",
            headers=self.headers,
            json={"my_balance_cents": 500000},
        )
        self.assertEqual(r_set.status_code, 200)
        ov1 = self.client.get(f"/api/monthly-overview?ym={ym}&owner=me", headers=self.headers).json()
        self.assertTrue(ov1["summary"]["my_balance_calibrated"])
        self.assertEqual(ov1["summary"]["my_balance_cents"], 500000)
        base_at = ov1["summary"]["my_balance_base_at"]
        self.assertGreater(base_at, 0)

        # 3. 校准之前发生的旧支出不影响校准后余额；校准之后的支出自动扣减、收入自动累加；代管账单不影响个人余额
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-old-exp",
                "occurred_at": base_at - 10_000,
                "amount_cents": 9900,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "校准前旧账单",
                "device_name": "PhoneA",
            },
        )
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-new-exp",
                "occurred_at": base_at + 5_000,
                "amount_cents": 3550,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "午餐消费",
                "device_name": "PhoneA",
            },
        )
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-new-inc",
                "occurred_at": base_at + 10_000,
                "amount_cents": 10000,
                "direction": "income",
                "channel": "manual",
                "merchant": "生活费转入",
                "device_name": "PhoneA",
            },
        )
        self.client.post(
            "/api/transactions",
            headers=self.headers,
            json={
                "client_event_id": "bal-custody-exp",
                "occurred_at": base_at + 12_000,
                "amount_cents": 8800,
                "direction": "expense",
                "channel": "wechat",
                "merchant": "亲属卡消费",
                "owner": "custody",
                "device_name": "PhoneA",
            },
        )

        ov2 = self.client.get(f"/api/monthly-overview?ym={ym}&owner=me", headers=self.headers).json()
        self.assertEqual(ov2["summary"]["my_balance_cents"], 500000 - 3550 + 10000)

        # 4. 恢复纯账单自动核算后，重新按全量个人收支汇总
        r_reset = self.client.put(
            "/api/settings",
            headers=self.headers,
            json={"my_balance_reset": True},
        )
        self.assertEqual(r_reset.status_code, 200)
        ov3 = self.client.get(f"/api/monthly-overview?ym={ym}&owner=me", headers=self.headers).json()
        self.assertFalse(ov3["summary"]["my_balance_calibrated"])
        self.assertEqual(ov3["summary"]["my_balance_cents"], 200000 - 4500 - 9900 - 3550 + 10000)

    def test_v2210_smart_screenshot_adaptive_parse(self):
        # 1. 快递取件码短信截图 -> 自动识别为 pickup_sms 并提取多码
        r_pick = self.client.post(
            "/api/vision/smart-parse",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "106900008888",
                    "【菜鸟驿站】您的包裹已到达东门菜鸟驿站，凭取件码12-3-4567、12-3-4568到店领取。",
                ]
            },
        )
        self.assertEqual(r_pick.status_code, 200)
        res_pick = r_pick.json()["result"]
        self.assertEqual(res_pick["scene"], "pickup_sms")
        codes = [x["code"] for x in res_pick["pickup_codes"]]
        self.assertIn("12-3-4567", codes)
        self.assertIn("12-3-4568", codes)

        # 2. 银行动账短信截图 -> 自动识别为 single_tx，严格排除账户余额
        r_sms = self.client.post(
            "/api/vision/smart-parse",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "95555",
                    "【招商银行】您尾号1234储蓄卡12月02日12:18在【支付宝-瑞幸咖啡】快捷支付扣款人民币19.90元，可用余额3520.10元。",
                ]
            },
        )
        self.assertEqual(r_sms.status_code, 200)
        res_sms = r_sms.json()["result"]
        self.assertEqual(res_sms["scene"], "single_tx")
        self.assertEqual(res_sms["transaction"]["amount_cents"], 1990)
        self.assertEqual(res_sms["transaction"]["direction"], "expense")
        self.assertIn("瑞幸", res_sms["transaction"]["merchant"])
        self.assertIn("1234", res_sms["transaction"]["payment_method"])

        # 3. 第三方账本/微信账单多笔明细截图 -> 自动识别为 ledger_bills
        r_ledger = self.client.post(
            "/api/vision/smart-parse",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "微信账单",
                    "2026年12月 全部交易类型",
                    "支出 ¥128.50 收入 ¥0.00",
                    "星巴克咖啡 -32.00",
                    "12月2日 09:15",
                    "美团外卖 -28.50",
                    "12月1日 18:30",
                    "地铁出行 -6.00",
                    "12月1日 08:20",
                ]
            },
        )
        self.assertEqual(r_ledger.status_code, 200)
        res_ledger = r_ledger.json()["result"]
        self.assertEqual(res_ledger["scene"], "ledger_bills")
        self.assertGreaterEqual(res_ledger["bill_hint_count"], 3)

        # 4. 会员中心到期截图 -> 自动识别为 subscription 并估价
        r_sub = self.client.post(
            "/api/vision/smart-parse",
            headers=self.headers,
            json={
                "ocr_lines": [
                    "88VIP会员中心",
                    "88VIP生活卡",
                    "2027-03-06到期",
                ]
            },
        )
        self.assertEqual(r_sub.status_code, 200)
        res_sub = r_sub.json()["result"]
        self.assertEqual(res_sub["scene"], "subscription")
        self.assertEqual(res_sub["subscription"]["name"], "淘宝88VIP")
        self.assertEqual(res_sub["subscription"]["expire_date"], "2027-03-06")
        self.assertEqual(res_sub["subscription"]["amount_cents"], 8800)

        # 5. 自定义大模型地址 SSRF 拦截校验（同时覆盖 smart-parse 与 preview-screenshots）
        r_ssrf = self.client.post(
            "/api/vision/smart-parse",
            headers=self.headers,
            json={
                "ocr_lines": ["测试"],
                "client_llm_base_url": "http://127.0.0.1:8000/v1",
            },
        )
        self.assertEqual(r_ssrf.status_code, 400)
        r_ssrf2 = self.client.post(
            "/api/import/preview-screenshots",
            headers=self.headers,
            json={
                "screenshots": [{"image_index": 1, "ocr_lines": ["星巴克 -32.00"]}],
                "use_llm": True,
                "client_llm_base_url": "https://169.254.169.254/latest",
            },
        )
        self.assertEqual(r_ssrf2.status_code, 400)


if __name__ == "__main__":
    unittest.main()
