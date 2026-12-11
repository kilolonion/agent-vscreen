import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from changes import docs_only  # noqa: E402


class DocsOnlyTest(unittest.TestCase):
    def test_documentation_skips(self):
        self.assertTrue(docs_only(["README.md", "docs/release-notes/v2.0.4.md", "docs/app.png", "LICENSE"]))

    def test_code_and_text_table_run(self):
        self.assertFalse(docs_only(["README.md", "app/src/main/resources/i18n/strings.tsv"]))
        self.assertFalse(docs_only(["app/src/main/assets/notes.md"]))
        self.assertFalse(docs_only([".github/workflows/device.yml"]))
        self.assertFalse(docs_only(["tools/ci/changes.py"]))

    def test_empty_runs(self):
        self.assertFalse(docs_only([]))


if __name__ == "__main__":
    unittest.main()
