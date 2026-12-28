# G1 Translate

Android app that listens with the phone's microphone, translates on the phone, and shows it on Even Realities G1 glasses. No internet needed after the first setup.

## How it works

- `core`: plain Kotlin, tested without a phone. Splits speech at pauses, runs recognition, keeps live text steady, lays out lines and builds the Bluetooth messages.
- `app`: Android screen, background service, Bluetooth, and the one-time model download.

`CaptionSource` in `core` is the place to add another engine, such as an online service.

## Languages

The speech model hears 25 languages and has no setting for one. `tools/languages.py` makes the files that hold it to the chosen language. Translation covers more languages, each a download of about 30 MB, and the app offers those whose letters the font of the G1 has.

## Build

Needs JDK 17 or newer, the Android SDK (platform 36), Gradle 8.14 and `sherpa-onnx-2.0.4.aar` from the [sherpa-onnx 2.0.4 release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4) in `app/libs`.

    gradle :core:test :app:testReleaseUnitTest
    gradle :app:assembleRelease

Signing needs `g1translate.keystore` and `signing.properties` in this folder. Neither belongs in the repository. Without them the build uses a debug key and won't install over a released version.

## Release

Raise `versionCode` and `versionName` in `gradle.properties`, then run `./make-update.sh`. It puts the APK and `update.json` in `dist`. Replace the `apk` branch with a single commit that holds those two files, and the app offers the new version. GitHub can take about five minutes to show it.

To try recordings (16 kHz mono WAV) on a Linux computer, unpack the speech model and the sherpa-onnx `linux-x64-jni` release, then:

    gradle -PcoreOnly :core:tryRecordings -PsherpaLib=<lib folder> -PrunArgs="<model folder> <repo>/app/src/main/assets/silero_vad.onnx 4 live <file.wav>"

## Credits

- Speech recognition: NVIDIA Parakeet TDT 0.6B v3 (CC-BY-4.0), run with sherpa-onnx (Apache-2.0)
- Speech detection: Silero VAD (MIT)
- Preference for the chosen language: word frequencies from [wordfreq](https://github.com/rspeer/wordfreq) (CC BY-SA 4.0), which also covers the files in `app/src/main/assets/languages`
- Translation: Google ML Kit
- Glasses protocol: Even Realities EvenDemoApp; font widths: MentraOS (Apache-2.0)
