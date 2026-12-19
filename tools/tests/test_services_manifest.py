import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

MODULE = Path(__file__).resolve().parents[1] / 'services-manifest.py'
spec = importlib.util.spec_from_file_location('services_manifest', MODULE)
services = importlib.util.module_from_spec(spec)
spec.loader.exec_module(services)


class ManifestTest(unittest.TestCase):
    def test_sign_and_verify(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            key, pub, manifest = tmp / 'key.pem', tmp / 'pub.der', tmp / 'services.json'
            subprocess.run(['openssl', 'genpkey', '-algorithm', 'ED25519', '-out', str(key)], check=True)
            subprocess.run(['openssl', 'pkey', '-in', str(key), '-pubout', '-outform', 'DER', '-out', str(pub)], check=True)
            public_key = pub.read_bytes()[-32:]
            manifest.write_bytes(b'{"schema":1}\n')
            services.sign(manifest, key, public_key)
            signature = Path(str(manifest) + '.sig')
            self.assertTrue(services.verify(manifest, signature, public_key))
            manifest.write_bytes(b'{"schema":2}\n')
            self.assertFalse(services.verify(manifest, signature, public_key))
            signature.write_bytes(b'not-base64')
            self.assertFalse(services.verify(manifest, signature, public_key))


if __name__ == '__main__':
    unittest.main()
