# Robuzz

[English](README.md) | 繁體中文

手機的振動馬達也能說話。Robuzz 透過 Android 的觸覺音訊通道，**只用振動馬達**播放語音和音樂，喇叭完全不出聲。

靈感來自 [os6/nospeaker](https://github.com/os6/nospeaker)，它用 MacBook 的觸控板做到同樣的事。

## 功能

- **說話**：輸入文字，馬達用語音念出來（Android 文字轉語音）。把手機平放在桌上，通常會更清楚。
- **悄悄話**：像接電話一樣，把手機背面中央貼在耳朵上。語音會用很低的音量播放，旁邊的人幾乎聽不到。
- **音樂**：內建公版曲目（給愛麗絲、卡農、茉莉花等），也可以播自己的音樂檔（MP3、M4A、FLAC、WAV、OGG 等常見格式）。也能從其他 App 把音樂檔分享給 Robuzz。
- **樂器**：從 C6 開始的觸控樂器，可以切換五聲音階（到 A7，怎麼按都好聽）或 C 大調（到 B7，多了 F 和 B，可以彈曲子）。可以多指同時按，也可以在琴鍵上往上滑加入顫音。
- **實驗室**：掃頻、測試音、選擇語音引擎、播放方式，以及機型報告。

第一次開啟時，Robuzz 會請你讓馬達播一秒測試音，再告訴它有沒有聽到。

## 安裝

到 [Releases](https://github.com/ttwns/Robuzz/releases) 下載 `robuzz-<版本>.apk`，在手機上打開它。第一次安裝時，Android 會要求你允許瀏覽器或檔案管理員安裝 App。需要 Android 10 以上。

## 我的手機支援嗎？

主要看手機廠商：廠商必須開放 App 把音訊送到振動馬達（**音訊耦合觸覺回饋**，audio-coupled haptics）。Robuzz 會檢查系統是否回報支援（`AudioManager.isHapticPlaybackSupported()`），不支援時會直接告訴你。如果支援，可以用測試音確認實際聽不聽得到馬達的聲音。

目前實測過：

| 手機 | 結果 |
|---|---|
| OPPO Find N5（ColorOS） | 可用：語音清楚聽得懂 |

很多手機可能還不支援。哪些可以、哪些不行，要等大家試過才知道。

**歡迎回報 Robuzz 在你手機上能不能用**，結果好壞都有幫助：實驗室 → 機型報告。報告內容有 Robuzz 版本、手機廠牌、型號和機型代號、Android 版本、晶片、是否支援觸覺聲道、有沒有聽到測試音，系統有提供時的馬達振幅控制和共振頻率，以及播放方式設定。不含序號或其他識別碼。你可以複製報告，或點「開 GitHub issue」：瀏覽器會打開 GitHub 並預先填好報告，要你按下送出才會發布。

## 疑難排解

- **聽得到測試音，但說話沒有聲音**：到實驗室換一個語音引擎，或在 Robuzz 提示時安裝語音資料。
- **只播了第一秒，或聲音太小**：在 Find N5 上，媒體音量是 0 時，媒體聲音會連同觸覺一起被靜音，可能只聽得到開頭大約一秒；而且每一類聲音的振動強度也不同。其他手機可能不一樣。「自動」模式在媒體音量 0 時會改用鬧鐘（鬧鐘音量也是 0 時改用語音助理）；也可以到實驗室 → PLAYBACK（播放方式），試試媒體、語音助理或鬧鐘。
- **無法更新 App**：用不同金鑰簽署的 APK 無法覆蓋已安裝的版本。請先解除安裝 Robuzz（設定會一併清除）。

## 運作原理

Android 可以播放帶有額外觸覺聲道的音訊串流，手機會把這個聲道送到振動馬達。Robuzz 開一個包含左、右和觸覺聲道的 `AudioTrack`，把觸覺聲道取消靜音（`AudioAttributes.Builder.setHapticChannelsMuted(false)`），左右聲道保持無聲。

在 Find N5 上，馬達在約 650 Hz 以下聲音弱而且失真，從約 1 kHz 到至少 10 kHz 都很強也很乾淨。所以 Robuzz：

- 對語音做高通濾波、加強 3 kHz 附近並壓縮（預設的「大聲」模式）；「清晰」模式的處理較輕；
- 把內建曲目整個升高幾個八度，讓每個音都落在馬達清楚的範圍；
- 只有在悄悄話模式才播放未濾波的語音，而且音量很低。

只用公開的 Android API，加上一個 AOSP 常數（`CHANNEL_OUT_HAPTIC_A = 0x20000000`，在 SDK 裡是隱藏的）。沒有用任何廠商的 SDK。

## 馬達安全

馬達的風險在於可動質量撞到行程極限（大聲的低頻：你會聽到刺耳的嗡嗡聲），以及長時間高音量播放時線圈發熱。Robuzz 會濾掉語音和音樂的低頻，悄悄話用低音量播放，文字最多 1000 字，語音和音樂播放 5 分鐘後會自動停止。說話和音樂仍是全音量播放，所以每次不要播太久。如果聽到喀喀聲或手機變熱，就先停下來。

## 隱私

Robuzz 沒有網路權限，只要求 `VIBRATE`（振動）權限。它本身不收集也不傳送任何資料。你的設定、最後輸入的文字和最後選的音樂檔只存在手機上，也不會被 Android 備份到雲端（換新手機時的資料搬移可能還是會帶過去，要看廠商）。要念的文字會交給你選的語音引擎處理，引擎可能是線上的。機型報告只有在你複製它或打開 GitHub 連結時才會離開手機。

## 從原始碼建置

不用 Gradle：`build.sh` 直接執行 `aapt2`、`javac`、`d8`、`zip`、`zipalign` 和 `apksigner`。

需要 JDK 17、Android SDK（platform 35、build-tools 35.0.1），要安裝到手機還需要 `PATH` 裡有 `adb`。

```sh
./build.sh                 # 建置並用 adb 安裝
./build.sh --no-install    # 只建置
```

輸出：`out/robuzz-<版本>.apk`。預設路徑以使用 Homebrew 的 macOS 環境為準，可以用環境變數覆寫：

| 變數 | 預設值 |
|---|---|
| `JDK` | `/opt/homebrew/opt/openjdk@17` |
| `ANDROID_SDK` | `~/Library/Android/sdk` |
| `ROBUZZ_KS` | `~/keys/robuzz.jks`（正式版 keystore，金鑰別名 `robuzz`） |
| `ROBUZZ_KS_PASS` | `~/keys/robuzz.pass`（存放 keystore 密碼的檔案） |

沒有正式版 keystore 時，APK 會用 Android 的 debug 金鑰（`~/.android/debug.keystore`，由 Android Studio 建立）簽署，檔名是 `robuzz-<版本>-debug.apk`。它無法更新已安裝的正式版，反過來也一樣，要先解除安裝。

## 致謝

- [os6/nospeaker](https://github.com/os6/nospeaker)：把觸覺硬體當喇叭用的點子。
- [bbbomb0/BoneConductionMusic](https://github.com/bbbomb0/BoneConductionMusic)、[Hong-agent/audio-coupled-haptics](https://github.com/Hong-agent/audio-coupled-haptics) 和 [4zyz4/GKME](https://github.com/4zyz4/GKME/tree/master/docs/richtap)：音訊耦合觸覺回饋的相關專案。
- 字型：[Doto](https://github.com/oliverlalan/Doto) 和 [Space Mono](https://github.com/googlefonts/spacemono)，SIL Open Font License（`assets/fonts/`）。

## 授權

[MIT](LICENSE)。字型維持各自的授權（OFL）。
