from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import owner_release as owner
from verify_update import Package


class OwnerReleaseTests(unittest.TestCase):
    def test_refuse_repo_key_and_existing_output(self):
        with self.assertRaises(ValueError):
            owner.outside_repo(owner.ROOT / 'private' / 'owner.p12')
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            before, after = path / 'old.apk', path / 'new.apk'
            before.write_bytes(b'old')
            after.write_bytes(b'new')
            with self.assertRaises(FileExistsError):
                owner.publish(after, before)
            self.assertEqual(before.read_bytes(), b'old')

    def test_only_publish_verified_compatible_upgrade(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            key, out = folder / 'key', folder / 'release.apk'
            key.write_bytes(b'fixture')
            def sign(_key, _alias, _unsigned, target):
                target.write_bytes(b'ok')
            def candidate(signer, code):
                return Package(code, 'trial', signer, 'a'*64, False)
            with patch.object(owner, 'UNSIGNED', key), patch.object(owner, 'verify', return_value='a'*64), \
                 patch.object(owner, 'sdk', return_value="package: name='io.finstock.pilot' "), \
                 patch.object(owner, 'run_signer', side_effect=sign) as signing, patch.object(owner, 'package') as pkg:
                pkg.return_value = candidate('key1', 17)
                def build(digest='a'*64):
                    return owner.prepare(key, 'finstock', out, 'previous.apk', 'b'*40, digest)
                with self.assertRaises(ValueError):
                    build('c'*64)
                signing.assert_not_called()
                for signer, code in [('key2', 18), ('key1', 17)]:
                    pkg.side_effect = [candidate('key1', 17), candidate(signer, code)]
                    with self.assertRaises(ValueError):
                        build()
                    self.assertFalse(out.exists())
                pkg.side_effect = [candidate('key1', 17), candidate('key1', 18)]
                self.assertEqual(build().code, 18)
                self.assertEqual(out.read_bytes(), b'ok')
