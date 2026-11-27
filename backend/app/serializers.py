"""ORM -> 出参。图片地址每次现签，带过期时间。"""

from __future__ import annotations

from .models import Entry, Media, User
from .schemas import AppliedLocation, EntryOut, GalleryItem, MediaOut, UserOut
from .services import avatars
from .services.storage import signed_url


def user_to_out(user: User) -> UserOut:
    """头像地址每次现签，换头像后 URL 里的 v 会变。"""
    return UserOut(
        id=user.id,
        username=user.username,
        email=user.email,
        nickname=user.nickname,
        role=user.role,
        is_active=user.is_active,
        created_at=user.created_at,
        avatar_url=avatars.url_for(user),
    )


def media_to_out(
    media: Media, applied_location: AppliedLocation | None = None
) -> MediaOut:
    return MediaOut(
        id=media.id,
        width=media.width,
        height=media.height,
        mime=media.mime,
        sort=media.sort,
        captured_at=media.captured_at,
        thumb_url=signed_url(media.id, "thumb"),
        display_url=signed_url(media.id, "display"),
        original_url=signed_url(media.id, "original"),
        applied_location=applied_location,
    )


def entry_status(entry: Entry) -> str:
    if entry.deleted_at is not None:
        return "deleted"
    if entry.hidden_at is not None:
        return "hidden"
    return "normal"


def gallery_item_to_out(media: Media, entry: Entry, excerpt_chars: int = 80) -> GalleryItem:
    """图库列表项：图片 + 所属记录的时间/地名/一小段文字。"""
    text = (entry.content or "").strip().replace("\n", " ")
    excerpt = text[:excerpt_chars] + "…" if len(text) > excerpt_chars else text
    return GalleryItem(
        id=media.id,
        width=media.width,
        height=media.height,
        mime=media.mime,
        sort=media.sort,
        captured_at=media.captured_at,
        thumb_url=signed_url(media.id, "thumb"),
        display_url=signed_url(media.id, "display"),
        original_url=signed_url(media.id, "original"),
        applied_location=None,
        entry_id=entry.id,
        entry_happened_at=entry.happened_at,
        entry_tz_offset=entry.happened_tz_offset,
        place_name=entry.place_name,
        entry_excerpt=excerpt,
    )


def entry_to_out(entry: Entry) -> EntryOut:
    return EntryOut(
        id=entry.id,
        content=entry.content,
        happened_at=entry.happened_at,
        happened_tz_offset=entry.happened_tz_offset,
        lat=entry.lat,
        lng=entry.lng,
        coord_system=entry.coord_system,
        place_name=entry.place_name,
        mood=entry.mood,
        created_at=entry.created_at,
        edit_count=entry.edit_count or 0,
        last_edited_at=entry.last_edited_at,
        status=entry_status(entry),
        media=[media_to_out(m) for m in entry.media],
    )
