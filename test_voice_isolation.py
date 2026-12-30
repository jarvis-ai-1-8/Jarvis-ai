"""Offline tests for text delivery and microphone-session ownership."""
import unittest
from unittest.mock import Mock, patch
import antigem_live_listener as j


class VoiceIsolationTest(unittest.TestCase):
    def test_active_audio_sources_are_text_only(self):
        for key in ("is_live_call", "gemini_live_active", "cartesia_active",
                    "cloud_voice_active", "live_audio_active", "tts_active"):
            for value in (True, "true", 1):
                with self.subTest(key=key, value=value):
                    self.assertFalse(j._should_speak("voice", "", {key: value, "speak_reply": True}))

    def test_legacy_active_context(self):
        for context in ('{"is_live_call":true}', 'cartesia_active = 1', "Connected full-duplex Puck",
                        "live_call = TRUE", "gemini_live_active: yes"):
            with self.subTest(context=context):
                self.assertFalse(j._should_speak("voice", context))

    def test_inactive_provider_does_not_silence_ordinary_voice(self):
        for context in ("gemini_live=false", "is_live_call: 0", "Disconnected full-duplex", ""):
            with self.subTest(context=context):
                self.assertTrue(j._should_speak("voice", context, {"cartesia_active": False}))

    def test_poll_metadata_can_silence_individual_request(self):
        source = {"id": "42", "source": "voice", "speak_reply": True}
        merged = j._voice_envelope(source, {"gemini_live_active": True, "live_context": ""})
        self.assertFalse(j._should_speak("voice", "", merged))
        self.assertTrue(source["speak_reply"])

    def test_listener_mute_wins_over_explicit_request(self):
        with patch.dict(j.os.environ, {"SKYDIVE_LISTENER_SPEAK": " off "}):
            self.assertFalse(j._should_speak("voice", "", {"speak_reply": True}))

    def test_cloud_reply_preserves_text_without_speech(self):
        phone = Mock()
        phone.saved_macros.return_value = []
        phone.installed_apps.return_value = []
        brain = Mock()
        brain.step.return_value = {"reply": "Here is your answer."}
        j.handle_message(phone, brain, Mock(), None, "What is the plan?", "voice",
                         msg_meta={"cartesia_active": True})
        phone.call_tool.assert_called_once_with("send_reply", {"text": "Here is your answer.", "speak": False},
                                                timeout=10.0)

    def test_live_call_starting_mid_turn_mutes_final_rpc(self):
        client = j.SkydiveKeepAliveClient(j.MCP_URL, "dummy")
        client.rpc = Mock(return_value={"result": {}})
        client.phone_audio_active.set()
        client.call_tool("speak", {"text": "ordinary voice"})
        client.rpc.assert_not_called()
        for tool in ("show_image", "send_reply"):
            client.call_tool(tool, {"text": "visible", "speak": True})
            self.assertIs(client.rpc.call_args.args[1]["arguments"]["speak"], False)
        client.phone_audio_active.clear()
        client.call_tool("send_reply", {"text": "voice restored", "speak": True})
        self.assertIs(client.rpc.call_args.args[1]["arguments"]["speak"], True)

    def test_model_narration_is_delivered_as_one_silent_reply(self):
        phone, brain = Mock(), Mock()
        phone.saved_macros.return_value = []
        phone.installed_apps.return_value = []
        brain.step.return_value = {"actions": [{"tool": "speak", "args": {"text": "Visible"}}]}
        j.handle_message(phone, brain, Mock(), None, "Explain the result", "voice",
                         msg_meta={"is_live_call": True})
        phone.call_tool.assert_called_once_with("send_reply", {"text": "Visible", "speak": False},
                                                timeout=10.0)

    def test_discovered_actions_cannot_trigger_parallel_narration(self):
        phone = Mock()
        with patch.object(j, "PHONE_TOOLS", {"speak", "show_image", "send_reply"}):
            for tool in ("speak", "send_reply"):
                j.execute_tool(phone, Mock(), tool, {"text": "duplicate", "speak": True})
            phone.call_tool.assert_not_called()
            for args in ({"image_url": "https://example.invalid/picture"}, {"speak": True}):
                j.execute_tool(phone, Mock(), "show_image", args)
                self.assertIs(phone.call_tool.call_args.args[1]["speak"], False)


if __name__ == "__main__":
    unittest.main()
