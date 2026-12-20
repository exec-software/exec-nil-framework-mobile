# Reporting security issues

Use [private vulnerability reporting](https://github.com/exec-software/exec-nil-framework-mobile/security/advisories/new)
when it is available. Otherwise, open a minimal issue requesting a private
channel, without exploit details, credentials or private data. There is no
guaranteed response time.

Include the nil-mobile and NIL Framework revisions, the device or emulator,
Android version and ABI, the impact, and a small reproduction.

## Current boundaries

This is pre-alpha software. Applications run in Android's ordinary application
sandbox and request no permissions. Debug packages are signed with a per-user
key that has a well-known password; never distribute them. Release packages
are left unsigned so that signing keys stay outside this tool.
