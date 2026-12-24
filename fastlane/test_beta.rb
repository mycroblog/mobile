require_relative "beta"

def expect_error(pattern)
  yield
rescue RuntimeError => error
  raise unless error.message.match?(pattern)
else
  raise "Expected #{pattern}"
end

ENV["BETA_BUILD_NUMBER"] = "42"
raise unless Beta.number == "42"
%w[0 -1 01 2.2 2100000001 abc].each do |input|
  ENV["BETA_BUILD_NUMBER"] = input
  expect_error(/BETA_BUILD_NUMBER/) { Beta.number }
end

# A variable that is not set comes from Secret Manager; one that is set, as in the Beta workflow, wins.
class << Beta
  attr_accessor :answers, :asked, :logins

  def run(command)
    asked << command.grep(/--secret=/).first.delete_prefix("--secret=")
    answers.shift
  end

  def login = (self.logins += 1) && true
end
Beta.asked = []
Beta.logins = 0
before = ENV.to_h
(Beta::SECRETS + ["FIREBASE_APP_ID"]).each { |name| ENV.delete(name) }
binary = (0..255).to_a.pack("C*")
Beta.answers = [["", "Please run: gcloud auth login", false], ["#{[binary].pack("m0").tr("+/", "-_")}\n", "", true]]
key = Beta.file("ASC_KEY_PATH")
raise unless File.binread(key) == binary && File.stat(key).mode & 0o777 == 0o600
raise unless Beta.file("ASC_KEY_PATH") == key && Beta.logins == 1
Beta.answers = [[["word"].pack("m0"), "", true]]
raise unless Beta.required("ANDROID_STORE_PASSWORD") == "word" && ENV["ANDROID_STORE_PASSWORD"] == "word"
raise unless Beta.asked == %w[mobile-asc-key mobile-asc-key mobile-android-store-password]
Beta.answers = [["", "PERMISSION_DENIED", false]]
expect_error(/PERMISSION_DENIED\nmobile-asc-key-id cannot be read/) { Beta.required("ASC_KEY_ID") }
raise unless Beta.logins == 1
ENV["ASC_KEY_ID"] = "set"
raise unless Beta.required("ASC_KEY_ID") == "set" && Beta.answers.empty?
expect_error(/\AMissing FIREBASE_APP_ID\z/) { Beta.required("FIREBASE_APP_ID") }
Beta::BUNDLES.each_key do |target|
  Beta::KINDS.fetch("both").each { |kind| raise unless Beta::SECRETS.include?("#{Beta.profile_key(kind, target)}_PATH") }
end
ENV.replace(before)

names = %w[google_app_id google_api_key project_id gcm_defaultSenderId]
settings = names.map { |name| %(<string name="#{name}" translatable="false">value</string>) }
raise unless Beta.firebase_settings(settings.join("\n")) == settings.join("\n")
expect_error(/google_app_id, google_api_key/) { Beta.firebase_settings(nil) }
expect_error(/LOCAL_XML: google_api_key\z/) { Beta.firebase_settings(settings.join.sub(">value</string><string name=\"project", "></string><string name=\"project")) }

ids = {
  "Mycroblog" => "dev.mycroblog.app",
  "MycroblogShare" => "dev.mycroblog.app.share",
  "MycroblogNotificationService" => "dev.mycroblog.app.notification-service"
}
profiles = ids.transform_values do |id|
  {
    "UUID" => "fixture-#{id}",
    "Entitlements" => {
      "application-identifier" => "WWCT3WSFQR.#{id}",
      "beta-reports-active" => true,
      "com.apple.developer.associated-domains" => "*",
      "com.apple.security.application-groups" => ["group.dev.mycroblog.app"]
    }
  }
end

spec, export = Beta.ios_spec(profiles, "42", push: false)
# A build for internal testing only can never be submitted to the App Store.
raise if export.key?(:testFlightInternalTestingOnly) || export.fetch(:manageAppVersionAndBuildNumber)
ids.each do |target, id|
  settings = spec.fetch("targets").fetch(target).fetch("settings").fetch("base")
  raise unless settings["CURRENT_PROJECT_VERSION"] == "42"
  raise unless settings["PROVISIONING_PROFILE_SPECIFIER"] == "fixture-#{id}"
  raise unless export.fetch(:provisioningProfiles).fetch(id) == "fixture-#{id}"
  declaration = settings["INFOPLIST_KEY_ITSAppUsesNonExemptEncryption"]
  if target == "Mycroblog"
    raise unless settings["GENERATE_INFOPLIST_FILE"] == true && declaration == "NO"
  else
    raise unless declaration.nil?
  end
end
raise unless spec.dig("targets", "Mycroblog", "settings", "base", "SWIFT_ACTIVE_COMPILATION_CONDITIONS").include?("BETA_WITHOUT_PUSH")
rights = Beta.ios_entitlements(push: false)
info = Plist.parse_xml(File.join(Beta::IOS, spec.dig("targets", "Mycroblog", "settings", "base", "INFOPLIST_FILE")))
# The embedded WebRTC framework references both capture APIs, even in audio-only rooms.
%w[NSCameraUsageDescription NSMicrophoneUsageDescription].each do |key|
  raise "Missing purpose string for #{key}" if info[key].to_s.strip.empty?
end
raise if rights.key?("aps-environment")
raise unless rights.fetch("com.apple.developer.associated-domains").include?("applinks:mobile.mycroblog.dev")
raise unless rights.fetch("com.apple.security.application-groups").include?("group.dev.mycroblog.app")
expect_error(/production APNs/) { Beta.ios_spec(profiles, "42", push: true) }
profiles["Mycroblog"]["Entitlements"]["aps-environment"] = "production"
Beta.ios_spec(profiles, "43", push: true)
raise unless Beta.ios_entitlements(push: true).fetch("aps-environment") == "production"
profiles["MycroblogShare"]["Entitlements"]["com.apple.security.application-groups"] = []
expect_error(/App Group/) { Beta.ios_spec(profiles, "44", push: false) }
profiles["MycroblogShare"]["Entitlements"]["com.apple.security.application-groups"] = ["group.dev.mycroblog.app"]

expect_error(/Expected an Ad Hoc profile/) { Beta.ios_spec(profiles, "45", push: true, adhoc: true) }
profiles.each_value do |profile|
  profile["Entitlements"].delete("beta-reports-active")
  profile["ProvisionedDevices"] = ["fixture-device"]
end
_, export = Beta.ios_spec(profiles, "45", push: true, adhoc: true)
raise if export.key?(:testFlightInternalTestingOnly)
expect_error(/Expected an App Store profile/) { Beta.ios_spec(profiles, "45", push: true) }
profiles["Mycroblog"]["Entitlements"]["get-task-allow"] = true
expect_error(/Expected an Ad Hoc profile/) { Beta.ios_spec(profiles, "45", push: true, adhoc: true) }

raise unless Beta.profile_key(:adhoc, "MycroblogShare") == "IOS_ADHOC_SHARE_PROFILE"
raise unless Beta::KINDS.fetch("both").sort == %i[adhoc appstore]
sent = []
Beta.send_to("One" => -> { sent << 1 }, "Two" => -> { sent << 2 })
expect_error(/\ANot sent to One: no answer\z/) do
  Beta.send_to("One" => -> { raise "no answer" }, "Two" => -> { sent << 3 })
end
raise "A failed upload kept the build from the next one" unless sent == [1, 2, 3]
rights = Beta.ios_entitlements(push: true)
raise unless Beta.lost_rights(rights, "Executable=/app\n#{rights.to_plist}").empty?
raise unless Beta.lost_rights(rights, rights.merge("aps-environment" => "development").to_plist) == ["aps-environment"]
raise unless Beta.lost_rights(rights, "") == rights.keys

shell = Class.new { def message(text) = text }.prepend(Beta::PrivateLinks).new
raise if shell.message("https://firebaseappdistribution.googleapis.com/app-binary-downloads/projects/1")
raise unless shell.message("Distributing release.")
raise unless Beta.ios_version.match?(/\A\d+(\.\d+){1,2}\z/)
raise unless Beta.public_track("production") == "production"
expect_error(/Give track/) { Beta.public_track("internal") }
expect_error(/Give track/) { Beta.public_track(nil) }
puts "Beta settings passed"

# Every option of the lanes for the stores exists in fastlane, and fastlane finds the texts where they are.
require "fastlane"
require "deliver"
require "supply"
known = ->(options) { options.available_options.map(&:key) }
apple = Beta.app_store({}).keys + %i[submit_for_review run_precheck_before_submit build_number skip_metadata
                                      precheck_include_in_app_purchases] + Beta::APPLE_IMAGES.keys
raise "Unknown options of deliver" unless (apple - known.call(Deliver::Options)).empty?
upload = File.read(Spaceship::ConnectAPI::AppScreenshot.method(:create).source_location.first)
Beta::APPLE_IMAGE_WAIT.each_key { |name| raise "fastlane does not read #{name}" unless upload.include?(%(ENV["#{name}"])) }
ENV["PLAY_SERVICE_ACCOUNT_PATH"] = __FILE__
play = Beta.google_play.keys + %i[skip_upload_changelogs version_code track_promote_to track_promote_release_status
                                   skip_upload_metadata] + Beta::PLAY_IMAGES.keys
raise "Unknown options of supply" unless (play - known.call(Supply::Options)).empty?
ENV.delete("PLAY_SERVICE_ACCOUNT_PATH")
locales = Deliver::Loader.language_folders(Beta::LISTING, false).map(&:basename)
listed = Dir.children(Beta::LISTING).select { |name| File.directory?(File.join(Beta::LISTING, name)) } - ["android"]
raise "deliver finds #{locales.length} of #{listed.length} languages" unless locales.sort == listed.sort
puts "Store lanes passed"

def arguments_in(text)
  text.scan(/%(?:(\d+)\$)?(@|lld|ld|d|f)/).each_with_index.map do |(position, type), index|
    [position ? position.to_i : index + 1, type]
  end.sort
end

tables = File.join(Beta::IOS, "App/Resources/ja.lproj")
%w[Localizable InfoPlist].each do |table|
  keys = {}
  File.foreach(File.join(tables, "#{table}.strings")) do |line|
    next if line.strip.empty? || line.start_with?("//")
    pair = line.match(/\A"((?:[^"\\]|\\.)*)"\s*=\s*"((?:[^"\\]|\\.)*)";\s*\z/)
    raise "Invalid #{table} entry: #{line}" unless pair
    key, translation = pair.captures
    raise "Duplicate #{key}" if keys.key?(key)
    raise "Empty translation for #{key}" if translation.strip.empty?
    raise "Translation arguments differ for #{key}" unless arguments_in(key) == arguments_in(translation)
    keys[key] = translation
  end
  expected = if table == "Localizable"
    ["New Post", "Quote Post", "Switch Account", "App Settings", "Account Settings", "push.new-notification"]
  else
    %w[NSCameraUsageDescription NSMicrophoneUsageDescription]
  end
  expected.each { |key| keys.fetch(key) }
end
puts "Japanese localization passed"

# Only the lane for external testers reaches people outside the team.
ENV["FIREBASE_APP_ID"] = "1:1:android:1"
Tempfile.create("credentials") do |file|
  file.write("{}")
  file.flush
  ENV["FIREBASE_CREDENTIALS_PATH"] = file.path
  raise unless Beta.firebase({})[:groups] == "internal"
  raise unless Beta.firebase({}, external: true)[:groups] == "internal,external"
end
ENV["BETA_BUILD_NUMBER"] = "17"
external = Beta.testflight_external("key")
raise unless external.values_at(:groups, :build_number, :distribute_only, :app_platform) == [["External"], "17", true, "ios"]
raise unless external[:localized_app_info].keys == external[:localized_build_info].keys
raise unless external[:localized_app_info].keys.sort == (Dir.children(Beta::LISTING).select { |one| File.exist?(File.join(Beta::LISTING, one, "name.txt")) }).sort
raise if external[:localized_app_info].values.any? { |info| info.values.any?(&:empty?) || info[:description].size > 4000 }

# The reviewers get the contact and the sign-in, and the options that fastlane prints do not have them.
hidden = %w[FIRST_NAME LAST_NAME PHONE PASSWORD].to_h { |name| ["IOS_REVIEW_#{name}", "hidden-#{name}"] }
ENV.update(hidden)
raise if hidden.values.any? { |value| Beta.testflight_external("key").to_s.include?(value) }
sent = []
detail = Object.new
detail.define_singleton_method(:update) { |attributes:| sent << [:update, attributes] }
found = nil
version = Object.new
version.define_singleton_method(:fetch_app_store_review_detail) { found || raise("none") }
version.define_singleton_method(:create_app_store_review_detail) { |attributes:| sent << [:create, attributes] }
app = Struct.new(:id, :get_edit_app_store_version).new("1", version)
api = Module.new
api.const_set(:App, Class.new { define_singleton_method(:find) { |_| app } })
api.define_singleton_method(:patch_beta_app_review_detail) { |app_id:, attributes:| sent << [app_id, attributes] }
Beta.review_testflight(api)
raise unless sent.last.last["notes"].include?("https://rc.mycroblog.dev")
raise unless sent.last.first == "1" && sent.last.last.values_at("contactPhone", "demoAccountRequired") == ["hidden-PHONE", true]
Beta.review_app_store(api)
raise unless sent.last.first == :create && sent.last.last[:demo_account_password] == "hidden-PASSWORD"
found = detail
Beta.review_app_store(api)
raise unless sent.last.first == :update
require "spaceship"
raise unless (Beta.review.keys - Spaceship::ConnectAPI::AppStoreReviewDetail.instance_methods).empty?
require "pilot"
raise "Unknown options of pilot" unless (external.keys - known.call(Pilot::Options)).empty?
