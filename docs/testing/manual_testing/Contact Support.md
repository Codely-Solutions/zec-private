# Check support sharing

Use an isolated debug wallet and a local share target. Never send the test report. Start with a fresh installation and verify that dismissing the Android chooser leaves the wallet usable.

Trigger six synthetic exceptions with distinct timestamps. Open the diagnostic share preview and inspect the Exceptions section. It lists the five most recent classes, timestamps and uncaught flags. Check that exception messages, nested causes and stack traces from those stored records are absent. A report about a specific current error can include sanitized frame names.

Check the app’s internal no-backup directory under `log/exception`. New summaries stay there. No new exception files should appear in app-specific external storage or reach the media scanner.
