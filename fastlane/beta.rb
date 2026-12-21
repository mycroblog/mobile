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

  def self.file(key)
    path = File.expand_path(required(key), ROOT)
    raise "Missing file for #{key}" unless File.file?(path) && File.size?(path)
    path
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

  def self.ios_spec(profiles, build, push:)
    spec = YAML.safe_load_file(File.join(IOS, "project.yml"))
    spec["name"] = "MycroblogBeta"
    team = spec.fetch("settings").fetch("base").fetch("DEVELOPMENT_TEAM")
    mapping = {}
    PROFILES.each_key do |name|
      settings = spec.fetch("targets").fetch(name).fetch("settings").fetch("base")
      id = settings.fetch("PRODUCT_BUNDLE_IDENTIFIER")
      profile = profiles.fetch(name)
      rights = profile.fetch("Entitlements")
      unless rights["application-identifier"] == "#{team}.#{id}" && rights["beta-reports-active"] &&
             rights.fetch("com.apple.security.application-groups", []).include?("group.#{APP_ID}")
        raise "Expected an App Store profile with the shared App Group for #{id}"
      end
      if name == "Mycroblog"
        raise "Missing Associated Domains for #{id}" unless rights["com.apple.developer.associated-domains"]
        if push
          raise "Missing production APNs entitlement for #{id}" unless rights["aps-environment"] == "production"
        else
          settings["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "$(inherited) BETA_WITHOUT_PUSH"
        end
        settings["CODE_SIGN_ENTITLEMENTS"] = "MycroblogBeta.entitlements"
        # Internal testing only. Reassess if encryption or distribution territories change.
        settings["INFOPLIST_KEY_ITSAppUsesNonExemptEncryption"] = "NO"
      end
      settings["CURRENT_PROJECT_VERSION"] = build
      settings["CODE_SIGN_STYLE"] = "Manual"
      settings["CODE_SIGN_IDENTITY"] = "Apple Distribution"
      settings["PROVISIONING_PROFILE_SPECIFIER"] = profile.fetch("UUID")
      mapping[id] = profile.fetch("UUID")
    end
    [spec, { signingStyle: "manual", teamID: team, provisioningProfiles: mapping,
             manageAppVersionAndBuildNumber: false, testFlightInternalTestingOnly: true }]
  end
end
