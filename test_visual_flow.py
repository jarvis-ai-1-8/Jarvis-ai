import unittest
from unittest.mock import patch, Mock
from pathlib import Path
import antigem_live_listener as bridge

class FlowTest(unittest.TestCase):
    def test_private_output_only(self):
        from PIL import Image
        def renderer(command, cwd, **kw):
            self.assertIn("jarvis-ai_generate", command[-1])
            self.assertIn("photosynthesis", command[-1])
            Image.new("RGB", (64, 32), "green").save(Path(cwd) / "illustration.png")
            return Mock(returncode=0, stdout="Plants use light to make sugars.")
        with patch.object(bridge.subprocess, "run", side_effect=renderer):
            reply = bridge.flow_illustration("en|photosynthesis")
            self.assertTrue(reply.startswith("data:image/jpeg;base64,/9j/"))
            self.assertTrue(reply.endswith("Plants use light to make sugars."))

    def test_no_render_no_success(self):
        with patch.object(bridge.subprocess,"run",return_value=Mock(returncode=0,stdout="queued")) as run:
            self.assertEqual("",bridge.flow_illustration("fr|topic"))
            run.assert_not_called()
            self.assertEqual("",bridge.flow_illustration("en|topic"))

    def test_flow_failure_returns_correlated_empty_reply(self):
        with patch.object(bridge,"SkydiveKeepAliveClient") as client, patch.object(bridge,"flow_illustration",side_effect=TimeoutError):
            bridge.deliver_visual("http://localhost", "test", {"id":"v1","source":"flow_illustration","text":"en|topic"})
            client.return_value.call_tool.assert_called_once_with("send_reply",{"visual_request_id":"v1","text":"","speak":False})
