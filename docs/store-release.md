# ストアでの公開

App Store と Google Play で公開し、更新する手順です。Google Play と App Store の決まりは、2026-12-23 に各リンク先で確かめました。
**［要決定］** は、decider の答えがまだない項目です。

## 何がどこにあるか

| もの | 場所 |
| --- | --- |
| App Store の文言 | `fastlane/metadata/<言語>/` |
| Google Play の文言 | `fastlane/metadata/android/<言語>/` |
| Google Play のアイコンとフィーチャー グラフィック | `fastlane/metadata/android/<言語>/images/` |
| スクリーンショットの場面、文章、絵 | `tools/shots/` |
| スクリーンショットに写すサーバーの答え | `shared/fixtures/store/` |
| 審査担当者への説明 (英語) | `fastlane/review/` |
| 訳語 | `shared/glossary/` |
| 審査の連絡先 (氏名、電話) と審査用アカウントのパスワード | iOS は Secret Manager の `mobile-ios-review-*`、Android は Play Console だけ。リポジトリ、Issue、チャットには書かない |

公開する問い合わせ先は `hello@mycroblog.dev` と、[mycroblog/my の Discussions](https://github.com/mycroblog/my/discussions) です。
このリポジトリの Issue は案内しません。

文言は 8 言語を同じ PR で変えます。スペイン語は、中南米向けの `es-MX` (App Store) と `android/es-419` (Google Play) にも
同じものを置きます。言語の抜けと文字数は `node --test scripts/check/store-listing.test.mjs` が調べ、
`scripts/kit check` にも含まれます。App Store の著作権表示は `fastlane/metadata/copyright.txt` です。

文言を送るコマンドは、審査には出しません。iOS の鍵は fastlane が Secret Manager から読み、Google へのログインが要るときはブラウザーを開きます。
Android は、Google Play のサービスアカウントの JSON の場所を `PLAY_SERVICE_ACCOUNT_PATH` に入れておきます
([CONTRIBUTING.md](../CONTRIBUTING.md) の「Distribute an internal beta」)。

```bash
bundle exec fastlane ios listing
bundle exec fastlane android listing
```

- iOS は、`project.yml` の `MARKETING_VERSION` の版に書き込みます。その版が App Store Connect になければ作ります。
- Google Play で公開したあとは、送った文言が Google の審査に自動で回ります。反映の時期を選ぶには、Play Console の
  「公開の管理」 (Managed publishing) を有効にしておきます。
- iOS の審査の連絡先、ログイン情報、説明は、審査に出すときに `ios submit` が送ります。TestFlight の外部テスト用の審査には、**Beta** の `external` が
  同じものを送ります。Google Play の説明は、管理画面に貼り付けます。
- `review_information` フォルダーは作りません。fastlane がそこから送ると、
  パスワードがない場合に「ログインは不要」と上書きするためです。

## スクリーンショット

撮り直すのは、初めて公開する前と、写っている画面の見た目や言語が変わった版を出す前だけです。毎回は要りません。
写る場面は、ホーム、投稿と返信、ボイスルーム、イベント、通知、プロフィールの 6 つです。

アプリは、録画しておいたサーバーの答え (`shared/fixtures/store/`) を読み、目的の画面を直接開きます。サーバーもサインインも、画面をたどる操作も
ありません。録画にない答えをアプリが求めると、その名前を示して失敗します。この仕組みはデバッグ用のビルドとテストにだけ入り、配布するアプリには入りません。

撮影はすべて手元で行います。GitHub Actions は使いません。

1. 画像を作る。どちらも全部の言語、端末、場面をまとめて作り、`deliver` と `supply` が読む `fastlane/` のフォルダーに置く。これらのフォルダーは
   Git に入らない。

   ```bash
   task android:shots   # どのパソコンでもよい。エミュレーターは使わない
   task ios:shots       # Mac だけ。アプリをビルドし、シミュレーターで順に開いて撮る
   ```

   iOS で 1 つの端末だけ撮り直すときは `task ios:shots DEVICES=ipad-13` (ほかに `iphone-69`、`iphone-63`、
   `duo-inner`、`duo-outer`。いくつかは空白で区切って引用符で囲む)。
   場面が開かないと失敗し、理由を表示する。そのとき画面に出ていたものは `app/ios/build/test/shots-<端末>/` に残る。
   場面が開くことは、Android ではふだんのテストも確かめる。iOS のふだんのテストが確かめるのは、録画を読めることだけ。
2. 1 枚も欠けていないことを確かめる。

   ```bash
   node tools/shots/check.mjs fastlane both   # または ios、android
   ```

3. 全部の画像に目を通す。文字の欠け、読み込み中の画像、英語のままの表示がないかを見る。
4. ストアに送る。文言と同じ鍵を使い、審査には出さない。管理画面の画像は、送ったものに置き換わる。

   ```bash
   bundle exec fastlane ios images
   bundle exec fastlane android images   # アイコンとフィーチャー グラフィックも送る
   ```

5. アプリの紹介ページ (`mobile.mycroblog.dev`) に載せる縮小版を作り直してコミットし、`site/` をデプロイする。iPhone 6.9 インチの画像から作る。

   ```bash
   node tools/shots/site.mjs   # cwebp が要る (brew install webp)
   ```

端末は、iPhone 6.9 インチ (1320×2868)、iPhone 6.3 インチ (1206×2622)、iPhone Duo の内側 (2853×2007) と外側 (1398×2034)、
iPad 13 インチ (2064×2752)、Android のスマートフォン (1080×1920)、7 インチ (1200×1920)、10 インチ (1600×2560) です。

iPhone Duo の画像があると、App Store の製品ページに Duo 向けの印が付きます。2027 年 4 月からは、iOS 27.1 以降の SDK で作ったアプリに
[必須です](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/) (2026-12-23 に確認)。両方の画面が 1 つの組に入り、組の上限は 10 枚なので、内側で
6 場面、外側で 4 場面を撮ります。テストから Duo を開閉できるのは
[Xcode 27.3](https://developer.apple.com/documentation/xcode-release-notes/xcode-27_3-release-notes) からなので、Duo を撮るには 27.3 以降と、iOS 27.3 以降のシミュレーター (`xcodebuild -downloadPlatform iOS`) が要ります。
それより古い iOS で作られた `mycroblog-shots-duo-*` のシミュレーターは、`xcrun simctl delete` で消すと新しい iOS で作り直されます。ほかの端末は 27.2 でも撮れます。

写っている人、投稿、部屋、イベント、絵は、このために作ったもので、公開してかまいません。文章は `tools/shots/content/` を
8 言語そろえて直し、`MY_BINARY=$(scripts/my.sh binary) node tools/shots/record.mjs` で録画し直します (サーバーのソース `../my` が必要)。絵やロゴを変えたら `node tools/shots/render.mjs` で PNG を作り直します (Chrome が必要)。

## 初めての公開

### 1. 先に終わらせること

1. プライバシーポリシー、利用規約、子どもの安全に関する基準を公開し、アプリからリンクする (#176)。
2. 審査で止まる技術的な点を直す (#179)。
3. スクリーンショットを撮る (上の「スクリーンショット」)。
4. 版の番号を確かめる。最初の版は `1.0.0`。`app/ios/project.yml` の 3 か所と `app/and/app/build.gradle.kts` を同じ値にする。
5. `rc.mycroblog.dev` に審査用アカウントを用意する。
   - App Store は `ios-reviewer@mycroblog.dev`、Google Play は `android-reviewer@mycroblog.dev`。
   - iOS の氏名、電話、パスワードを Secret Manager に入れる。電話は `+81` から始める。自分の端末で実行し、入力した値は画面に出ない。

     ```bash
     bash -c 'for name in first-name last-name phone password; do
       read -rsp "$name: " value; echo
       printf %s "$value" | gcloud secrets versions add "mobile-ios-review-$name" --project=mycroblog --data-file=-
     done'
     ```

   - 2 段階認証は使わない。審査中はサーバーを止めず、見てもらう投稿、ボイスルーム、イベントを入れておく。

### 2. App Store

1. App Store Connect でアプリを作る。名前は `mycroblog`、主言語は英語 (アメリカ)、バンドル ID は `dev.mycroblog.app`。
   TestFlight のために作成済みなら、そのまま使う。名前が使われていれば、`name.txt` を変える。
2. **Beta** を `ios`、`both` で実行し、TestFlight で最終確認をする。
3. `bundle exec fastlane ios listing` で文言を送る。
4. `bundle exec fastlane ios images` でスクリーンショットを送り、下の「App Store Connect で答えること」を埋める。
5. 審査に出す。

   ```bash
   BETA_BUILD_NUMBER=<TestFlight のビルド番号> bundle exec fastlane ios submit
   ```

6. 承認されたら、App Store Connect で「このバージョンをリリース」を押す。自動では公開しない。

### 3. Google Play

アカウントは個人で、2023-11-13 より後に作られています。そのため、製品版の公開を申請するには、
[12 人以上が 14 日間続けて参加するクローズドテスト](https://support.google.com/googleplay/android-developer/answer/14151465)が必要です。
Firebase のテスターと内部テストは、この人数に入りません。

1. Play Console でアプリ `mycroblog` を作る。既定の言語は英語 (アメリカ)、種類はアプリ、無料。
2. **Beta** を `android`、`none` で実行し、できた AAB を内部テストに手で上げる。最初の 1 回だけ、API からは上げられない。
3. Play App Signing の証明書の SHA-256 を `site/worker.mjs` の assetlinks に足し、`site/` をデプロイする。これがないと、
   Google Play から入れたアプリでログインできない。
4. サービスアカウントに権限を与える。以後の **Beta** は `store` を使える。
5. 下の「Play Console で答えること」を埋め、`bundle exec fastlane android listing` で文言、`bundle exec fastlane android images` で画像を送る。
6. クローズドテストのトラックに出す。最初のリリースは Play Console から作る。

   ```bash
   BETA_BUILD_NUMBER=<ビルド番号> bundle exec fastlane android submit track:alpha
   ```

7. テスターに参加用のリンクを送る。12 人を割ると条件を満たさなくなるので、15〜20 人を集める。期間中は意見を集め、
   直した点を書き留める。次の申請で聞かれる。
8. 14 日後、ダッシュボードから製品版へのアクセスを申請する。
9. 認められたら `track:production` で出す。

### 4. 公開したあと

1. ストアのアドレスを `site/page.mjs` の `STORES` に入れ、`site/` をデプロイする。
2. ストアから入れたアプリで、ログイン、通知、ボイスルームを確かめる。

## 更新

1. 版の番号を上げ、`release_notes.txt` と `changelogs/default.txt` を 8 言語で書き換える。
2. 写っている画面の見た目が変わっていれば、スクリーンショットを撮り直して送る。
3. **Beta** を `ios` は `both`、`android` は `store` で実行し、確認する。`both` は 1 回のビルドを Firebase と TestFlight の両方に送る。
4. iOS は `ios listing`、`ios submit` の順に実行する。承認後にリリースを押す。
5. Android は、文言が変わっていれば `android listing`、続けて `android submit track:production` を実行する。
6. 集めるデータ、権限、外部サービス、課金が変わったときは、下の申告とプライバシーポリシーも直す。

## App Store Connect で答えること

| 項目 | 案 |
| --- | --- |
| カテゴリ | ソーシャルネットワーキング (`primary_category.txt` から文言と一緒に送る) |
| 価格 | 無料。App 内課金なし |
| 配信する国 | 中国本土を除く。CallKit を使うアプリは中国本土で却下される。フランスは暗号の申告が別に要るので、最初の版では外す |
| 著作権 | `2026 mycroblog team` (`copyright.txt` から文言と一緒に送る) |
| 年齢制限 | ユーザー生成コンテンツ、ソーシャルメディア、メッセージは「はい」。広告、ギャンブルは「いいえ」。アプリ内でウェブページを開くので、無制限のウェブアクセスは「はい」(16+) |
| コンテンツの権利 | 第三者のコンテンツを表示する。表示に必要な権利がある |
| App のプライバシー | 「デバイス ID」 (プッシュトークン) を、アプリの機能のために収集。個人とは結び付けず、追跡にも使わない。mycroblog プロジェクトが運営するサーバーを一般に開くなら、そのサーバーに保存するものも加える［要決定］ |
| 暗号 | 独自の暗号はなく、標準の暗号だけを使う。OS に含まれない実装 (WebRTC) も使う。申告が要らないという答えはビルドに入っている。フランスで出すときは変える (`app/ios/project.yml` の `ITSAppUsesNonExemptEncryption`) |
| EU の事業者 (トレーダー) の申告 | トレーダーではない |
| 審査の連絡先 | `ios submit` が送る。メールは `hello@mycroblog.dev` |
| ログイン情報 | `ios submit` が送る。`ios-reviewer@mycroblog.dev`。サーバー名は説明文に書いてある |
| メモ | `ios submit` が `fastlane/review/app-store.txt` を送る |

## Play Console で答えること

| 項目 | 案 |
| --- | --- |
| プライバシーポリシー | `https://mobile.mycroblog.dev/privacy` |
| アプリへのアクセス | 一部の機能にログインが必要。`android-reviewer@mycroblog.dev` と `fastlane/review/google-play.txt` |
| 広告 | なし。広告 ID も使わない |
| コンテンツのレーティング | ソーシャル。利用者どうしがやりとりし、内容を共有する。通報、ブロック、モデレーションがある。位置情報は共有しない。連絡先は `hello@mycroblog.dev` |
| 対象年齢 | 18 歳以上だけを選ぶ |
| 子どもの安全 | `https://mobile.mycroblog.dev/child-safety`。連絡先は `ops@mycroblog.dev`。アプリ内で通報できる |
| データの削除 | アカウントの削除は `https://mobile.mycroblog.dev/en/#delete-account` |
| ニュース、行政、金融、健康 | いずれも該当しない |
| カテゴリ | ソーシャルネットワーク |
| 連絡先 | `hello@mycroblog.dev`、`https://mobile.mycroblog.dev/` |
| EU などの事業者の申告 | トレーダーではない |

### データ セーフティ

Google の「収集」は、[端末の外へ送ること](https://support.google.com/googleplay/android-developer/answer/10787469)を指し、Apple より広くなります。
お使いのサーバーに送るものも入れます。どれも通信は暗号化され、削除を依頼できます。目的はアプリの機能とアカウントの管理です。

| 種類 | 内容 | 任意か |
| --- | --- | --- |
| 個人情報 | 名前、ユーザー ID、プロフィール | 任意 (ログインしなくても読める) |
| メッセージ | ダイレクトメッセージ | 任意 |
| 写真と動画、音声 | 投稿する写真と動画、ボイスルームの声 | 任意 |
| アプリのアクティビティ | 投稿、リアクション、検索など | 任意 |
| カレンダー | 集めない (OS のカレンダーを開くだけ) | — |
| デバイスまたはその他の ID | プッシュトークン、Firebase のインストール ID | 任意 |

「共有」は、利用者が自分で選んだサーバーに送る操作なので「なし」とする案です［要決定］。

### フォアグラウンド サービス

| 種類 | 説明 |
| --- | --- |
| `microphone` | ボイスルームで、マイクをオンにしている間、ほかのアプリを使っていても声を送る |
| `mediaPlayback` | ボイスルームで、ほかのアプリを使っていても、ほかの参加者の声を流す |

どちらも、部屋に入り、マイクをオンにし、別のアプリに移っても続く様子を撮った動画のリンクが必要です。動画はまだありません。
