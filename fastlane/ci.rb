require "base64"
require "tmpdir"
require_relative "beta"

platform, lane = ARGV
abort "Invalid beta lane" unless %w[package_beta beta firebase].include?(lane)

files = case platform
        when "ios"
          values = { "IOS_DISTRIBUTION_P12" => "certificate.p12" }
          Beta::PROFILES.each do |target, path|
            values[path.delete_suffix("_PATH")] = "#{target}.mobileprovision"
          end
          values["ASC_KEY"] = "AuthKey.p8" if lane == "beta"
          values
        when "android"
          values = { "ANDROID_KEYSTORE" => "upload.keystore" }
          values["PLAY_SERVICE_ACCOUNT"] = "play-service-account.json" if lane == "beta"
          values
        else
          abort "Invalid platform"
        end

if platform == "android"
  settings = Beta.firebase_settings(ENV.delete("FIREBASE_LOCAL_XML"))
  File.write(Beta::FIREBASE_SETTINGS, settings)
end

Dir.mktmpdir("mycroblog-beta") do |directory|
  files.each do |key, name|
    encoded = ENV.delete("#{key}_BASE64")
    abort "Missing #{key}_BASE64" if encoded.to_s.empty?
    path = File.join(directory, name)
    File.open(path, "wb", 0o600) { |file| file.write(Base64.strict_decode64(encoded.delete("\r\n"))) }
    ENV["#{key}_PATH"] = path
  end
  exit 1 unless system("bundle", "exec", "fastlane", platform, lane)
end
