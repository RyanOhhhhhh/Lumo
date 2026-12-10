"""从 original 重新生成 display / thumb（NAS 恢复、或磁盘上派生图丢了时用）。

为什么需要：NAS 上只备份了 original（display/thumb 可以再算出来，省空间），
但库里的 media 行记着三份文件的 key。恢复时把 original 放回 ``media/<key>``，
再用这个脚本把 display / thumb 写到库里原本记录的 key 上，图片链接就全部对得上，
前端、签名 URL、时间轴缩略图都不用改。

用法（在 backend 目录下，或容器里）：
    python -m scripts.rebuild_derivatives            # 只补缺失的
    python -m scripts.rebuild_derivatives --force    # 全部重算
    python -m scripts.rebuild_derivatives --check    # 只体检，不写文件

缺 original 的记录会列出来并跳过（NAS 上没有的图无法凭空恢复）。
"""

from __future__ import annotations

import sys
from pathlib import Path

from sqlalchemy import select

from app.config import get_settings
from app.db import SessionLocal, init_db
from app.models import Media
from app.services import images, storage


def main(force: bool, check: bool) -> None:
    init_db()
    root = get_settings().media_root.resolve()
    print(f"媒体根目录：{root}")

    missing_original: list[int] = []
    rebuilt = 0
    already = 0
    failed: list[tuple[int, str]] = []

    with SessionLocal() as db:
        rows = db.scalars(select(Media).order_by(Media.id)).all()
        print(f"库里 media 行：{len(rows)} 条")
        for m in rows:
            original = root / m.original_key
            if not original.exists():
                missing_original.append(m.id)
                continue
            display_ok = (root / m.display_key).exists()
            thumb_ok = (root / m.thumb_key).exists()
            if display_ok and thumb_ok and not force:
                already += 1
                continue
            if check:
                continue
            try:
                rendered = images.render(original.read_bytes())
                for key, data in (
                    (m.display_key, rendered.display),
                    (m.thumb_key, rendered.thumb),
                ):
                    storage.path_for(key).write_bytes(data)
                rebuilt += 1
            except Exception as exc:  # noqa: BLE001 —— 一张坏图不该中断整个恢复
                failed.append((m.id, f"{type(exc).__name__}: {exc}"))

    print(f"已补派生图：{rebuilt} 条，本来就齐：{already} 条")
    if missing_original:
        print(f"缺 original（无法恢复，共 {len(missing_original)} 条）：{missing_original[:20]}")
    if failed:
        print(f"渲染失败（共 {len(failed)} 条）：")
        for media_id, reason in failed[:20]:
            print(f"  #{media_id} {reason}")
    if check:
        print("（--check：没有写任何文件）")
    return 1 if (missing_original or failed) else 0


if __name__ == "__main__":
    args = set(sys.argv[1:])
    if args and not args <= {"--force", "--check"}:
        print(__doc__)
        raise SystemExit(2)
    raise SystemExit(main("--force" in args, "--check" in args))
