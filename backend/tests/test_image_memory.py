from concurrent.futures import ThreadPoolExecutor
from threading import Event

from app.services import avatars, images


def test_image_jobs_share_one_slot(monkeypatch, sample_jpeg):
    entered = Event()
    release = Event()
    original = images.Image.open

    def wait_for_slot(*args, **kwargs):
        if not entered.is_set():
            entered.set()
            assert release.wait(5)
        return original(*args, **kwargs)

    monkeypatch.setattr(images.Image, "open", wait_for_slot)
    with ThreadPoolExecutor(max_workers=2) as pool:
        first = pool.submit(images.render, sample_jpeg)
        assert entered.wait(5)
        second = pool.submit(avatars.process, sample_jpeg)
        try:
            assert not second.done()
        finally:
            release.set()
        assert first.result().width == 1200
        assert second.result().startswith(b"\xff\xd8")


def test_rotated_photo_keeps_exif_time():
    from io import BytesIO
    from PIL import Image

    buf = BytesIO()
    exif = Image.Exif()
    exif[274] = 6
    exif[36867] = "2024:05:01 18:30:00"
    Image.new("RGB", (128, 80)).save(buf, format="JPEG", exif=exif)
    result = images.render(buf.getvalue())
    assert (result.width, result.height) == (80, 128)
    assert result.captured_at is not None
