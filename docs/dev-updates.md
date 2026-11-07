# Dev builds that update themselves

Toy-sync builds don't go to the public GitHub releases. They update from the private Forgejo repo instead.

- **Publish:** `scripts/publish-dev.sh` builds the pushed HEAD with `-PdevBuild=<commit count>` and publishes it as release `v<versionName>.<n>` on forge.404oak.com/Vermino/redcast. It keeps the newest 5 dev builds.
- **Version:** a dev build is `versionCode 1000 + n` and `versionName "<base>.<n>"`. Its `BuildConfig.DEV_UPDATES_URL` points at the Forgejo releases API. Builds without `-PdevBuild` keep following GitHub.
- **Token:** dev builds carry the read-only token of the `redcast-updates` Forgejo user, read at build time from `~/.agent-credentials/redcast-updates-token`. That user can only read Vermino/redcast. The token is never committed, and it's sent only to forge.404oak.com, never to a host a release points at. Make or replace it with `setup-redcast-updates` on VM 201 (see the homelab repo's docs/agent-credentials.md). A build made without the file shows a token field in Settings → About instead.
- **When:** the app checks each time it comes to the front, at most every 5 minutes. It downloads a new build in the background, then offers **Restart now**. Otherwise it installs the next time you leave the app, unless you're casting.
- **No prompt:** installs go through PackageInstaller with `USER_ACTION_NOT_REQUIRED`. Android skips the confirmation once Redcast is its own installer of record, so the first install over ADB uses `adb install -r -i com.oak404.redcast <apk>`. An install made any other way asks once, and later ones are silent.
