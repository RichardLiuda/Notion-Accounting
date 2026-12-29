import contextlib
import io
from pathlib import Path
import runpy
import unittest


report = runpy.run_path(str(Path(__file__).resolve().parents[1] / "android-glass-report.py"))
summarize = report["summarize"]


class GlassReportTest(unittest.TestCase):
    def test_motion_response_precedes_ready_and_end_is_optional(self):
        rows = summarize([
            "nav=1 stage=begin from=add page=quick",
            "nav=1 stage=frame seq=6 elapsedUs=30000 first=false responding=true submitted=6 hostUs=9900",
            "nav=1 stage=frame seq=7 elapsedUs=512000 first=true submitted=0 hostUs=500",
        ])
        self.assertEqual((rows[0]["responseUs"], rows[0]["firstUs"]), (30000, 512000))
        self.assertEqual(rows[0]["reason"], "partial")

    def test_gpu_fields_are_from_the_same_draw(self):
        rows = summarize([
            "nav=4 stage=begin from=book page=settings",
            "nav=4 stage=frame seq=28 submitted=11 iprSeq=7 hostUs=3210 atlasUs=908",
            "nav=4 stage=frame seq=29 submitted=12 iprSeq=8 hostUs=6220 atlasUs=102",
            "nav=4 stage=frame seq=30 submitted=0 hostUs=9999",
            "nav=4 stage=end firstUs=25000 reason=idle",
        ])
        self.assertEqual(rows[0]["graphics"], {"seq": 29, "iprSeq": 8, "hostUs": 6220, "atlasUs": 102})

    def test_interleaving_and_untrusted_fields(self):
        rows = summarize([
            "nav=7 stage=begin from=quick page=entry/private",
            "nav=8 stage=begin from=entry page=invalidTitle",
            "nav=7 stage=end reason=superseded firstUs=-1",
            "nav=8 stage=frame first=true elapsedUs=100000000000000000000",
            "nav=8 stage=end firstUs=12345 reason=private",
        ])
        self.assertNotIn("firstUs", rows[0])
        self.assertEqual(rows[1]["firstUs"], 12345)
        self.assertEqual(rows[1]["page"], "other")
        self.assertNotIn("private", repr(rows))

    def test_first_sample_is_excluded_from_repeat_median(self):
        rows = [{"from": "quick", "page": "report", "firstUs": v} for v in (210000, 50000, 30000)]
        rows.append({"from": "quick", "page": "report"})
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            report["route_report"](rows)
        self.assertIn("quick→report 3/4 210.00 40.00 210.00", output.getvalue())

    def test_payment_settings_report_only_the_route_and_timings(self):
        rows = summarize([
            "nav=5 stage=begin from=settings page=paymentAlerts paymentTicket=fakeReceipt",
            "nav=5 stage=end firstUs=40000 reason=idle",
        ])
        self.assertEqual(rows[0]["page"], "paymentAlerts")
        self.assertNotIn("fakeReceipt", repr(rows))

    def test_tile_does_not_leak_input_into_the_report(self):
        rows = summarize([
            "nav=7 stage=begin from=start page=quickTile amount=23.81 memo=privateNote",
            "nav=7 stage=end firstUs=34850 reason=closed",
        ])
        self.assertEqual(rows[0]["page"], "quickTile")
        self.assertNotIn("23.81", repr(rows))
        self.assertNotIn("privateNote", repr(rows))


if __name__ == "__main__":
    unittest.main()
