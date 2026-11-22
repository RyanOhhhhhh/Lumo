"""花销统计：把每次调用的 token 用量换算成钱，并读账户真实余额。

为什么是「换算 + 余额」两套数：

- DeepSeek 的响应里**没有金额字段**（`usage` 只有各类 token 数），所以单次调用的
  真实扣费拿不到；能拿到的最硬的数是**账户余额**，但它只有 2 位小数。
- 因此：每份报告存一个按官方价目表精算的 `cost_cny`（区分缓存命中/未命中、输出 token），
  同时在生成前后各读一次余额（`balance_before` / `balance_after`），差值是「实测扣费」，
  只有在差额 ≥ 0.01 元时才可信——小额调用的差额会显示成 0。

价目表按官网填（元 / 百万 token），改 `.env` 即可，不用改代码。
"""

from __future__ import annotations

from decimal import Decimal

import httpx

from ..config import get_settings

MILLION = Decimal(1_000_000)


def _usage_split(usage: dict) -> tuple[int, int, int]:
    """拆成（缓存未命中输入, 缓存命中输入, 输出）三段 token 数。"""
    prompt = int(usage.get("prompt_tokens") or 0)
    hit = int(usage.get("prompt_cache_hit_tokens") or 0)
    miss = int(usage.get("prompt_cache_miss_tokens") or 0)
    if not hit and not miss:
        # 老接口 / 非缓存场景：全算未命中
        miss = prompt
    completion = int(usage.get("completion_tokens") or 0)
    return miss, hit, completion


def cost_of(usage: dict | None) -> float | None:
    """按价目表算这次调用花了多少钱（元）。没用量就返回 None。"""
    if not usage:
        return None
    settings = get_settings()
    miss, hit, output = _usage_split(usage)
    amount = (
        Decimal(miss) * Decimal(str(settings.price_input_miss))
        + Decimal(hit) * Decimal(str(settings.price_input_hit))
        + Decimal(output) * Decimal(str(settings.price_output))
    ) / MILLION
    return float(round(amount, 6))


def fetch_balance() -> tuple[float, str] | None:
    """读账户余额（元）。没配 key、网络不通、返回格式不对都返回 None，不影响生成。"""
    settings = get_settings()
    if not settings.deepseek_api_key:
        return None
    url = settings.deepseek_base_url.rstrip("/").removesuffix("/v1") + "/user/balance"
    try:
        with httpx.Client(timeout=5.0, trust_env=False) as client:
            resp = client.get(url, headers={"Authorization": f"Bearer {settings.deepseek_api_key}"})
        if resp.status_code != 200:
            return None
        data = resp.json()
    except (httpx.HTTPError, ValueError):
        return None
    for item in data.get("balance_infos") or []:
        try:
            return float(item.get("total_balance")), str(item.get("currency") or "CNY")
        except (TypeError, ValueError):
            continue
    return None
