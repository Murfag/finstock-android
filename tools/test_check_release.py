from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile
from check_release import FEATURES, verify


class ReleaseContents(unittest.TestCase):
    def fixture(self, path, probe=b"", unwanted="", missing=False):
        with ZipFile(path, "w") as archive:
            archive.writestr("AndroidManifest.xml", "fixture")
            archive.writestr("assets/ThirdParty.txt", "notice")
            archive.writestr("META-INF/version-control-info.textproto", 'revision: "' + 'a'*40 + '"')
            archive.writestr("classes.dex", b"dex\n" + probe)
            parts = FEATURES[1:] if missing else FEATURES
            archive.writestr("classes2.dex", b"dex\n" + b"".join(b"Lio/finstock/pilot/"+p for p in parts))
            if unwanted:
                archive.writestr(unwanted, b"example")

    def test_revision_and_multidex(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp)/"candidate.apk"
            self.fixture(path)
            self.assertEqual(len(verify(path, "a"*40)), 64)
            with self.assertRaises(ValueError):
                verify(path, "b"*40)

    def test_excluded_content_and_missing_feature(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp)/"candidate.apk"
            for bad in [dict(probe=b"org/apache/poi/"), dict(probe=b"com/patrykandpatrick/vico/"),
                        dict(probe=b"QuotaRecoveryKt;"), dict(probe=b"OfflineSessionKt;"),
                        dict(probe=b"StageExamplesKt;"), dict(probe=b"OrderCheckKt;"), dict(unwanted="assets/test.XLSX"),
                        dict(unwanted="file.jks"), dict(missing=True)]:
                self.fixture(path, **bad)
                with self.assertRaises(ValueError):
                    verify(path)
