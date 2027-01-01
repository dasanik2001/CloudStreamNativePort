# Contributing to CloudStream Native (desktop port)

Thanks for helping. This repository is the macOS and Windows port of
[CloudStream](https://github.com/recloudstream/cloudstream). Port-specific docs live in
[`port/`](port/README.md).

## How changes get in

All changes go through pull requests, **including the maintainer's own**. The `main` branch is
protected: direct pushes, force pushes and deleting it are blocked.

1. **Fork** this repository (button at the top right on GitHub).
2. Clone your fork and create a branch from `main`:
   ```bash
   git clone git@github.com:<you>/CloudStreamNativePort.git
   cd CloudStreamNativePort
   git switch -c fix/short-description
   ```
3. Make your change, build and test it (see below).
4. Push the branch **to your fork** and open a pull request against `main` here.
5. Address review comments by pushing more commits to the same branch.

Please don't edit files in GitHub's web editor on this repository; make changes in your fork.

Keep pull requests focused: one fix or feature per PR. Open an issue first for larger changes
(new screens, new dependencies, changes to how extensions are loaded) so the approach can be agreed
before you spend time on it.

## Building and testing

You need JDK 17 or newer. No Android SDK is needed for the desktop app.

```bash
./gradlew :desktopApp:run                 # run the app
./gradlew :androidShim:jvmTest :desktopApp:jvmTest   # unit tests
./gradlew :desktopApp:repoSmokeTest       # repository install path
./gradlew :desktopApp:playerSmokeTest -Pcs3="$PWD/port/test-extensions/YoutubeProvider.cs3" -Pquery="nasa apollo 11"
```

The in-app player needs VLC installed (64-bit). Packaging is described in
[`port/README.md`](port/README.md#package).

Before opening a PR:

- the app builds and starts, and the tests above pass;
- you tested what you changed in the running app, on macOS or Windows (say which in the PR);
- no secrets, tokens, personal data or third-party extension files are committed.

## Code guidelines

- Kotlin, following the existing code style. Follow upstream's rules where code is shared with
  the Android app: MVI not MVVM, Kotlin Multiplatform-compatible libraries only.
- Desktop-only code lives in `desktopApp/` and `androidShim/`. Avoid changing shared modules
  (`library/`, `shared/`, `app/`) unless needed; such changes should be suitable for upstream too.
- When an extension fails with a missing Android class, add the smallest stand-in to
  `androidShim/` with the same names and signatures the extension calls, and a test.
- Comments explain *why*, not *what*.

## AI-assisted contributions

This project follows upstream's [AI policy](AI-POLICY.md): state any AI use in the pull request,
test before submitting, and be able to explain and fix the code you submit.

## Reporting bugs

Open an issue with: the OS and version, the app version or commit, the extension and title involved
(if any), what you expected and what happened, and the relevant log output.

## License

CloudStream is licensed under [GPL-3.0](LICENSE). By contributing you agree that your
contributions are licensed under GPL-3.0 as well.
