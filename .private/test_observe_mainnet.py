import contextlib
import io
import unittest

from observe_mainnet import verify


class ObservationTest(unittest.TestCase):
    def report(self):
        return b''.join(b'INSTRUMENTATION_STATUS: observation=' + marker + b'\r\n'
                        for marker in b'foreground wallet engine scanned_3685010 rotated unfunded'.split()
                        ) + b'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'

    def test_complete(self):
        self.assertEqual(3685010, verify(self.report(), 'cross'))

    def test_reject_partial_or_older_and_hide_guest_output(self):
        for key in (b'rotated', b'OK (1 test)', b'3685010', b'CODE: -1'):
            with self.subTest(key=key), contextlib.redirect_stdout(io.StringIO()) as captured:
                with self.assertRaises(RuntimeError):
                    verify(b'private\n' + self.report().replace(key, b'3685000'), 'restart')
                self.assertNotIn('private', captured.getvalue())


if __name__ == '__main__':
    unittest.main()
