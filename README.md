# Robuzz

English | [繁體中文](README.zh-TW.md)

Your phone's vibration motor can talk. Robuzz plays speech and music on the **vibration motor only**, through Android's haptic audio channel. The speaker stays silent.

Inspired by [os6/nospeaker](https://github.com/os6/nospeaker), which does the same with a MacBook trackpad.

## What it does

- **Speak**: type text and the motor says it (Android text-to-speech). Laying the phone on a table usually makes it clearer.
- **Whisper**: hold the middle of the phone's back against your ear, like a phone call. Speech plays at a much lower level, so people next to you can barely hear it.
- **Music**: built-in public-domain tunes (Für Elise, Canon in D, Jasmine Flower and more), or your own audio file (common formats such as MP3, M4A, FLAC, WAV and OGG). You can also share an audio file to Robuzz from another app.
- **Play**: a touch instrument from C6: pentatonic up to A7 (any keys sound good together) or C major up to B7 (adds F and B for tunes). Use several fingers at once, or slide up on a key for vibrato.
- **Lab**: frequency sweep, test tone, speech engine choice, playback mode, and a phone report.

On first launch Robuzz asks you to play a one-second test beep on the motor and tell it whether you heard it.

## Install

Download `robuzz-<version>.apk` from [Releases](https://github.com/ttwns/Robuzz/releases) and open it on your phone. The first time, Android asks you to allow your browser or file manager to install apps. Needs Android 10 or later.

## Does my phone work?

It depends mostly on the phone maker: the maker has to let apps send audio to the vibration motor (**audio-coupled haptics**). Robuzz checks whether Android reports this (`AudioManager.isHapticPlaybackSupported()`) and tells you if it doesn't. If it does, the test beep shows whether you can actually hear the motor.

Tested so far:

| Phone | Result |
|---|---|
| OPPO Find N5 (ColorOS) | Works: speech is clearly understandable |

Many phones probably don't support it yet. We won't know which ones until people try.

**Tell us whether Robuzz works on your phone**, either way: Lab → Phone report. The report contains the Robuzz version, phone maker, model and device code name, Android version, chip, whether the haptic channel is supported, whether you heard the test beep, the motor's amplitude control and resonant frequency when Android provides them, and the playback setting. No serial number or other ID. You can copy it, or tap Open GitHub issue: that opens GitHub in your browser with the report filled in, and nothing is posted until you submit it.

## Troubleshooting

- **You hear the test beep but Speak is silent**: open Lab and pick another speech engine, or install the voice data when Robuzz asks for it.
- **Only the first second plays, or it is too quiet**: on the Find N5, at media volume 0 you may hear only about the first second, because the media sound is muted with its haptics, and each kind of sound gets its own vibration strength. Other phones may differ. Auto mode switches to the alarm sound at media volume 0 (the assistant sound if the alarm volume is 0 too); in Lab → Playback you can try Media, Assistant or Alarm.
- **Can't update the app**: an APK signed with a different key can't replace the installed one. Uninstall Robuzz first (this deletes its settings).

## How it works

Android can play an audio stream with an extra haptic channel; the phone sends that channel to the vibration motor. Robuzz opens an `AudioTrack` with left, right and haptic channels, unmutes the haptic channel (`AudioAttributes.Builder.setHapticChannelsMuted(false)`) and leaves left and right silent.

On the Find N5, the motor is weak and distorted below about 650 Hz and strong and clean from about 1 kHz up to at least 10 kHz. So Robuzz:

- high-passes speech, boosts around 3 kHz and compresses it (the default "Loud" mode); "Clear" is processed more lightly;
- moves the built-in tunes up whole octaves so every note sits in the motor's clear range;
- plays unfiltered speech only in Whisper mode, at a low level.

It only uses public Android APIs plus one AOSP constant (`CHANNEL_OUT_HAPTIC_A = 0x20000000`, hidden in the SDK). No vendor SDK.

## Motor safety

The risks for the motor are the moving mass hitting its end stops (loud low frequencies: you hear a harsh buzz) and the coil heating up during long playback at high level. Robuzz filters out low frequencies in speech and music, plays Whisper at a low level, limits text to 1,000 characters and stops speech and music after 5 minutes. Speak and Music still play at full level, so keep sessions short. If you hear clicking or the phone gets warm, stop.

## Privacy

Robuzz has no internet permission; it only asks for `VIBRATE`. It doesn't collect or send anything itself. Your settings, the last text you typed and the last music file you picked stay on the phone and are left out of Android cloud backups (moving to a new phone may still copy them, depending on the maker). Text you speak goes to the speech engine you choose, which may be an online one. The phone report leaves the phone only if you copy it or open the GitHub link.

## Build from source

No Gradle: `build.sh` runs `aapt2`, `javac`, `d8`, `zip`, `zipalign` and `apksigner` directly.

Needs JDK 17, the Android SDK (platform 35, build-tools 35.0.1), and `adb` on your `PATH` to install.

```sh
./build.sh                 # build and install with adb
./build.sh --no-install    # build only
```

Output: `out/robuzz-<version>.apk`. Default paths are for macOS with Homebrew; override them with environment variables:

| Variable | Default |
|---|---|
| `JDK` | `/opt/homebrew/opt/openjdk@17` |
| `ANDROID_SDK` | `~/Library/Android/sdk` |
| `ROBUZZ_KS` | `~/keys/robuzz.jks` (release keystore, key alias `robuzz`) |
| `ROBUZZ_KS_PASS` | `~/keys/robuzz.pass` (file with the keystore password) |

Without the release keystore the APK is signed with the Android debug key (`~/.android/debug.keystore`, created by Android Studio) and named `robuzz-<version>-debug.apk`. It can't update a release install, or the other way round: uninstall first.

## Credits

- [os6/nospeaker](https://github.com/os6/nospeaker): the idea of using haptics hardware as a speaker.
- [bbbomb0/BoneConductionMusic](https://github.com/bbbomb0/BoneConductionMusic), [Hong-agent/audio-coupled-haptics](https://github.com/Hong-agent/audio-coupled-haptics) and [4zyz4/GKME](https://github.com/4zyz4/GKME/tree/master/docs/richtap): related work on audio-coupled haptics.
- Fonts: [Doto](https://github.com/oliverlalan/Doto) and [Space Mono](https://github.com/googlefonts/spacemono), SIL Open Font License (`assets/fonts/`).

## License

[MIT](LICENSE). The fonts keep their own license (OFL).
