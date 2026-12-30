import unittest
from unittest.mock import Mock
import antigem_live_listener as j


class ListenerTest(unittest.TestCase):
    def setUp(self):
        self.phone = Mock()
        self.phone.installed_apps.return_value = []
        self.phone.saved_macros.return_value = []
        self.brain = Mock()
        self.store = Mock()

    def test_failed_action_stops_chain(self):
        self.phone.call_tool.return_value = {"ok": False, "error": "Private app blocked."}
        self.brain.step.return_value = {"actions": [{"tool": "tap"}, {"tool": "scroll"}],
                                        "done": True, "reply": "Success"}
        j.handle_message(self.phone, self.brain, self.store, None, "Do this task", "chat")
        calls = self.phone.call_tool.call_args_list
        self.assertEqual([x.args[0] for x in calls], ["tap", "send_reply"])
        self.assertIn("Private app", calls[-1].args[1]["text"])

    def test_confirmation(self):
        j.execute_tool(self.phone, self.store, "whatsapp_message",
                       {"contact_or_number": "Sam", "message": "Hi", "confirmed": True, "user_confirmed": True})
        self.phone.call_tool.assert_called_once_with("whatsapp_message",
            {"contact_or_number": "Sam", "message": "Hi", "send_now": True, "confirmed": False, "user_confirmed": False})

    def test_dropped_response(self):
        client = j.SkydiveKeepAliveClient(j.MCP_URL, "dummy")
        conn = Mock()
        conn.getresponse.side_effect = ConnectionResetError()
        client._ensure_conn = Mock(return_value=conn)
        with self.assertRaises(ConnectionResetError):
            client.call_tool("send_sms")
        self.assertEqual(conn.request.call_count, 1)

    def test_preferences(self):
        j.handle_message(self.phone, self.brain, self.store, None, "Jarvis, remember that I prefer Hindi", "voice")
        self.store.write_memory.assert_called_once_with("I prefer Hindi")
        self.brain.step.assert_not_called()

    def test_research_isolated(self):
        self.brain.step.return_value = {"actions": [{"tool": "public_search", "args": {"query": "private name"}}]}
        j.handle_message(self.phone, self.brain, self.store, None, "latest on Android", "chat")
        self.assertIn("exact public", self.phone.call_tool.call_args.args[1]["text"])

    def test_missing_contact(self):
        res = j.execute_tool(self.phone, self.store, "send_sms", {"message": "hello"})
        self.assertFalse(res["ok"])
        self.phone.call_tool.assert_not_called()


class VisualTest(unittest.TestCase):
    def test_invalid_visual_input(self):
        self.assertEqual("", j.visual_example("unapproved|topic"))
        self.assertEqual("", j.visual_example("en|"+"x"*106))

    def test_separate_visual_reply(self):
        from unittest.mock import patch
        msg = {"id":"vis-2", "generation":"turn-3", "text":"en|gravity"}
        with patch.object(j,"SkydiveKeepAliveClient") as client, patch.object(j,"visual_example",return_value="An example"):
            j.deliver_visual("http://127.0.0.1:8789/mcp","dummy",msg)
            client.return_value.call_tool.assert_called_once_with("send_reply",
                {"visual_request_id":"vis-2","text":"An example","speak":False})
            self.assertEqual(client.return_value.generation,"turn-3")

    def test_correlation(self):
        client = j.SkydiveKeepAliveClient(j.MCP_URL, "dummy")
        client.rpc = Mock(return_value={"result":{}})
        client.reply_to = "r1"
        client.generation = "turn1"
        client.call_tool("send_reply",{"text":"Done"})
        self.assertEqual(client.rpc.call_args.args[1]["arguments"],
                         {"reply_to":"r1","request_generation":"turn1","text":"Done"})

class TrendTest(unittest.TestCase):
    def test_no_synthetic_fallback(self):
        import jarvis_trends as t
        from unittest.mock import patch
        with patch.object(t,"fetch",side_effect=TimeoutError):
            self.assertEqual(t.search("trending topics"),"[]")

    def test_parallel_public_sources(self):
        import jarvis_trends as t, threading, json
        from unittest.mock import patch
        gate=threading.Barrier(2,timeout=1)
        def feed(p,topic):
            gate.wait()
            return [(p,p+" story","https://news.google.com/"+p,None)]
        with patch.object(t,"indexed",side_effect=feed):
            rows=json.loads(t.search("trending on Facebook and Instagram"))
            self.assertEqual({r["label"] for r in rows},{"Facebook","Instagram"})

    def test_trend_request_is_not_a_chat_command(self):
        from unittest.mock import patch
        msg={"id":"r","generation":"g","source":"trend_search","text":"Reddit trends"}
        with patch.object(j,"SkydiveKeepAliveClient") as client, patch("jarvis_trends.search",return_value="[]"):
            j.deliver_visual("http://127.0.0.1:8789/mcp","dummy",msg)
            client.return_value.call_tool.assert_called_once_with("send_reply",
                {"visual_request_id":"r","text":"[]","speak":False})

    def test_recent_youtube_only(self):
        import jarvis_trends as t, json
        from unittest.mock import patch
        videos=[{"videoRenderer":{"videoId":"abcdefghijk","title":{"runs":[{"text":"Latest"}]},
                "publishedTimeText":{"simpleText":age}}} for age in ("15h ago","2 days ago","")]
        sections=[{"itemSectionRenderer":{"contents":videos}}]
        raw={"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":sections}}}}}
        with patch.object(t,"fetch",return_value="var ytInitialData = "+json.dumps(raw)+";"):
            self.assertEqual(len(t.youtube("test")),1)


class V323ProductionFixesTests(unittest.TestCase):
    def setUp(self):
        self.phone = Mock()
        self.phone.installed_apps.return_value = []
        self.phone.saved_macros.return_value = []
        self.phone.call_tool.return_value = {"ok": True, "detail": "Executed"}
        self.store = Mock()

    def test_call_saved_contact_requires_phone_confirmation(self):
        j.execute_tool(self.phone, self.store, "call_contact", {"query_or_number": "Dad"})
        name, args = self.phone.call_tool.call_args.args[:2]
        self.assertEqual(name, "call_contact")
        self.assertFalse(args["confirmed"])
        self.assertFalse(args["user_confirmed"])

    def test_raw_unknown_phone_number_requests_number_confirmation(self):
        j.execute_tool(self.phone, self.store, "call_contact", {"query_or_number": "+9779801234567"})
        name, args = self.phone.call_tool.call_args.args[:2]
        self.assertEqual(name, "call_contact")
        self.assertFalse(args["confirmed"])

    def test_sms_requires_phone_confirmation(self):
        j.execute_tool(self.phone, self.store, "send_sms", {"number": "Dad", "message": "On my way"})
        name, args = self.phone.call_tool.call_args.args[:2]
        self.assertEqual(name, "send_sms")
        self.assertFalse(args["confirmed"])
        self.assertFalse(args["user_confirmed"])

    def test_destructive_delete_file_still_forces_confirmation_false(self):
        j.execute_tool(self.phone, self.store, "delete_file", {"path": "/sdcard/test.txt", "confirmed": True})
        name, args = self.phone.call_tool.call_args.args[:2]
        self.assertEqual(name, "delete_file")
        self.assertFalse(args["confirmed"])

    def test_parallel_voice_suppressed_when_gemini_live_active(self):
        self.assertFalse(j._should_speak("voice", "gemini_live=true", {"gemini_live_active": True}))
        self.assertFalse(j._should_speak("voice", "Connected full-duplex Puck", None))
        self.assertFalse(j._should_speak("chat", "", None))
        self.assertTrue(j._should_speak("voice", "", {}))

    def test_instagram_reels_autoscroll_instant_reflex_preserves_pause(self):
        out = j.try_instant_phone_reflex(self.phone, "turn auto-scroll mode on")
        self.assertIsNotNone(out)
        tool_names = [c.args[0] for c in self.phone.call_tool.call_args_list]
        self.assertNotIn("set_mode", tool_names)
        self.assertIn("reels_autoscroll", tool_names)

    def test_instagram_reels_autoscroll_stop_reflex(self):
        out = j.try_instant_phone_reflex(self.phone, "turn auto-scroll mode off")
        self.assertIsNotNone(out)
        name, args = self.phone.call_tool.call_args.args[:2]
        self.assertEqual(name, "reels_autoscroll")
        self.assertFalse(args["enable"])

    def test_never_repeat_mistake_bilingual_learning_and_redirection(self):
        import tempfile
        with tempfile.TemporaryDirectory() as td:
            old_path = j.MISTAKE_RULES_PATH
            try:
                j.MISTAKE_RULES_PATH = j.Path(td) / "rules.json"
                learned = j.detect_and_learn_user_correction("नहीं, messages नहीं reels खोलो, ये गलती दोबारा मत करना")
                self.assertIsNotNone(learned)
                self.assertEqual(learned["wrong_target"], "messages")
                self.assertEqual(learned["correct_target"], "reels")
                j.execute_tool(self.phone, self.store, "tap_text", {"text": "messages"})
                name, args = self.phone.call_tool.call_args.args[:2]
                self.assertEqual(name, "tap_text")
                self.assertEqual(args["text"], "reels")
                # Contrastive shop -> account_tab + reload persistence check
                j._LAST_EXECUTED_UI_ACTION.clear()
                j._LAST_EXECUTED_UI_ACTION.update({"app_package": "com.example.app", "goal": "open profile", "wrong_candidate": "wrong_promo_tab"})
                shop_rule = j.detect_and_learn_user_correction("नहीं, shop नहीं account_tab खोलो, ये गलती मत करो")
                self.assertIsNotNone(shop_rule)
                self.assertEqual(shop_rule["wrong_target"], "shop")
                self.assertEqual(shop_rule["correct_target"], "account_tab")
                reloaded = j.load_mistake_rules()
                self.assertTrue(any(r.get("wrong_target") == "shop" and r.get("correct_target") == "account_tab" for r in reloaded))
                # Direct mistake veto referencing last action
                j._LAST_EXECUTED_UI_ACTION.clear()
                j._LAST_EXECUTED_UI_ACTION.update({"app_package": "com.example.app", "goal": "dismiss", "wrong_candidate": "bad_banner"})
                veto = j.detect_and_learn_user_correction("यह mistake दोबारा मत करना")
                self.assertIsNotNone(veto)
                self.assertEqual(veto["wrong_target"], "bad_banner")
            finally:
                j.MISTAKE_RULES_PATH = old_path
                j._LAST_EXECUTED_UI_ACTION.clear()

    def test_visual_media_task_parses_transparent_flow_prompt(self):
        task = j.parse_visual_media_task(
            '[VISUAL_MEDIA_TASK] {"lesson_id":"l1","topic":"Apple to Zebra","card_badge":"A","card_title":"Apple","media_type":"image","transparent":true}'
        )
        self.assertIsNotNone(task)
        self.assertEqual(task["card_badge"], "A")
        self.assertEqual(task["callback_tool"], "attach_visual_lesson_media")
        self.assertIn("#FFFFFF", task["flow_prompt"])
        self.assertIn("transparent PNG", task["flow_prompt"])
        vid = j.build_transparent_flow_prompt("Photosynthesis", media_type="video", transparent=True)
        self.assertIn("#00FF00", vid)


if __name__ == "__main__":
    unittest.main()
