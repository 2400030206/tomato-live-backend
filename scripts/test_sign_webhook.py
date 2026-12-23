"""Exercise the local signer's CLI without sending requests to a real service."""

import contextlib
import io
import os
import unittest
import uuid
from unittest.mock import patch

import sign_webhook


class SignWebhookTest(unittest.TestCase):
    def invoke(self, *arguments, configured=""):
        argv = ["sign_webhook.py", str(uuid.uuid4()), "150.00", *arguments]
        env = {"TOMATO_LOCAL_TEST_SECRET": uuid.uuid4().hex, "APP_PORT": configured}
        with patch.dict(os.environ, env, clear=True), patch("sys.argv", argv), \
                contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            sign_webhook.main()

    @patch("sign_webhook.http.client.HTTPConnection")
    def test_send_uses_only_approved_loopback_listeners(self, connection):
        connection.return_value.getresponse.return_value.status = 200
        for port, configured in [(8080, ""), (18080, ""), (18081, "18081")]:
            with self.subTest(port=port):
                self.invoke("--send", "--port", str(port), configured=configured)
                connection.assert_called_with("127.0.0.1", port, timeout=10)
                connection.return_value.close.assert_called_once()
                connection.reset_mock()

    @patch("sign_webhook.http.client.HTTPConnection")
    def test_unapproved_and_invalid_destinations_never_connect(self, connection):
        for port, configured in [("5432", ""), ("6379", "18081"), ("0", "0"),
                                 ("65536", "65536"), ("1234", "bad"), ("host:80", "")]:
            with self.subTest(port=port), self.assertRaises(SystemExit) as error:
                self.invoke("--send", "--port", port, configured=configured)
            self.assertEqual(error.exception.code, 2)
        connection.assert_not_called()

    @patch("sign_webhook.http.client.HTTPConnection")
    def test_print_only_does_not_connect(self, connection):
        self.invoke()
        connection.assert_not_called()


if __name__ == "__main__":
    unittest.main()
