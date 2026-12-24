// The privacy policy, the terms and the child safety standards of the apps, in English and Japanese. What they say of
// the data follows the code of app/ and relay/: a change there that stores or sends something else changes them too.
import { HOST, STYLE, html, link } from "./page.mjs";
import { CONTACT } from "./texts.mjs";

export const SAFETY = "ops@mycroblog.dev";
/** The day of the last change to the texts. */
const UPDATED = "2026-12-24";

/** Each section is a heading and its parts: a text is a paragraph, an array is a list. */
const documents = {
  en: {
    name: "English",
    updated: "Last changed on",
    pages: {
      privacy: {
        title: "Privacy policy",
        lead: "This policy is about the mycroblog app for iPhone, iPad and Android, the notification relay that delivers its notifications, and this website. The mycroblog project publishes them.",
        sections: [
          ["In short", [
            "The app has no ads, no tracking and no analytics, and sends us no crash reports.",
            "Your account and what you post are on the server that you choose. The app talks with it directly, and not through us.",
            "We hold data of yours only when you turn on notifications or apply to test the betas. For notifications, that is what the relay needs to reach your device, but not what they say.",
          ]],
          ["Your server",
            "The app sends to your server what you do in it: signing in, posts, messages, photos and videos, reactions, follows, reports and voice. Your server decides what it keeps and whom it passes it to, such as other servers of the fediverse. Its own privacy policy applies. The app shows who runs the server in its server information.",
            "If you read the public posts of a server without signing in, the app asks that server for them. Every server that the app talks to sees your IP address, as with any website. Pictures and videos come from the addresses that your server gives, which can be on other hosts.",
          ],
          ["On your device",
            "The app keeps the following on your device:",
            [
              "your sign-in, in the protected storage of the system",
              "copies of the posts, accounts and notifications that you have seen, to show them quickly",
              "posts that wait to be sent, with their photos and videos, and your settings",
            ],
            "Signing out removes the sign-in, the copies and the waiting posts of that account from the device, and asks your server to end the sign-in. If you use the backup of your system, it can include some of this data, but not your sign-in.",
          ],
          ["Notifications",
            "If you allow notifications, your server sends them through a relay that we run at mobile.mycroblog.dev, and the relay passes them to Apple or Google, which deliver them to your device. Your server encrypts what a notification says, and only your device can decrypt it: neither we, Apple nor Google can read it.",
            "For each account on your device, the relay stores:",
            [
              "the address that Apple or Google gave the app on your device (the push token), and which of the two it is",
              "a random ID and the hash of a secret, which let your device change or delete the entry",
              "the public key of your server, and the contact that the server names when it sends",
              "when the entry was made, when the last notification came, and when the push token stopped working",
            ],
            "It does not store your name, your account, what notifications say or your IP address. It uses the IP address for a moment to limit how many entries one network can make. When a delivery fails, the relay writes the reason and the random ID to its log.",
            "The entry is deleted when you sign out, or when the app next runs after you have turned off its notifications. If you remove the app, Apple or Google tells the relay so at a later notification, and the relay deletes the entry 30 days after that.",
          ],
          ["Testing the betas",
            "If you apply on this website to test the app before its release, we store:",
            [
              "your email address",
              "whether you want to test on iPhone or iPad, on Android, or on both",
              "when you applied",
            ],
            "We use them only to decide on your application and to invite you. If we accept it, we pass your email address to Apple (TestFlight) for iPhone and iPad, or to Google (Firebase App Distribution) for Android, which sends you the invitation. We delete the application once you are invited or when we reject it, and after 90 days if we have done neither.",
            "If we invite you, your email address stays in our list of testers at Apple or Google. Depending on the service, we also see there how you test: your device and system version, the versions you installed and how often you used them, crashes, and the feedback that you send. Their privacy policies apply as well.",
            "You can stop testing at any time in TestFlight or Firebase App Distribution. To have an application deleted or to be taken off the list of testers, write to us at {contact}.",
          ],
          ["Camera, microphone and photos",
            "The app asks before it uses these, and works without them:",
            [
              "Camera: to take photos for posts, messages and your profile, and to read the QR code of a sign-in. The code is read on your device.",
              "Microphone: in a voice room, while your microphone is on. Your voice goes to your server, which passes it to the people in the room.",
              "Photos: the app gets only the photos and videos that you pick, and saves one to your device when you ask for it.",
              "Calendar: when you add an event, the app opens the calendar of your system with the event filled in. It does not read your calendar.",
            ],
          ],
          ["Companies that take part",
            "Cloudflare runs the relay and this website for us, and handles the IP addresses of their visitors to do so. Apple (Apple Push Notification service) and Google (Firebase Cloud Messaging) deliver notifications, and Apple (TestFlight) and Google (Firebase App Distribution) deliver the betas. They can process data in other countries, under their own privacy policies. We sell no data and give none to advertisers.",
            "If you have agreed to it in the settings of your device, Apple or Google can show us crash reports and usage figures of the app that they collect themselves.",
          ],
          ["This website", "It sets no cookies, runs no scripts and keeps no record of who visits it. It stores only what you send in an application to test the betas, and uses your IP address for a moment to limit how many applications one network can make."],
          ["Your choices",
            "You can turn off notifications in the settings of your device, and sign out at any time. To see, correct or delete your account and posts, use the app or ask the people who run your server. Deleting the account in the app opens the page of your server for it.",
            "An entry of the relay does not say whose it is, so that we can find it only with its random ID. Signing out deletes it.",
          ],
          ["Changes and contact", "When this policy changes, we publish the new text here with its date. Write to us about privacy at {contact}."],
        ],
      },
      terms: {
        title: "Terms of use",
        lead: "These terms are between you and the mycroblog project, which publishes the mycroblog app for iPhone, iPad and Android. By using the app, you agree to them.",
        sections: [
          ["The app and your server",
            "The app shows and sends what is on servers that other people run. Your account belongs to the server that you choose, and its rules and terms apply as well. Its operators decide about accounts and posts on it. We cannot see, change or delete them, unless we run the server ourselves.",
          ],
          ["What you must not post",
            "There is no tolerance for objectionable content or abusive people. Do not use the app to post, send or say:",
            [
              "anything that sexually abuses or exploits children (see the {child-safety})",
              "threats, incitement to violence, or praise of terrorism",
              "harassment, or hatred against people for who they are",
              "sexual images of a person without their consent",
              "private information of others without their consent",
              "spam, fraud, malware or impersonation",
              "anything else that is illegal or violates the rights of others",
            ],
          ],
          ["Report and block",
            "You can report posts, accounts, voice rooms and events in the app. The report goes to the moderators of your server, who can remove content and suspend accounts. You can also block or mute an account, and mute a whole server.",
            "If the moderators of a server do not act on something serious, write to us at {contact}.",
          ],
          ["What you post", "It stays yours. We take no rights in it. What your server and other servers may do with it is in their terms. A public post can reach many servers, and deleting it may not remove every copy."],
          ["No warranty",
            "The app is free and comes as it is. We do not promise that it always works, that it is free of errors, or that a server can be reached. As far as the law allows, we are not liable for damage from using the app or from what others post. Rights that the law gives you as a consumer remain.",
          ],
          ["Source code", "The source code of the app is available under the Apache License 2.0, which applies to what you do with the code. These terms are about using the app from a store."],
          ["Changes and contact", "When these terms change, we publish the new text here with its date. If you do not agree, stop using the app. Write to us at {contact}."],
        ],
      },
      "child-safety": {
        title: "Child safety standards",
        lead: "These standards against child sexual abuse and exploitation (CSAE) apply to the mycroblog app for iPhone, iPad and Android, which the mycroblog project publishes.",
        sections: [
          ["What is prohibited",
            "Any use of mycroblog that sexually abuses, exploits or endangers children is prohibited. This includes:",
            [
              "child sexual abuse material (CSAM), also when it is drawn or generated",
              "grooming, or arranging to meet a child for sexual purposes",
              "sexualizing children, or sexual comments about them",
              "threatening a child with intimate images (sextortion)",
              "trafficking children, or advertising any of this",
            ],
          ],
          ["Report it in the app",
            "You can report from these places, without leaving the app:",
            [
              "Post: open its menu and choose Report Post.",
              "Account: open the menu of the profile and choose Report or Report account. Use this for a direct message as well.",
              "Voice room: open its menu and choose Report Voice Room.",
              "Event: open the event and choose Report Event.",
            ],
            "Choose Illegal Content as the reason and say what you saw. The report goes to the moderators of your server, and the person you report does not see who sent it. If the account is on another server, you can have the report sent there too, without your name.",
          ],
          ["Report it to us",
            "Write to {safety}, also when you have no account or your server does not act. Give the address of the post or account. Do not send us the images or videos themselves: having or sending them can be a crime.",
            "If a child is in danger now, call the police first.",
          ],
          ["What we do",
            "We read every such report. Servers belong to their operators, so we pass it to the operator of the server, who can remove the content and the account. On servers that we run, we do so ourselves. We follow the laws on child safety that apply to us, and report confirmed material to the authorities responsible.",
          ],
          ["Contact", "The contact for child safety, also for Google Play, Apple and authorities, is {safety}."],
        ],
      },
    },
  },
  ja: {
    name: "日本語",
    updated: "最終更新日：",
    pages: {
      privacy: {
        title: "プライバシーポリシー",
        lead: "このポリシーは、iPhone・iPad・Android 版のアプリ「mycroblog」と、その通知を届ける中継サーバー、このウェブサイトについてのものです。いずれも mycroblog プロジェクトが提供しています。",
        sections: [
          ["要点", [
            "アプリに広告、追跡、利用状況の分析はありません。クラッシュの記録を私たちに送ることもありません。",
            "アカウントと投稿は、あなたが選んだサーバーにあります。アプリはそのサーバーと直接やりとりし、私たちを経由しません。",
            "私たちがあなたのデータを持つのは、通知を使うときと、ベータ版のテストに申し込んだときだけです。通知については、端末に届けるために必要な情報だけを持ち、中身は読めません。",
          ]],
          ["お使いのサーバー",
            "ログイン、投稿、メッセージ、写真や動画、リアクション、フォロー、通報、音声など、アプリでの操作の内容は、お使いのサーバーに送られます。何を保存し、フェディバースのほかのサーバーなど、どこに渡すかは、そのサーバーが決めます。これには、そのサーバーのプライバシーポリシーが適用されます。運営者は、アプリのサーバー情報で確認できます。",
            "ログインせずに公開投稿を読むときは、アプリはそのサーバーから投稿を受け取ります。一般のウェブサイトと同じように、アプリの通信先のサーバーには、あなたの IP アドレスが伝わります。画像と動画は、お使いのサーバーが示す場所から読み込みます。別のホストに置かれていることもあります。",
          ],
          ["端末に保存するもの",
            "アプリは、次のものを端末に保存します。",
            [
              "ログインの情報（OS の保護された保存場所に置きます）",
              "すばやく表示するための、見た投稿、アカウント、通知の写し",
              "送信を待っている投稿と、その写真や動画、アプリの設定",
            ],
            "ログアウトすると、そのアカウントのログインの情報、写し、送信待ちの投稿を端末から消し、サーバーにもログインの終了を伝えます。OS のバックアップを使っていると、これらの一部がバックアップに含まれることがあります。ログインの情報は含まれません。",
          ],
          ["通知",
            "通知を許可すると、お使いのサーバーは、私たちが mobile.mycroblog.dev で運営する中継サーバーに通知を送ります。中継サーバーはそれを Apple または Google に渡し、そこから端末に届きます。通知の中身はサーバーが暗号化し、復号できるのはあなたの端末だけです。私たちも、Apple や Google も読めません。",
            "中継サーバーは、端末のアカウントごとに、次のものを保存します。",
            [
              "Apple または Google が端末のアプリに割り当てた宛先（プッシュトークン）と、そのどちらであるか",
              "端末が登録を変更、削除するための、ランダムな ID と、秘密の値のハッシュ",
              "お使いのサーバーの公開鍵と、サーバーが送信のときに名乗る連絡先",
              "登録した時刻、最後に通知が届いた時刻、プッシュトークンが使えなくなった時刻",
            ],
            "あなたの名前、アカウント、通知の中身、IP アドレスは保存しません。IP アドレスは、1 つのネットワークからの登録の数を制限するために、その場で使うだけです。配信に失敗したときは、その理由とランダムな ID をログに書き出します。",
            "登録は、ログアウトしたときに削除します。端末の設定で通知をオフにしたときは、その後アプリが動いたときに削除します。アプリを削除した場合は、その後の通知の際に Apple または Google から中継サーバーに知らされ、その 30 日後に登録を削除します。",
          ],
          ["ベータ版のテスト",
            "公開前のアプリのテストにこのウェブサイトで申し込むと、次のものを保存します。",
            [
              "メールアドレス",
              "iPhone・iPad と Android のうち、どれでテストするか（両方を含みます）",
              "申し込んだ時刻",
            ],
            "これらは、申し込みを承認するかどうかの判断と招待にだけ使います。承認したときは、メールアドレスを、iPhone・iPad では Apple（TestFlight）に、Android では Google（Firebase App Distribution）に渡し、そこから招待が届きます。申し込みの記録は、招待が済んだときか、お断りしたときに削除します。どちらもしないまま 90 日たったときも削除します。",
            "招待した方のメールアドレスは、Apple または Google にある私たちのテスターの一覧に残ります。サービスによっては、私たちはそこで、端末と OS のバージョン、入れたアプリのバージョンと使った回数、クラッシュ、送っていただいたフィードバックなど、テストの様子を見ることができます。これらの会社のプライバシーポリシーも適用されます。",
            "テストは、TestFlight または Firebase App Distribution でいつでもやめられます。申し込みの削除や、テスターの一覧から外すことを希望するときは、{contact} までご連絡ください。",
          ],
          ["カメラ、マイク、写真",
            "アプリは、使う前に許可を求めます。許可しなくても、アプリは使えます。",
            [
              "カメラ：投稿、メッセージ、プロフィールに使う写真の撮影と、ログイン用の QR コードの読み取りに使います。QR コードは端末の中で読み取ります。",
              "マイク：ボイスルームで、マイクをオンにしている間だけ使います。声はお使いのサーバーに送られ、部屋の参加者に届きます。",
              "写真：アプリが受け取るのは、あなたが選んだ写真と動画だけです。端末への保存は、あなたが操作したときだけ行います。",
              "カレンダー：イベントを追加するときは、内容を入力した状態で OS のカレンダーを開きます。カレンダーの内容は読みません。",
            ],
          ],
          ["関係する会社",
            "中継サーバーとこのウェブサイトは Cloudflare の上で動いており、Cloudflare は配信のために、アクセスした人の IP アドレスを扱います。通知は、Apple（Apple Push Notification service）と Google（Firebase Cloud Messaging）が届けます。ベータ版は、Apple（TestFlight）と Google（Firebase App Distribution）が届けます。これらの会社は、それぞれのプライバシーポリシーに従って、国外でデータを扱うことがあります。私たちがデータを売ることや、広告会社に渡すことはありません。",
            "端末の設定で同意している場合は、Apple や Google が自ら集めた、アプリのクラッシュの記録や利用の統計を、私たちが見ることがあります。",
          ],
          ["このウェブサイト", "Cookie もスクリプトも使いません。誰がアクセスしたかの記録も残しません。保存するのは、ベータ版のテストの申し込みで送られた内容だけです。IP アドレスは、1 つのネットワークからの申し込みの数を制限するために、その場で使うだけです。"],
          ["あなたができること",
            "通知は端末の設定でいつでもオフにできます。ログアウトもいつでもできます。アカウントや投稿の確認、訂正、削除は、アプリで行うか、お使いのサーバーの運営者に依頼してください。アプリでアカウントの削除を選ぶと、そのためのサーバーのページが開きます。",
            "中継サーバーの登録からは、誰のものかが分かりません。そのため、ランダムな ID がなければ、私たちも探し出せません。ログアウトすると削除されます。",
          ],
          ["変更と問い合わせ先", "このポリシーを変えるときは、新しい内容を日付とともにこのページに載せます。プライバシーについてのお問い合わせは {contact} までお願いします。"],
        ],
      },
      terms: {
        title: "利用規約",
        lead: "この規約は、iPhone・iPad・Android 版のアプリ「mycroblog」を提供する mycroblog プロジェクトと、あなたとの間の約束です。アプリを使うと、この規約に同意したことになります。",
        sections: [
          ["アプリとお使いのサーバー",
            "アプリは、ほかの人が運営するサーバーの内容を表示し、そこへ送信するものです。アカウントはあなたが選んだサーバーのもので、そのサーバーのルールと規約も適用されます。アカウントや投稿の扱いは、サーバーの運営者が決めます。私たちが自分で運営するサーバーを除き、私たちがそれらを見たり、変更や削除をしたりすることはできません。",
          ],
          ["禁止すること",
            "不快な内容や、人を傷つける利用者は、一切容認しません。アプリを使って、次のものを投稿、送信、発言しないでください。",
            [
              "子どもの性的な虐待や搾取にあたるもの（{child-safety}をご覧ください）",
              "脅迫、暴力の扇動、テロの称賛",
              "嫌がらせや、人の属性に対する憎悪",
              "本人の同意がない性的な画像",
              "本人の同意がない個人情報",
              "スパム、詐欺、マルウェア、なりすまし",
              "そのほか、違法なものや、他人の権利を侵害するもの",
            ],
          ],
          ["通報とブロック",
            "投稿、アカウント、ボイスルーム、イベントは、アプリから通報できます。通報はお使いのサーバーのモデレーターに届きます。モデレーターは、内容の削除やアカウントの停止ができます。アカウントのブロックとミュート、サーバー全体のミュートもできます。",
            "深刻な問題にサーバーのモデレーターが対応しないときは、{contact} までご連絡ください。",
          ],
          ["投稿の権利", "投稿の権利はあなたのものです。私たちが権利を得ることはありません。お使いのサーバーやほかのサーバーでの扱いは、それぞれの規約によります。公開の投稿は多くのサーバーに届くため、削除してもすべての写しが消えるとは限りません。"],
          ["保証と責任",
            "アプリは無料で、現状のまま提供します。いつでも動くこと、誤りがないこと、サーバーにつながることは約束できません。法律が認める範囲で、アプリの利用やほかの人の投稿によって生じた損害について、責任を負いません。消費者として法律で認められた権利は、この規約によって失われません。",
          ],
          ["ソースコード", "アプリのソースコードは Apache License 2.0 で公開しており、コードの利用にはそのライセンスが適用されます。この規約は、ストアから入手したアプリの利用についてのものです。"],
          ["変更と問い合わせ先", "この規約を変えるときは、新しい内容を日付とともにこのページに載せます。同意できないときは、アプリの利用をやめてください。お問い合わせは {contact} までお願いします。"],
        ],
      },
      "child-safety": {
        title: "子どもの安全に関する基準",
        lead: "これは、子どもの性的な虐待と搾取（CSAE）を防ぐための基準です。mycroblog プロジェクトが提供する、iPhone・iPad・Android 版のアプリ「mycroblog」に適用します。",
        sections: [
          ["禁止すること",
            "子どもを性的に虐待、搾取する行為や、危険にさらす行為に mycroblog を使うことを禁止します。次のものを含みます。",
            [
              "児童の性的虐待にあたるコンテンツ（CSAM）。描いたものや生成したものも含みます",
              "性的な目的で子どもを手なずけること、会う約束をすること",
              "子どもを性的な対象として扱うことや、子どもについての性的な発言",
              "性的な画像を使って子どもを脅すこと",
              "子どもの人身取引や、これらの行為の宣伝",
            ],
          ],
          ["アプリで通報する",
            "次の場所から、アプリの中で通報できます。",
            [
              "投稿：投稿のメニューを開き、「投稿を通報」を選びます。",
              "アカウント：プロフィールのメニューを開き、「通報」または「アカウントを通報」を選びます。ダイレクトメッセージについても、こちらから通報してください。",
              "ボイスルーム：ルームのメニューを開き、「ボイスルームを通報」を選びます。",
              "イベント：イベントのページを開き、「イベントを通報」を選びます。",
            ],
            "理由は「違法なコンテンツ」を選び、見たものを書いてください。通報はお使いのサーバーのモデレーターに届きます。通報した相手に、あなたの名前は伝わりません。相手が別のサーバーにいるときは、名前を伏せて、そのサーバーにも通報を送れます。",
          ],
          ["私たちに知らせる",
            "アカウントがない場合や、サーバーが対応しない場合も、{safety} までご連絡ください。投稿やアカウントのアドレスを書いてください。画像や動画そのものは送らないでください。持つことや送ることが、犯罪になる場合があります。",
            "子どもに今、危険が迫っているときは、先に警察に連絡してください。",
          ],
          ["私たちの対応",
            "こうした連絡には、すべて目を通します。サーバーはそれぞれの運営者のものなので、内容やアカウントを削除できる、そのサーバーの運営者に伝えます。私たちが運営するサーバーでは、私たちが削除します。子どもの安全に関する適用法令を守り、確認した内容は、担当する機関に通報します。",
          ],
          ["連絡先", "子どもの安全についての連絡先は {safety} です。Google Play、Apple、公的機関からのご連絡もこちらで受け付けます。"],
        ],
      },
    },
  },
};

export const legalLanguages = Object.keys(documents);
export const legalPages = Object.keys(documents.en.pages);

const at = (language, name) => `/${language}/${name}`;

/** The style of a page of text, after STYLE. */
export const TEXT = `
.top{padding-block:1.25rem}
.top a{color:inherit;font-weight:700}
.text{max-width:46rem}
.text h1{font-size:clamp(1.7rem,5vw,2.4rem);line-height:1.3;font-weight:800;margin:0 0 1rem;text-wrap:balance}
.text h2{font-size:1.3rem;line-height:1.4;margin:2.5rem 0 .5rem}
.text p{margin:0 0 .9rem}
.text ul{margin:0 0 .9rem;padding-left:1.4rem}
.text li+li{margin-top:.35rem}
.text time{color:var(--soft)}
`;

/** The page `name` of legalPages in one of legalLanguages. */
export function legal(language, name) {
  const { pages, updated } = documents[language];
  const { title, lead, sections } = pages[name];
  const fill = (text) =>
    html(text).replace(/\{([a-z-]+)\}/g, (_, word) => {
      if (word === "contact") return link(`mailto:${CONTACT}`, CONTACT);
      if (word === "safety") return link(`mailto:${SAFETY}`, SAFETY);
      return link(at(language, word), pages[word].title);
    });
  const part = (one) => (Array.isArray(one) ? `<ul>${one.map((item) => `<li>${fill(item)}</li>`).join("\n")}</ul>` : `<p>${fill(one)}</p>`);
  const body = sections.map(([heading, ...parts]) => `<h2>${html(heading)}</h2>\n${parts.map(part).join("\n")}`);
  const item = (href, text, current, more = "") => `<li><a href="${href}"${more}${current ? ' aria-current="page"' : ""}>${html(text)}</a></li>`;
  const others = legalPages.map((one) => item(at(language, one), pages[one].title, one === name));
  const languages = legalLanguages.map((one) => item(at(one, name), documents[one].name, one === language, ` lang="${one}" hreflang="${one}"`));
  return `<!doctype html>
<html lang="${language}">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<meta name="color-scheme" content="light dark">
<title>${html(title)} – mycroblog</title>
<meta name="description" content="${html(lead)}">
<link rel="icon" href="/icon.png">
<link rel="canonical" href="${HOST}${at(language, name)}">
${legalLanguages.map((one) => `<link rel="alternate" hreflang="${one}" href="${HOST}${at(one, name)}">`).join("\n")}
<link rel="alternate" hreflang="x-default" href="${HOST}/${name}">
<style>${STYLE}${TEXT}</style>
<header><div class="in top"><a href="/${language}/">mycroblog</a></div></header>
<main class="in"><article class="text">
<h1>${html(title)}</h1>
<p>${html(lead)}</p>
${body.join("\n")}
<p><time datetime="${UPDATED}">${html(updated)} ${UPDATED}</time></p>
</article></main>
<footer class="in">
<nav><ul>${others.join("")}</ul><ul>${languages.join("")}</ul></nav>
</footer>
</html>
`;
}

/** The page and the language of an address: /privacy asks the browser, /ja/privacy does not. Undefined for others. */
export function legalAt(pathname, preferred) {
  const [, language, name] = pathname.match(/^(?:\/(en|ja))?\/([a-z-]+)\/?$/) ?? [];
  if (!legalPages.includes(name)) return undefined;
  return { name, language: language ?? (legalLanguages.includes(preferred) ? preferred : "en") };
}
