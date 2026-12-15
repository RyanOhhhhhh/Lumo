"""单进程滑动窗口。先预占名额，避免多个并发请求同时通过。"""

from collections import OrderedDict, deque
from hashlib import sha256
from math import ceil
from threading import Lock
from time import monotonic

from fastapi import HTTPException, Request


class Window:
    def __init__(self, limit: int, seconds: int, capacity: int = 4096):
        self.limit = limit
        self.seconds = seconds
        self.capacity = capacity
        self.lock = Lock()
        self.events: OrderedDict[bytes, deque[float]] = OrderedDict()

    def reserve(self, label: str) -> bytes:
        key = sha256(label.encode()).digest()
        with self.lock:
            now = monotonic()
            events = self.events.setdefault(key, deque())
            self.events.move_to_end(key)
            if len(self.events) > self.capacity:
                self.events.popitem(last=False)
            while events and events[0] <= now - self.seconds:
                events.popleft()
            if len(events) >= self.limit:
                wait = max(1, ceil(events[0] + self.seconds - now))
                raise HTTPException(
                    429, f"操作太频繁，请在 {wait} 秒后再试",
                    headers={"Retry-After": str(wait)},
                )
            events.append(now)
        return key

    def clear(self, key: bytes) -> None:
        with self.lock:
            self.events.pop(key, None)


def source(request: Request) -> str:
    # 由 ASGI 服务器解析代理链。应用层不再自行接受客户端提供的转发头。
    return request.client.host if request.client else "unknown"


login_sources = Window(30, 60)
login_accounts = Window(6, 60)
registrations = Window(6, 600)
