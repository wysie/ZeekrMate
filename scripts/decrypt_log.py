#!/usr/bin/env python3
"""Decrypt an exported ZeekrMate diagnostic log. See scripts/README.md."""
import argparse
import base64
import sys
from pathlib import Path

try:
    from cryptography.exceptions import InvalidTag
    from cryptography.hazmat.primitives.asymmetric import padding
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
except ImportError:
    sys.exit("This tool needs the 'cryptography' package:  pip install cryptography")

DEFAULT_KEY = Path.home() / "Library/Application Support/ZeekrMate/Logs/private_key.pem"
MAGIC = b"ZM"
LEGACY_MAGIC = b"OZ"
VERSION = 1
IV_LEN = 12


def _unwrap_aes_key(wrapped: bytes, private_key_pem: bytes) -> bytes:
    try:
        private_key = serialization.load_pem_private_key(private_key_pem, password=None)
    except TypeError:
        from getpass import getpass
        password = getpass("Log key passphrase: ").encode("utf-8")
        private_key = serialization.load_pem_private_key(private_key_pem, password=password)
    return private_key.decrypt(
        wrapped,
        padding.OAEP(
            mgf=padding.MGF1(algorithm=hashes.SHA256()),
            algorithm=hashes.SHA256(),
            label=None,
        ),
    )


def decrypt(blob_b64: str, private_key_pem: bytes, allow_truncated: bool = False) -> str:
    raw = base64.b64decode("".join(blob_b64.split()), validate=True)
    if len(raw) < 5 or raw[:2] not in (MAGIC, LEGACY_MAGIC):
        raise ValueError("Unrecognised or incomplete log header. Share the encrypted log file and try again.")
    version = raw[2]
    if version != VERSION:
        raise ValueError(f"unsupported blob version {version} (this tool handles v{VERSION})")
    wrapped_len = (raw[3] << 8) | raw[4]
    if not wrapped_len or len(raw) < 5 + wrapped_len + IV_LEN:
        raise ValueError("The encrypted log is incomplete. Export the log as a file and try again.")
    off = 5
    wrapped = raw[off:off + wrapped_len]; off += wrapped_len
    iv = raw[off:off + IV_LEN]; off += IV_LEN
    ct = raw[off:]

    try:
        aes_key = _unwrap_aes_key(wrapped, private_key_pem)
    except ValueError as exc:
        if raw[:2] == LEGACY_MAGIC:
            raise ValueError("This older export needs the matching OpenZeekr log private key. "
                             "If the log is still visible, export it again from the updated ZeekrMate app.") from exc
        raise ValueError("Unable to unwrap the log key. Check the private key and the exported file.") from exc
    try:
        plaintext = AESGCM(aes_key).decrypt(iv, ct, None)
        return plaintext.decode("utf-8", errors="replace")
    except InvalidTag as exc:
        if not allow_truncated:
            raise ValueError("Log authentication failed. Request the complete original encrypted file.") from exc
        # The blob was truncated (a clipboard/field char cap is the usual cause), so the GCM tag is
        # missing/wrong and authenticated decryption fails. GCM's confidentiality layer is just
        # AES-CTR, so we can still recover the ciphertext we DO have - unauthenticated - by running
        # CTR from the GCM start counter (for a 96-bit IV, J0 = IV||0x00000001, and the ciphertext
        # keystream starts at J0+1 = IV||0x00000002). Only the lost tail is missing; the rest is real.
        init_ctr = iv + b"\x00\x00\x00\x02"
        dec = Cipher(algorithms.AES(aes_key), modes.CTR(init_ctr)).decryptor()
        pt = dec.update(ct) + dec.finalize()
        sys.stderr.write(
            "WARNING: blob is truncated - GCM tag failed; recovered "
            f"{len(pt)} bytes UNAUTHENTICATED via CTR. The tail is lost and the last line may be "
            "partial. Get the full log as a FILE (not a paste) to avoid the char cap.\n"
        )
        return pt.decode("utf-8", errors="replace")


def main() -> None:
    ap = argparse.ArgumentParser(description="Decrypt a ZeekrMate diagnostic log.")
    ap.add_argument("--key", type=Path, default=DEFAULT_KEY, help="RSA private key PEM (defaults to the ZeekrMate Logs folder on macOS)")
    ap.add_argument("--in", dest="infile", help="file holding the base64 blob (default: stdin)")
    ap.add_argument("--allow-truncated", action="store_true",
                    help="if the GCM tag fails (truncated blob), recover the ciphertext we have "
                         "UNAUTHENTICATED via AES-CTR (partial log; tail lost)")
    ap.add_argument("blob", nargs="?", help="the base64 blob as an argument (alternative to --in/stdin)")
    args = ap.parse_args()

    if args.blob:
        blob = args.blob
    elif args.infile:
        with open(args.infile, "r", encoding="utf-8") as f:
            blob = f.read()
    else:
        blob = sys.stdin.read()

    with open(args.key, "rb") as f:
        private_key_pem = f.read()

    sys.stdout.write(decrypt(blob, private_key_pem, allow_truncated=args.allow_truncated))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, TypeError) as exc:
        sys.exit(str(exc))
