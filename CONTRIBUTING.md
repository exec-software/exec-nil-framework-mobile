# Contributing to nil-mobile

Keep public behavior in Ny or Matrix where possible; native code implements
the platform boundary. Shared language, compiler and standard-library changes
belong in the NIL Framework.

Run the checks before submitting:

```sh
python3 -B tests/test_nilmobile.py
python3 -B tests/test_audit_paths.py
python3 -B scripts/audit-paths.py --root .
```

`tests/test_desktop.py` checks the Linux and Windows builds, the latter under
Wine. `--target` and `--part` select some of it.
`tests/test_device.py --device SERIAL` builds, installs and runs the console examples
on a device or emulator and compares their output with the desktop build.
`tests/test_ui.py --device SERIAL` checks interface controls the same way. Say
which device, Android version and ABI you used. An emulator pass, or an ARM
build translated on an x86 emulator, is not evidence about a physical phone.

Do not commit credentials, signing keys, personal paths, SDKs or generated
binaries. The audit requires every tracked file to be readable text.

Report vulnerabilities through [SECURITY.md](SECURITY.md). Contributions use
the [MIT License](LICENSE).
