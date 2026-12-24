require "fileutils"
require "open3"
require "tmpdir"
require "yaml"

module Beta
  ROOT = File.expand_path("..", __dir__)
  APP_ID = "dev.mycroblog.app"
  OUTPUT = File.join(ROOT, ".tmp/beta")

  # The variables whose values are in Secret Manager too, each under its name in lower case (CONTRIBUTING.md).
  SECRETS = (%w[ASC_KEY_PATH ASC_KEY_ID ASC_ISSUER_ID IOS_DISTRIBUTION_P12_PATH IOS_DISTRIBUTION_PASSWORD
                IOS_REVIEW_FIRST_NAME IOS_REVIEW_LAST_NAME IOS_REVIEW_PHONE IOS_REVIEW_PASSWORD
                ANDROID_KEYSTORE_PATH ANDROID_KEY_ALIAS ANDROID_STORE_PASSWORD ANDROID_KEY_PASSWORD] +
             %w[ADHOC APPSTORE].product(%w[APP SHARE NOTIFICATION]).map { |kind, part| "IOS_#{kind}_#{part}_PROFILE_PATH" }).freeze

  # The value of a variable. One that is not set is read from Secret Manager, and stays set for the tools that read it.
  def self.required(key)
    value = ENV[key]
    return value unless value.nil? || value.empty?
    raise "Missing #{key}" unless SECRETS.include?(key)
    content = secret("mobile-#{key.delete_suffix("_PATH").downcase.tr("_", "-")}")
    ENV[key] = key.end_with?("_PATH") ? keep(key, content) : content.force_encoding(Encoding::UTF_8)
  end

  # The latest version of a secret. As base64url, because gcloud damages binary data on the standard output.
  def self.secret(name)
    command = %W[gcloud secrets versions access latest --secret=#{name} --project=mycroblog --format=get(payload.data)]
    output, errors, done = run(command)
    if !done && errors.include?("gcloud auth login") && login
      output, errors, done = run(command)
    end
    unless done
      raise "#{errors.strip}\n#{name} cannot be read. Log in with an account that may read the secrets of mycroblog: gcloud auth login"
    end
    output.strip.tr("-_", "+/").unpack1("m")
  end

  def self.run(command)
    output, errors, status = Open3.capture3(*command, stdin_data: "")
    [output, errors, status.success?]
  rescue Errno::ENOENT
    raise "gcloud is not installed: https://cloud.google.com/sdk/docs/install"
  end

  # Logs in to Google in the browser, when there is a person to do it.
  def self.login
    $stdin.tty? && system("gcloud", "auth", "login")
  end

  # Writes a key to a file that only its owner reads, and that goes when fastlane ends.
  def self.keep(key, content)
    unless @kept
      @kept = Dir.mktmpdir("mycroblog-keys")
      at_exit { FileUtils.remove_entry(@kept) }
    end
    path = File.join(@kept, key)
    File.open(path, "wb", 0o600) { |file| file.write(content) }
    path
  end

  def self.number
    value = required("BETA_BUILD_NUMBER")
    unless value.match?(/\A[1-9][0-9]*\z/) && value.to_i <= 2_100_000_000
      raise "BETA_BUILD_NUMBER must be an integer between 1 and 2100000000"
    end
    value
  end

  # The version that people see, as project.yml gives it to the app.
  def self.ios_version
    spec = YAML.safe_load_file(File.join(IOS, "project.yml"))
    spec.fetch("targets").fetch("Mycroblog").fetch("settings").fetch("base").fetch("MARKETING_VERSION")
  end

  # The texts of the listings, in the folders that fastlane reads. Google Play has its own folder inside.
  LISTING = File.join(ROOT, "fastlane/metadata")

  # What the uploads of a listing and the submissions to the App Store have in common.
  def self.app_store(key)
    { api_key: key, app_identifier: APP_ID, app_version: ios_version, metadata_path: LISTING,
      skip_binary_upload: true, skip_screenshots: true, force: true, automatic_release: false }
  end

  def self.google_play
    { package_name: APP_ID, json_key: file("PLAY_SERVICE_ACCOUNT_PATH"), track: "internal",
      metadata_path: File.join(LISTING, "android"), skip_upload_apk: true, skip_upload_aab: true,
      skip_upload_images: true, skip_upload_screenshots: true }
  end

  # What the uploads of the pictures change in the options above.
  APPLE_IMAGES = { skip_metadata: true, skip_screenshots: false, overwrite_screenshots: true,
                   screenshots_path: File.join(ROOT, "fastlane/screenshots"), submit_for_review: false,
                   run_precheck_before_submit: false }.freeze
  # The minutes that fastlane waits for a screenshot whose creation Apple answered with an error, in case it was created
  # after all. Then it sends what is missing again. By itself it waits 20.
  APPLE_IMAGE_WAIT = { "SPACESHIP_SCREENSHOT_UPLOAD_TIMEOUT" => "1" }.freeze
  PLAY_IMAGES = { skip_upload_images: false, skip_upload_screenshots: false, sync_image_upload: true,
                  skip_upload_metadata: true, skip_upload_changelogs: true }.freeze

  # The tracks that people outside the team see: a closed test, the open test and the store.
  def self.public_track(name)
    return name if %w[alpha beta production].include?(name)
    raise "Give track:alpha, track:beta or track:production"
  end

  def self.file(key)
    path = File.expand_path(required(key), ROOT)
    raise "Missing file for #{key}" unless File.file?(path) && File.size?(path)
    path
  end

  # What Firebase reads at the start of the Android app. Without the file the app runs without push.
  FIREBASE_SETTINGS = File.join(ROOT, "app/and/app/src/main/res/values/firebase_local.xml")

  def self.firebase_settings(xml)
    missing = %w[google_app_id google_api_key project_id gcm_defaultSenderId].reject do |name|
      xml.to_s.match?(/<string name="#{name}"[^>]*>[^<\s]+</)
    end
    raise "Missing in FIREBASE_LOCAL_XML: #{missing.join(', ')}" unless missing.empty?
    xml
  end

  IOS = File.join(ROOT, "app/ios")
  # The signed bundles, by target: the variable of the profile, without the kind, and the place in the IPA.
  BUNDLES = {
    "Mycroblog" => ["APP", "Payload/Mycroblog.app"],
    "MycroblogShare" => ["SHARE", "Payload/Mycroblog.app/PlugIns/MycroblogShare.appex"],
    "MycroblogNotificationService" =>
      ["NOTIFICATION", "Payload/Mycroblog.app/PlugIns/MycroblogNotificationService.appex"]
  }.freeze
  # The kinds of profiles that each lane signs with. The first one signs the archive as well.
  KINDS = { "package_beta" => %i[appstore], "beta" => %i[appstore], "firebase" => %i[adhoc],
            "both" => %i[appstore adhoc], "external" => [] }.freeze

  def self.profile_key(kind, target)
    "IOS_#{kind.upcase}_#{BUNDLES.fetch(target).first}_PROFILE"
  end

  # Sends a build to each place. One that fails does not keep the build from the others, and still fails the run.
  def self.send_to(places)
    failed = places.filter_map do |name, upload|
      upload.call
      nil
    rescue StandardError => error
      "#{name}: #{error.message}"
    end
    raise "Not sent to #{failed.join("; ")}" unless failed.empty?
  end

  def self.ios_entitlements(push:)
    require "plist"
    rights = Plist.parse_xml(File.join(IOS, "App/Mycroblog.entitlements"))
    if push
      rights["aps-environment"] = "production"
    else
      rights.delete("aps-environment")
    end
    rights
  end

  # The rights that the signed app has not got as they were asked for, from what codesign prints.
  def self.lost_rights(asked, printed)
    require "plist"
    start = printed.index("<?xml") or return asked.keys
    signed = Plist.parse_xml(printed[start..])
    asked.keys.reject { |key| signed[key] == asked[key] }
  end

  # The log of a run is public, and the Firebase plugin prints a link there that downloads the build for an hour.
  module PrivateLinks
    def message(text)
      super unless text.to_s.include?("/app-binary-downloads/")
    end
  end

  # What an upload to Firebase App Distribution takes on both platforms, besides its `artifact`.
  # `external` adds those who applied on the site (ADR-0014) to the team.
  def self.firebase(artifact, external: false)
    FastlaneCore::Shell.prepend(PrivateLinks)
    notes = IO.popen(["git", "-C", ROOT, "log", "-1", "--format=%h %s"], &:read).strip
    { app: required("FIREBASE_APP_ID"), groups: external ? "internal,external" : "internal", release_notes: notes,
      service_credentials_file: file("FIREBASE_CREDENTIALS_PATH") }.merge(artifact)
  end

  # What gives a build that TestFlight has to the external testers. Apple reviews the first build of a version.
  def self.testflight_external(key)
    { api_key: key, app_identifier: APP_ID, app_platform: "ios", app_version: ios_version,
      build_number: number, distribute_only: true,
      distribute_external: true, groups: ["External"], notify_external_testers: true,
      localized_app_info: listing(description: "description", privacy_policy_url: "privacy_url",
                                  marketing_url: "marketing_url") { |info| info.merge(feedback_email: CONTACT) },
      localized_build_info: listing(whats_new: "release_notes") }
  end

  CONTACT = "hello@mycroblog.dev"

  # Texts of the App Store listing by locale, under the names that TestFlight gives them.
  def self.listing(names)
    Dir[File.join(LISTING, "*/description.txt")].sort.to_h do |path|
      texts = names.transform_values { |name| File.read(File.join(File.dirname(path), "#{name}.txt")).strip }
      [File.basename(File.dirname(path)), block_given? ? yield(texts) : texts]
    end
  end

  # What Apple's reviewers need, for TestFlight and for the App Store. Not for the options of a lane, which fastlane
  # prints: the log of a run is public.
  def self.review
    { contact_first_name: required("IOS_REVIEW_FIRST_NAME"), contact_last_name: required("IOS_REVIEW_LAST_NAME"),
      contact_phone: required("IOS_REVIEW_PHONE"), contact_email: CONTACT,
      demo_account_name: "ios-reviewer@mycroblog.dev", demo_account_password: required("IOS_REVIEW_PASSWORD"),
      demo_account_required: true, notes: File.read(File.join(ROOT, "fastlane/review/app-store.txt")).strip }
  end

  # Fills it in for the review of TestFlight, which the app has one of.
  def self.review_testflight(api = Spaceship::ConnectAPI)
    names = review.transform_keys { |name| name.to_s.gsub(/_(.)/) { Regexp.last_match(1).upcase } }
    api.patch_beta_app_review_detail(app_id: api::App.find(APP_ID).id, attributes: names)
  end

  # Fills it in for the version of the App Store that is not published yet.
  def self.review_app_store(api = Spaceship::ConnectAPI)
    version = api::App.find(APP_ID).get_edit_app_store_version
    raise "App Store Connect has no version to submit: run fastlane ios listing first" unless version
    # Apple answers with no detail, or with an error, until there is one.
    detail = begin
      version.fetch_app_store_review_detail
    rescue StandardError
      nil
    end
    detail ? detail.update(attributes: review) : version.create_app_store_review_detail(attributes: review)
  end

  # An Ad Hoc profile names the devices that it installs on; one for the App Store and TestFlight names none.
  def self.kind?(profile, adhoc:)
    return profile.fetch("Entitlements")["beta-reports-active"] unless adhoc
    profile.fetch("ProvisionedDevices", []).any? && !profile.fetch("Entitlements")["get-task-allow"]
  end

  def self.ios_spec(profiles, build, push:, adhoc: false)
    spec = YAML.safe_load_file(File.join(IOS, "project.yml"))
    spec["name"] = "MycroblogBeta"
    team = spec.fetch("settings").fetch("base").fetch("DEVELOPMENT_TEAM")
    mapping = {}
    BUNDLES.each_key do |name|
      settings = spec.fetch("targets").fetch(name).fetch("settings").fetch("base")
      id = settings.fetch("PRODUCT_BUNDLE_IDENTIFIER")
      profile = profiles.fetch(name)
      rights = profile.fetch("Entitlements")
      unless rights["application-identifier"] == "#{team}.#{id}" && kind?(profile, adhoc: adhoc) &&
             rights.fetch("com.apple.security.application-groups", []).include?("group.#{APP_ID}")
        raise "Expected an #{adhoc ? "Ad Hoc" : "App Store"} profile with the shared App Group for #{id}"
      end
      if name == "Mycroblog"
        raise "Missing Associated Domains for #{id}" unless rights["com.apple.developer.associated-domains"]
        if push
          raise "Missing production APNs entitlement for #{id}" unless rights["aps-environment"] == "production"
        else
          settings["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "$(inherited) BETA_WITHOUT_PUSH"
        end
        settings["CODE_SIGN_ENTITLEMENTS"] = "MycroblogBeta.entitlements"
      end
      settings["CURRENT_PROJECT_VERSION"] = build
      settings["CODE_SIGN_STYLE"] = "Manual"
      settings["CODE_SIGN_IDENTITY"] = "Apple Distribution"
      settings["PROVISIONING_PROFILE_SPECIFIER"] = profile.fetch("UUID")
      mapping[id] = profile.fetch("UUID")
    end
    options = { signingStyle: "manual", teamID: team, provisioningProfiles: mapping }
    options.merge!(manageAppVersionAndBuildNumber: false) unless adhoc
    [spec, options]
  end
end
