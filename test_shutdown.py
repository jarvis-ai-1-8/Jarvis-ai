import unittest
from contextlib import ExitStack
from unittest.mock import Mock, patch
import antigem_live_listener as listener

class Shutdown(unittest.TestCase):
    def simulate(self, events):
        client, worker, brain, pool = Mock(), Mock(), Mock(), Mock()
        client.call_tool.side_effect = events
        with ExitStack() as stack:
            stack.enter_context(patch("sys.argv", ["test"]))
            stack.enter_context(patch("threading.Thread"))
            stack.enter_context(patch("time.sleep"))
            stack.enter_context(patch("builtins.print"))
            for name in ["ensure_adb_forward","connect_with_retry","JarvisStore","WorkflowCache"]:
                stack.enter_context(patch.object(listener, name))
            for name,value in [("resolve_port",8789),("resolve_token","test"),("AntiGemBrain",brain),("ThreadPoolExecutor",pool)]:
                stack.enter_context(patch.object(listener,name,return_value=value))
            stack.enter_context(patch.object(listener,"SkydiveKeepAliveClient",side_effect=[client,worker]))
            listener.main()
        worker._drop_conn.assert_called_once()
        brain.close.assert_called_once()
        pool.shutdown.assert_called_once_with(wait=False,cancel_futures=True)
        return client.call_tool.call_count

    def test_sleep(self):
        self.assertEqual(self.simulate([{"ok":False,"jarvis_sleep":True}]),1)

    def test_lost_link_stops_retries(self):
        self.assertEqual(self.simulate([ConnectionError() for _ in range(4)]),4)
