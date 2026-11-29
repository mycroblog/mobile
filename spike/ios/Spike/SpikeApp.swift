// Spike #2: sign in to a local my with a CIMD client_id and a claimed https redirect. Throwaway code.
import AuthenticationServices
import CryptoKit
import SwiftUI

let clientID = "https://mobile.mycroblog.dev/oauth/client-metadata.json"
let redirectHost = "mobile.mycroblog.dev"
let redirectPath = "/oauth/callback"
let redirectURI = "https://\(redirectHost)\(redirectPath)"

@main
struct SpikeApp: App {
  @State private var model = Model()
  var body: some Scene {
    WindowGroup {
      ContentView(model: model)
        .onOpenURL { model.arrived($0, via: "onOpenURL") }
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
          if let url = activity.webpageURL { model.arrived(url, via: "universal link") }
        }
    }
  }
}

@MainActor @Observable
final class Model {
  var server = UserDefaults.standard.string(forKey: "server") ?? "http://192.168.1.10:8791"
  var log: [String] = []

  func note(_ s: String) {
    log.append("\(Date().formatted(date: .omitted, time: .standard)) \(s)")
  }

  func authorizeURL() -> URL {
    UserDefaults.standard.set(server, forKey: "server")
    let verifier = Data((0..<32).map { _ in UInt8.random(in: 0...255) }).base64URL
    let challenge = Data(SHA256.hash(data: Data(verifier.utf8))).base64URL
    let state = UUID().uuidString
    UserDefaults.standard.set(verifier, forKey: "verifier")
    UserDefaults.standard.set(state, forKey: "state")
    var c = URLComponents(string: server + "/oauth/authorize")!
    c.queryItems = [
      .init(name: "response_type", value: "code"),
      .init(name: "client_id", value: clientID),
      .init(name: "redirect_uri", value: redirectURI),
      .init(name: "code_challenge", value: challenge),
      .init(name: "code_challenge_method", value: "S256"),
      .init(name: "state", value: state),
    ]
    return c.url!
  }

  func arrived(_ url: URL, via: String) {
    note("callback via \(via): \(url.absoluteString.prefix(120))")
    let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
    func value(_ n: String) -> String? { items.first { $0.name == n }?.value }
    if let error = value("error") {
      note("error: \(error) \(value("error_description") ?? "")")
      return
    }
    guard let code = value("code") else { return note("no code") }
    guard value("state") == UserDefaults.standard.string(forKey: "state") else { return note("state mismatch") }
    note("iss: \(value("iss") ?? "-")")
    Task { await exchange(code) }
  }

  func exchange(_ code: String) async {
    guard let verifier = UserDefaults.standard.string(forKey: "verifier") else { return note("no verifier") }
    var request = URLRequest(url: URL(string: server + "/oauth/token")!)
    request.httpMethod = "POST"
    request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
    var form = URLComponents()
    form.queryItems = [
      .init(name: "grant_type", value: "authorization_code"),
      .init(name: "client_id", value: clientID),
      .init(name: "code", value: code),
      .init(name: "redirect_uri", value: redirectURI),
      .init(name: "code_verifier", value: verifier),
    ]
    request.httpBody = form.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B").data(using: .utf8)
    do {
      let (data, response) = try await URLSession.shared.data(for: request)
      let status = (response as? HTTPURLResponse)?.statusCode ?? 0
      let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
      if status == 200, let token = json["access_token"] as? String {
        note("token OK: \(token.prefix(6))…, scope: \(json["scope"] ?? "-"), refresh: \(json["refresh_token"] != nil)")
      } else {
        note("token \(status): \(String(decoding: data.prefix(300), as: UTF8.self))")
      }
    } catch {
      note("token request failed: \(error)")
    }
  }
}

struct ContentView: View {
  @Bindable var model: Model
  @Environment(\.webAuthenticationSession) private var session

  var body: some View {
    NavigationStack {
      List {
        Section("Server") {
          TextField("Server", text: $model.server).keyboardType(.URL).autocorrectionDisabled()
            .textInputAutocapitalization(.never)
          Button("Sign in") { Task { await signIn() } }
        }
        Section("Log") {
          ForEach(Array(model.log.enumerated()), id: \.offset) { Text($0.element).font(.caption.monospaced()) }
        }
      }
      .navigationTitle("Sign-in spike")
    }
  }

  func signIn() async {
    let url = model.authorizeURL()
    model.note("start: \(url.host() ?? "")")
    do {
      let callback = try await session.authenticate(
        using: url, callback: .https(host: redirectHost, path: redirectPath),
        preferredBrowserSession: .shared, additionalHeaderFields: [:])
      model.arrived(callback, via: "ASWebAuthenticationSession")
    } catch {
      model.note("session ended: \(error)")
    }
  }
}

extension Data {
  var base64URL: String {
    base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
      .replacingOccurrences(of: "=", with: "")
  }
}
