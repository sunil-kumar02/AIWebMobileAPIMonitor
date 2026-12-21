# App builds

Put the build you want checked in this folder, then run the agent. One build per platform:

- `snapdeal.apk` (Android): manifest checks, embedded URLs and secrets, endpoint probing
- `snapdeal.ipa` (iOS): embedded URLs and secrets, endpoint probing (Info.plist is not parsed)

Replace the file with each new build. `.apk` and `.ipa` files are git-ignored.
