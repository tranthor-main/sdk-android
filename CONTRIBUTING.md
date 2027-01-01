# Contributing

Thanks for helping. This file covers how to build, test and change the SDK.

## Setup

You need JDK 17, the Android SDK with `platforms;android-36`, `build-tools;36.1.0` and `platform-tools`, Node.js 22 or later (for the conformance mock server and the FCM sender script), and Python 3 (for the identity-token script and its tests). Point `ANDROID_HOME` at the Android SDK, or create a git-ignored `local.properties` with `sdk.dir`.

The emulator tests also need `emulator` and `system-images;android-36;google_apis_playstore;arm64-v8a`.

## Build and test

```sh
./gradlew build                  # assemble, lint, unit tests for the library modules, and the API check
scripts/test-unit.sh             # unit tests, API check, and the identity-token and FCM script tests
scripts/test-host.sh             # JVM conformance suite against the mock server
scripts/test-kotlin-compat.sh    # an app on Kotlin 2.0 (compat/kotlin-2.0) compiles against the published libraries
scripts/test-emulator.sh         # instrumented conformance suite on the tranthor-api36 emulator
scripts/test-emulator.sh --example   # plus the example app's UI tests
```

CI runs `./gradlew build`, the FCM script tests, the JVM conformance suite and the Kotlin 2.0 compile check. The emulator tests run locally only. To run one conformance scenario, set `CONFORMANCE_SCENARIO=retry-500-doubling` before `scripts/test-host.sh`. Maintainers: [docs/device-testing.md](docs/device-testing.md) is the runbook for trying the example app on an emulator or phone.

## Conformance suite

`conformance/` is a language-neutral test suite for the event protocol: a protocol document, scenario files, a JSON schema and a mock server. Scenarios, schema and server are copied unmodified from the suite's source, so do not change them here. One runner (`tranthor-sdk/src/conformance`) is compiled into both the JVM and the instrumented tests, and both read `conformance/` directly.

The JVM adapter declares every capability except lifecycle, because a plain JVM has no `ProcessLifecycleOwner`; the instrumented adapter declares every capability and drives a real Home press. Both declare `in-app` and drive the real in-app client with its own `HttpInAppTransport` (`InAppDriver.kt` in the shared runner, which reaches the client's internal test hooks through Kotlin friend paths set in `tranthor-sdk/build.gradle.kts`). Both declare `durable-queue`: an exhausted batch is kept, and delivery pauses (see `ExhaustionPause`). The identity timings (provider timeout and provider backoff) are internal `TranthorSDK.create` parameters, which both adapters use to run the identity scenarios in real time with scaled values.

## In-app screenshots

`tranthor-inapp/src/test/screenshots` holds reference images of the in-app renderer, drawn by Robolectric in `ScreenshotTest`. The images match only on the operating system they were recorded on (macOS; at most 0.5% of the pixels may differ), so the comparison is opt-in and CI does not run it: without the property below these tests are skipped.

```sh
./gradlew :tranthor-inapp:testDebugUnitTest -Ptranthor.screenshots=verify   # compare with the reference images
./gradlew :tranthor-inapp:testDebugUnitTest -Ptranthor.screenshots=record   # write them again
```

After a deliberate change to how something looks, record, look at every image that changed, and commit them with the change.

## HTML message tests

`InAppHtmlViewDeviceTest` checks HTML messages in a real web view. CI does not run it, so run it on an emulator or device after changing how they are drawn:

```sh
./gradlew :tranthor-inapp:connectedDebugAndroidTest
```

## Kotlin versions

Apps on Kotlin 2.0 and newer must be able to use the libraries, whatever Kotlin builds them. The root `build.gradle.kts` sets the library modules' `apiVersion` and `languageVersion` to 2.0 and asks for kotlin-stdlib 2.0.21; dependencies the libraries expose (such as `kotlinx-coroutines`) must be readable by Kotlin 2.0 too. `scripts/test-kotlin-compat.sh` fails when one is not.

## Public API

The library modules use Kotlin explicit API mode and track their public surface in each module's `api` folder. `./gradlew apiCheck` fails when the surface changes. After an intentional change, run `./gradlew apiDump` and commit the updated `.api` files. Plumbing between the modules carries `@InternalTranthorApi`; apps should not use it.

## Releasing

The version lives in `gradle.properties` (`VERSION_NAME`) and is also reported in each event's library context. `./gradlew publishToMavenLocal` publishes the library modules, unsigned, to your local Maven repository for testing.

To publish a release to Maven Central, a maintainer tags the release commit with the version and starts the "Publish to Maven Central" workflow with that tag. It uploads every library module, signed, with their sources and javadoc jars; the upload is then released from the Central Portal. The workflow reads the Central Portal token and the signing key from repository secrets.

## Pull requests

Keep a change focused, add a test for new behaviour, and make sure the checks above pass. Do not commit write keys, Firebase service-account files or `google-services.json`; the example reads optional Firebase options from `local.properties`. Add a line to [CHANGELOG.md](CHANGELOG.md) for user-visible changes.
