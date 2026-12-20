#!/usr/bin/env python3
"""Sign, verify, or stage the service manifest with OpenSSL Ed25519 keys."""
import argparse
import base64
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / 'services/services.json'
PUBLIC_KEY = base64.b64decode('isu4RawkF39IlJL5JbPivCobspvhe4FAOsO6J1RtOBA=')
# RFC 8410 SubjectPublicKeyInfo header followed by the raw Ed25519 public key.
SPKI = bytes.fromhex('302a300506032b6570032100')


def verify(manifest, signature, public_key=PUBLIC_KEY):
    try:
        raw_signature = base64.b64decode(signature.read_bytes().strip(), validate=True)
        if len(raw_signature) != 64 or len(public_key) != 32:
            return False
        with tempfile.TemporaryDirectory() as tmp:
            pub = Path(tmp) / 'public.der'
            sig = Path(tmp) / 'signature'
            pub.write_bytes(SPKI + public_key)
            sig.write_bytes(raw_signature)
            result = subprocess.run(['openssl', 'pkeyutl', '-verify', '-pubin', '-inkey', str(pub),
                                     '-keyform', 'DER', '-rawin', '-in', str(manifest), '-sigfile', str(sig)],
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return result.returncode == 0
    except (OSError, ValueError):
        return False


def sign(manifest, key, public_key=PUBLIC_KEY):
    with tempfile.TemporaryDirectory() as tmp:
        raw = Path(tmp) / 'signature'
        with Path(key).open('rb') as private_key:
            result = subprocess.run(['openssl', 'pkeyutl', '-sign', '-inkey', '/dev/stdin',
                                     '-rawin', '-in', str(manifest), '-out', str(raw)],
                                    stdin=private_key, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if result.returncode:
            raise ValueError('could not sign with PLASMA_SERVICES_KEY')
        encoded = Path(tmp) / 'signature.b64'
        encoded.write_bytes(base64.b64encode(raw.read_bytes()) + b'\n')
        if not verify(manifest, encoded, public_key):
            raise ValueError('signature does not match the embedded public key')
        shutil.copyfile(encoded, str(manifest) + '.sig')


def publish_dir(manifest, directory, public_key=PUBLIC_KEY):
    signature = Path(str(manifest) + '.sig')
    if not verify(manifest, signature, public_key):
        raise ValueError('manifest signature missing or invalid')
    directory.mkdir(parents=True, exist_ok=True)
    for source in (manifest, signature):
        shutil.copy2(source, directory / source.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    sub.add_parser('sign')
    sub.add_parser('prepare')
    v = sub.add_parser('verify')
    v.add_argument('manifest', nargs='?', type=Path, default=MANIFEST)
    p = sub.add_parser('publish-dir')
    p.add_argument('directory', type=Path)
    p.add_argument('--manifest', type=Path, default=MANIFEST)
    args = parser.parse_args()
    try:
        if args.command == 'prepare':
            signature = Path(str(MANIFEST) + '.sig')
            if not signature.is_file() and os.environ.get('PLASMA_SERVICES_KEY'):
                sign(MANIFEST, os.environ['PLASMA_SERVICES_KEY'])
            if not verify(MANIFEST, signature):
                raise ValueError('services/services.json.sig is missing or invalid; set PLASMA_SERVICES_KEY to sign')
        elif args.command == 'sign':
            key = os.environ.get('PLASMA_SERVICES_KEY')
            if not key:
                raise ValueError('PLASMA_SERVICES_KEY must point to an Ed25519 private key')
            sign(MANIFEST, key)
        elif args.command == 'verify':
            if not verify(args.manifest, Path(str(args.manifest) + '.sig')):
                raise ValueError('manifest signature missing or invalid')
        else:
            publish_dir(args.manifest, args.directory)
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f'FAIL: {exc}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
