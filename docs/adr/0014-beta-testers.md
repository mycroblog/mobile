# ADR-0014: 外部テスターをサイトで募り、承認した人だけを招待する

- Status: Accepted
- Date: 2026-12-24
- Deciders: @rosylilly
- Issue: #225

## Decision (決定)

外部の仕様は、どれも 2026-12-24 に確認した。

### 1. iOS は TestFlight、Android は Firebase App Distribution で配る

- iOS の外部テスターは TestFlight に入れる。Firebase で iOS に配るには端末を 1 台ずつ登録する必要があり、一般の募集に向かない。
- Android の外部テスターは Firebase App Distribution に入れる。Google Play の登録を待たずに始められる。
- 外部テスターのグループは、内部のグループと分ける。ビルドを外部に出すかどうかは、配布のたびに人が選ぶ。

制約は次のとおりである。

- TestFlight の外部テスターは 1 万人までで、外部に配る最初のビルドには Apple の審査が要る。同じバージョンの後のビルドでは、
  全面的な審査が省かれることがある ([Apple](https://developer.apple.com/help/app-store-connect/test-a-beta-version/invite-external-testers/))。
  ビルドの期限は 90 日である ([Apple](https://developer.apple.com/help/app-store-connect/test-a-beta-version/testflight-overview/))。
- Firebase のテスターはプロジェクト全体で 500 人、1 グループ 200 人までで、上限の引き上げは無料で申請できる。ビルドの期限は
  150 日である ([Firebase](https://firebase.google.com/docs/app-distribution/troubleshooting))。

### 2. 申請はサイトのフォームで受け、メールアドレスと OS だけを聞く

- フォームは紹介ページと同じホストに置き、同じ 8 言語で出す。スクリプトは使わない。
- OS は両方を選べる。申請は OS ごとに分けて扱い、承認も OS ごとに行う。
- 名前や使っているサーバーは聞かない。招待に要らないからである。
- 申請を受けてもメールは送らない。送ると、他人のアドレスを入れて迷惑メールを送らせる道具になる。アドレスが正しいかは、
  承認のあとに Apple か Firebase が送る招待に本人が応じることで確かめる。
- すでに申請のあるアドレスにも、初めてのアドレスにも、同じ答えを返す。誰が申請したかを外から調べられないようにするためである。
- 1 つのネットワークからの申請の数を制限する。

### 3. 承認は人が行い、招待は自動で行う

- 決定者だけが開ける管理ページで、申請ごとに承認か却下を選ぶ。
- 承認すると、その場で App Store Connect か Firebase の API を呼び、OS に合う外部テスターのグループに入れる。招待のメールは
  Apple か Firebase が送る。
- 招待に失敗した申請は、承認済みのまま理由とともに残し、もう一度送れるようにする。

### 4. 鍵は公開のサイトから離し、管理ページにだけ持たせる

- 管理ページは、サイトとも通知の中継サーバーとも別の Worker にする。サイトの Worker は申請を書き込むだけで、鍵を持たない。
- 外部テスターの招待に使う App Store Connect の鍵には App Manager 以上の役割が要る
  ([Apple](https://developer.apple.com/help/app-store-connect/test-a-beta-version/invite-external-testers/))。この役割はストアへの提出も
  できるので、漏れたときの被害が大きい。鍵は配布に使うものとは別に作り、片方だけを無効にできるようにする。
- Firebase には、テスターとグループの読み書きだけを許したサービスアカウントを使う。
- 管理ページは Cloudflare Access のログインで守る。Access の設定を誤っても開かないように、Worker も Access の署名を検証する
  ([Cloudflare](https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/))。
  承認と却下は、管理ページ自身から送られたものだけを受け付ける。

### 5. 申請は用が済んだら消す

- 招待が済んだ申請と、却下した申請は、その場で消す。
- 承認も却下もしていない申請は、90 日で消す。
- 招待した人のアドレスは、TestFlight と Firebase のテスターの一覧にだけ残る。本人が求めたら、そこから外す。
- 申請の控えを別に持たないので、却下した人がもう一度申請しても、前に却下したことは分からない。集める情報を減らすことを優先する。
- プライバシーポリシーは、フォームを開くのと同時に変える。

## 採らなかった案

- TestFlight の公開リンクと Firebase の招待リンクをサイトに載せる: 作るものがほとんどなく、メールアドレスも預からない。人を選べず、
  Firebase の 500 人の枠を誰でも埋められるので採らない。
- 外部のフォームのサービスで受ける: フォームはすぐできる。申請者の情報を預ける会社が増え、承認から招待までをつなぐ仕組みは
  結局要る。
- 承認を手元のコマンドで行う: 鍵を Cloudflare に置かずに済み、いちばん安全である。承認のたびに鍵を読める Mac の前にいる必要があり、
  申請した人を待たせる。
- 申請のときに確認のメールを送る: 打ち間違いと、なりすましを早く見つけられる。メールを送るサービスが増え、§2 の悪用の口にもなる。
- 最初から Google Play のクローズドテストで配る: 製品版と同じ入れ方になり、更新も自動で届く。Play Console の登録がまだ済んでいない。

## 見直す条件

- Google Play で配れるようになったとき。Android の外部テスターを、クローズドテストかオープンテストに移すかを決める。
- 申請が増えて、人が見きれなくなったとき。公開リンクに変えるかを決める。
- 迷惑な申請が、数の制限では収まらなくなったとき。
- App Store Connect の鍵の権限を、テスターの管理だけに絞れるようになったとき。§4 の分け方を見直す。
