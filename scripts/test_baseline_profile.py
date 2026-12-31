"""What goes into the Android app's baseline profile."""
import unittest

from baseline_profile import merged


class MergedTests(unittest.TestCase):
    def test_a_rule_of_two_devices_has_the_marks_of_both(self):
        self.assertEqual(merged([{"SPLokio/A;->b()V"}, {"HLokio/A;->b()V"}]), ["HSPLokio/A;->b()V"])

    def test_classes_stay_as_they_are(self):
        self.assertEqual(merged([{"Lokio/A;", "Lcom/istarvin/B;"}]), ["Lcom/istarvin/B;", "Lokio/A;"])

    def test_what_the_apps_own_screens_run_once_is_compiled_too(self):
        self.assertEqual(merged([{"PLcom/istarvin/B;->open()V", "PLdesktop/api/C;-><init>()V"}]), ["HPLcom/istarvin/B;->open()V", "HPLdesktop/api/C;-><init>()V"])

    def test_what_a_library_runs_once_is_left_out(self):
        self.assertEqual(merged([{"PLokio/A;->close()V", "SLokio/A;->open()V"}]), [])


if __name__ == "__main__":
    unittest.main()
