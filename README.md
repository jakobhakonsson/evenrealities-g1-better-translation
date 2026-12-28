# G1 Translate

This is an app I vibe coded to improve the Even Realities G1 translation capabilities. Currently, only the G2 allows using the phone's microphone to capture audio. This app brings that functionality to G1.

Put your phone near whoever is talking, and the translation shows up on your glasses while they speak. You also get the original and the translation on your phone.

**The good stuff**
- Listens to 25 European languages and translates into 41.
- Runs on your phone. Once you've downloaded your languages, you don't need internet, and what people say isn't sent to an online service.
- Keeps going with the screen off.

**The not so good stuff**
- It likes one person talking at a time. A noisy dinner table will confuse it.
- Some languages work a lot better than others.
- It's a hobby project, not made or supported by Even Realities, so expect some rough edges.

**Try it**

You need G1 glasses and a phone with Android 13 or newer, with about 1.3 GB free for the setup. Download the APK from the [`apk` branch](https://github.com/jakobhakonsson/evenrealities-g1-better-translation/tree/apk) and open it on your phone. After that, the app tells you when there's a new version.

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
