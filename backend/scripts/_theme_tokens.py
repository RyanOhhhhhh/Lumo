"""把组件里的硬编码颜色换成 CSS 变量，好让「设置 → 外观」的多套主题真正生效。

用法：python scripts/_theme_tokens.py            # 只看会改多少处
      python scripts/_theme_tokens.py --apply    # 真改
"""

from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "frontend" / "src"

# 顺序有讲究：带属性的先换（区分「白底」和「白字」），最后再扫剩下的墨色
RULES = [
    ("background: #fff;", "background: var(--surface);"),
    ("background: #fffdfa;", "background: var(--surface);"),
    ("background: #fdfbf8;", "background: var(--paper);"),
    ("background: #f7f1e7;", "background: var(--soft);"),
    ("background: #f3ece3;", "background: var(--soft);"),
    ("background: #f6efe7;", "background: var(--soft);"),
    ("color: #fff7ee;", "color: var(--on-accent);"),
    ("color: #fdfbf8;", "color: var(--on-accent);"),
    ("color: #6f6053;", "color: var(--muted);"),
    ("color: #6b5642;", "color: var(--muted);"),
    ("color: #8d7c68;", "color: var(--faint);"),
    ("color: #a2948a;", "color: var(--faint);"),
    ("#eadfd2", "var(--line)"),
    ("#e8ddce", "var(--line)"),
    ("#f1e7db", "var(--line)"),
    ("#e6ded4", "var(--line)"),
    ("#3d2c1e", "var(--ink)"),
    # 第二批：暗夜主题下会显得突兀的浅底与灰字，也归一化
    ("#fffdfb", "var(--surface)"),
    ("#fffaf3", "var(--surface)"),
    ("#f3ece4", "var(--soft)"),
    ("#f6f1ea", "var(--soft)"),
    ("#f0e8de", "var(--soft)"),
    ("#fdf0ec", "var(--soft)"),
    ("#efe4d6", "var(--soft)"),
    ("#efe6db", "var(--soft)"),
    ("#6b5540", "var(--muted)"),
    ("#7a6a5c", "var(--muted)"),
    ("#a89a8c", "var(--faint)"),
    ("#b0a294", "var(--faint)"),
    ("#b3a294", "var(--faint)"),
    ("#9a8878", "var(--faint)"),
    ("#c9a98a", "var(--accent)"),
    ("#fff7ee", "var(--on-accent)"),
    # 第三批：时间轴导轨与日期圆点上的暖褐色阶（暗夜主题下会发灰，统一到语义色）
    ("#d8c9b8", "var(--line)"),
    ("#e7d9c7", "var(--line)"),
    ("#e8ddcf", "var(--line)"),
    ("#d9c9b6", "var(--line)"),
    ("#f4ece2", "var(--soft)"),
    ("#8d7358", "var(--muted)"),
    ("#5c4532", "var(--muted)"),
    ("#b9a893", "var(--faint)"),
    ("#c0b0a1", "var(--faint)"),
    ("#8d7a68", "var(--faint)"),
    ("#dccbb7", "var(--faint)"),
    ("#c9ae90", "var(--faint)"),
    ("#b2946f", "var(--faint)"),
    ("#a3805a", "var(--faint)"),
    ("#8d6f52", "var(--faint)"),
]


def main() -> None:
    apply = "--apply" in sys.argv
    total = 0
    for path in sorted(ROOT.rglob("*.vue")):
        text = path.read_text(encoding="utf-8")
        fresh = text
        count = 0
        for old, new in RULES:
            count += fresh.count(old)
            fresh = fresh.replace(old, new)
        if fresh != text:
            total += count
            print(f"{path.relative_to(ROOT)}: {count} 处")
            if apply:
                path.write_text(fresh, encoding="utf-8")
    print(f"合计 {total} 处" + ("" if apply else "（预览，加 --apply 才写入）"))


if __name__ == "__main__":
    main()
