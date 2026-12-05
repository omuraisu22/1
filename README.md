# ワンタップ鯖 (MCOneTap)

Android スマホ単体で Minecraft Java版サーバーを立てるアプリ。

## 使い方
1. `MCOneTap.apk` をスマホに入れる（「提供元不明のアプリ」を許可）
2. 「Minecraft EULA に同意する」にチェック（長押しでEULAを表示）
3. 緑の「起動」ボタンをタップ → 以降は毎回ワンタップ
   - 初回のみ Java(TermuxのOpenJDK 25、約110MB) とサーバー本体を自動ダウンロード（Wi-Fi推奨、空き容量400MB程度必要）
4. 「稼働中」になったら表示された IP に、同じ Wi-Fi の PC から接続

- 停止: 赤ボタン or 通知の「停止」（ワールドは自動保存）
- コマンド: 下の欄に `op 名前` などを入力
- 詳細設定: 停止中に起動ボタンを長押し（Java再取得 / JRE URL手動指定 / ワールド初期化）
- ワールド等の保存先: `Android/data/com.onetap.mcserver/files/server/`

## ビルド
```
./gradlew assembleDebug
```
※ targetSdk 28 にしているのは、Android 10 以降でアプリ内に展開した Java を実行するため（Playストアには出せません。直接インストール用）。

## 仕組み
- Java: Termux の OpenJDK 25 (Android/bionic 向けビルド) と依存ライブラリを初回起動時にダウンロード
- 起動: `native/launcher.c` (jniLibs に `libjavalauncher.so` として同梱) が `libjli.so` の `JLI_Launch` を呼ぶ
- サーバー本体: PaperMC Fill API (v3) → 旧 v2 API → Mojang 公式 (Vanilla) の順に取得

## ネイティブランチャーの再ビルド
```
NDK=$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin
$NDK/aarch64-linux-android26-clang -O2 -fPIE -pie -o app/src/main/jniLibs/arm64-v8a/libjavalauncher.so native/launcher.c -ldl
```

## リリース
`v` で始まるタグを push すると GitHub Actions が APK をビルドして Releases に公開します。
```
git tag v0.7 && git push origin v0.7
```
署名は `app/signing/onetap-debug.keystore`（テスト用の鍵）で固定しているので、どのバージョンからでも上書きインストールできます。
