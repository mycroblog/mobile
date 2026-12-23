require "fileutils"
require "yaml"

module Beta
  ROOT = File.expand_path("..", __dir__)
  APP_ID = "dev.mycroblog.app"
  OUTPUT = File.join(ROOT, ".tmp/beta")

  def self.required(key)
    value = ENV[key]
    raise "Missing #{key}" if value.nil? || value.empty?
    value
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
  PROFILES = {
    "Mycroblog" => "IOS_APP_PROFILE_PATH",
    "MycroblogShare" => "IOS_SHARE_PROFILE_PATH",
    "MycroblogNotificationService" => "IOS_NOTIFICATION_PROFILE_PATH"
  }.freeze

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

  # The log of a run is public, and the Firebase plugin prints a link there that downloads the build for an hour.
  module PrivateLinks
    def message(text)
      super unless text.to_s.include?("/app-binary-downloads/")
    end
  end

  # What an upload to Firebase App Distribution takes on both platforms, besides its `artifact`.
  def self.firebase(artifact)
    FastlaneCore::Shell.prepend(PrivateLinks)
    notes = IO.popen(["git", "-C", ROOT, "log", "-1", "--format=%h %s"], &:read).strip
    { app: required("FIREBASE_APP_ID"), groups: "internal", release_notes: notes,
      service_credentials_file: file("FIREBASE_CREDENTIALS_PATH") }.merge(artifact)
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
    PROFILES.each_key do |name|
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
