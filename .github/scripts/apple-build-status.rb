require 'openssl'
require 'base64'
require 'json'
require 'net/http'

key = OpenSSL::PKey.read(File.binread(ARGV.fetch(0)))
def records(path, query, key)
  uri = URI("https://api.appstoreconnect.apple.com/v1/#{path}")
  uri.query = URI.encode_www_form(query)
  now = Time.now.to_i
  enc = ->(value) { Base64.urlsafe_encode64(value, padding: false) }
  jwt = [{ alg: 'ES256', kid: ENV.fetch('KID').strip, typ: 'JWT' },
         { iss: ENV.fetch('ISS').strip, iat: now - 10, exp: now + 300, aud: 'appstoreconnect-v1' }].
        map { |part| enc.call(part.to_json) }.join('.')
  signature = OpenSSL::ASN1.decode(key.sign('SHA256',jwt)).value.map { |n| n.value.to_s(2).rjust(32,"\x00".b) }.join
  reply = Net::HTTP.get_response(uri, 'Authorization'=>"Bearer #{jwt}.#{enc.call(signature)}")
  return nil if reply.code == '429' || reply.code.start_with?('5')
  abort "Apple build status API returned HTTP #{reply.code}" unless reply.code == '200'
  JSON.parse(reply.body)
end

platform = ARGV.fetch(1).upcase
deadline = Time.now + 45 * 60
app_id = nil
loop do
  app_id ||= records('apps', {'filter[bundleId]'=>ENV.fetch('APP_ID')}, key)&.dig('data',0,'id')
  if app_id
    response = records('builds', {'filter[app]'=>app_id,'filter[version]'=>ENV.fetch('BUILD'),
      'include'=>'preReleaseVersion','limit'=>'100'}, key)
    versions = response&.fetch('included', []) || []
    build = response&.fetch('data', [])&.find do |row|
      version_id = row.dig('relationships','preReleaseVersion','data','id')
      versions.any? { |v| v['id'] == version_id && v.dig('attributes','platform') == platform &&
        v.dig('attributes','version') == ENV.fetch('VERSION') }
    end
    if build
      state = build.dig('attributes','processingState')
      puts "#{platform} #{ENV.fetch('VERSION')} (#{ENV.fetch('BUILD')}) processing state: #{state}"
      abort "Apple processing ended in #{state}" if %w[FAILED INVALID].include?(state)
      if state == 'VALID'
        File.open(ENV.fetch('GITHUB_STEP_SUMMARY'),'a') { |out| out.puts "#{platform} build #{build['id']} processed successfully." }
        break
      end
    end
  end
  abort 'Timed out waiting for the matching platform build to process.' if Time.now >= deadline
  sleep 45
end
