import contextlib
import io
import unittest

from observe_mainnet import verify, decoder_result, verify_restarted_history


class ObservationTest(unittest.TestCase):
    def report(self):
        return b''.join(b'INSTRUMENTATION_STATUS: observation=' + marker + b'\r\n'
                        for marker in b'foreground wallet engine scanned_3685010 rotated unfunded'.split()
                        ) + b'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'

    def test_decoder_requires_all_formats(self):
        output = b''.join(b'INSTRUMENTATION_STATUS: observation=decode_%d_ok\n' % v for v in (5, 6, 7))
        with contextlib.redirect_stdout(io.StringIO()):
            decoder_result(output)
            for incomplete in (output.replace(b'7_ok', b'7_error_RuntimeException'), output[:-9], output + output):
                with self.assertRaises(RuntimeError):
                    decoder_result(incomplete)

    def test_progress_does_not_print_guest_text(self):
        with contextlib.redirect_stdout(io.StringIO()) as captured, self.assertRaises(RuntimeError):
            decoder_result(b'INSTRUMENTATION_STATUS: observation=method\nprivate data\n')
        self.assertIn('method', captured.getvalue())
        self.assertNotIn('private data', captured.getvalue())

    def test_pre_restart_success_cannot_substitute_for_fresh_absence(self):
        before = b''.join(b'INSTRUMENTATION_STATUS: observation=decode_%d_ok\n' % v for v in (5, 6, 7))
        after = b''.join(b'INSTRUMENTATION_STATUS: observation=absent_%d\r\n' % v for v in (5, 6, 7))
        verify_restarted_history(after)
        for output in (before, after.replace(b'absent_7', b'present_7'), after + after):
            with self.assertRaises(RuntimeError):
                verify_restarted_history(output)

    def test_complete(self):
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(3685010, verify(self.report(), 'cross'))

    def test_reject_partial_or_older_and_hide_guest_output(self):
        for key in (b'rotated', b'OK (1 test)', b'3685010', b'CODE: -1'):
            with self.subTest(key=key), contextlib.redirect_stdout(io.StringIO()) as captured:
                with self.assertRaises(RuntimeError):
                    verify(b'private\n' + self.report().replace(key, b'3685000'), 'restart')
                self.assertNotIn('private', captured.getvalue())


if __name__ == '__main__':
    unittest.main()
