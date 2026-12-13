# Reading ZeekrMate diagnostic logs

Open **Settings → Logs and diagnostics** and choose **Share (encrypted)** to export the full file. The copy button uses the same encryption. The person using the app can also read the log directly in the viewer.

Starting with ZeekrMate 0.3.1.27, exports use Wysie’s dedicated RSA-4096 log key. The app builds from the public PEM in `tools/log-decrypt/public_key.pem`. Keep a protected backup of the matching private PEM. On the maintainer’s Mac the decryptor looks in `~/Library/Application Support/ZeekrMate/Logs/private_key.pem`. The APK signing key is independent.

Run from the checkout with Python 3 and the `cryptography` package installed.

```sh
python3 scripts/decrypt_log.py --in ~/Downloads/zeekrmate-log-example.txt
pbpaste | python3 scripts/decrypt_log.py
```

The tool writes the verified plaintext to your terminal. To use an archived key or another machine, pass `--key /path/to/private_key.pem`. Exports created through 0.3.1.26 require the original OpenZeekr log private key. If the log is still visible after updating, export it again to use the ZeekrMate key.

For a future rotation, create a new private PEM outside the checkout, archive the current key securely and replace the public PEM before building. Retain the private key for each generation of exports you need to read.
