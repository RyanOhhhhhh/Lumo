"""读用户偏好。

偏好存在 `users.prefs_json`（一段 JSON），读取时永远从「默认值 + 存下来的差异」合成：
老数据、已经删掉的项、存坏的值都不会让设置页或报告生成炸掉。
放在 services 里是因为报告生成也要读偏好（语气、篇幅、要不要带照片），
让 api 层和 service 层共用一份解析逻辑，避免两边规则不一致。
"""

from __future__ import annotations

import json

from ..models import User
from ..schemas import UserPrefs


def prefs_of(user: User) -> UserPrefs:
    raw = user.prefs_json
    if not raw:
        return UserPrefs()
    try:
        data = json.loads(raw)
    except ValueError:
        return UserPrefs()
    if not isinstance(data, dict):
        return UserPrefs()

    # 老库里的值现在可能已经不合法（例如删掉的 timeline_default_open="all"），
    # 逐项剔除而不是整段丢掉 —— 否则其它设置会被一起重置成默认值。
    for key, value in list(data.items()):
        if key not in UserPrefs.model_fields:
            continue
        try:
            UserPrefs.model_validate({key: value})
        except ValueError:
            data.pop(key, None)

    try:
        return UserPrefs.model_validate(data)
    except (ValueError, TypeError):
        return UserPrefs()
