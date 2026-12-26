"""Exercise backup failure reporting without reading live configuration."""
from contextlib import ExitStack
import json
from pathlib import Path
import sys
import tempfile
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import cloud_delta as delta
from cloud_health import record


with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
    root = Path(tmp)
    stack.enter_context(patch.multiple(delta, ROOT=root, CONFIG=root))
    stack.enter_context(patch.dict(sys.modules, {"fcntl":Mock(LOCK_EX=2,LOCK_NB=4)}))
    stack.enter_context(patch("cloud_health.record",side_effect=lambda *a,**kw: record(*a,directory=root,**kw)))
    data = dict(objects={},packs={},history=[dict(bytes=10)])
    build = stack.enter_context(patch("cloud_whole.build",return_value=data))
    sync = stack.enter_context(patch("cloud_whole.sync"))
    report = root/"cloud.json"
    record(True,data,root)
    previous = json.loads(report.read_bytes())

    def failure(stage):
        try:
            delta.run()
        except delta.ReportedFailure:
            pass
        else:
            raise AssertionError("unexpected success")
        result = json.loads(report.read_bytes())
        assert result["failed"] and result["stage"]==stage
        assert result["success"]==previous["success"] and result["size"]==10
        assert "private-detail" not in report.read_text()

    failure("recipient")
    pub = root/"recipient.txt"
    pub.write_text("fixture")
    (root/"recipient.sha256").write_text(delta.sha(pub))
    failure("authorization")
    build.assert_not_called()
    delta.run(prepare=True)
    sync.assert_not_called()
    assert json.loads(report.read_bytes())["failed"]
    stack.enter_context(patch("cloud_baidu.credentials",return_value={}))
    build.side_effect = ValueError("private-detail")
    failure("archive")
    build.side_effect = None
    sync.side_effect = RuntimeError("private-detail")
    failure("sync")
    sync.side_effect = None
    delta.run()
    result = json.loads(report.read_bytes())
    assert not result["failed"] and "stage" not in result
    print("PASS failure stages, prepare, privacy, retry")
