import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("checker", Path(__file__).resolve().parents[1] / "check_entry_back_recreation.py")
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


class EntryBackReceiptTest(unittest.TestCase):
    def test_requires_the_exact_successful_case(self):
        case = f'<testcase classname="{checker.CLASS}" name="{checker.CASE}" />'
        def xml(case, skipped="0"):
            return f'<testsuite name="{checker.CLASS}" tests="1" failures="0" errors="0" skipped="{skipped}">{case}</testsuite>'
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "result.xml"
            path.write_text(xml(case))
            checker.check(path)
            for bad in (xml(case.replace(checker.CASE, "other")), xml(case, "1"), xml(case + case), xml(case.replace(" />", "><failure /></testcase>"))):
                path.write_text(bad)
                with self.assertRaises(ValueError):
                    checker.check(path)


if __name__ == "__main__":
    unittest.main()
