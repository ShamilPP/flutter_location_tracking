Pod::Spec.new do |s|
  s.name             = 'flutter_location_tracking'
  s.version          = '0.1.1'
  s.summary          = 'Native-first background location tracking plugin for Flutter with offline SQLite WAL queue.'
  s.description      = <<-DESC
Native-first background location tracking plugin for Flutter featuring pure
native Android (Java 17) and iOS (Swift) engines, offline SQLite WAL queuing,
motion-aware GPS sleep, geofence & accelerometer wakes, batch HTTP sync, and
OEM battery/power diagnostics.
                       DESC
  s.homepage         = 'https://github.com/ShamilPP/flutter_location_tracking'
  s.license          = { :file => '../LICENSE' }
  s.author           = { 'ShamilPP' => 'shamilxenia@gmail.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'Classes/**/*'
  s.resource_bundles = { 'flutter_location_tracking_privacy' => ['Resources/PrivacyInfo.xcprivacy'] }
  s.dependency 'Flutter'
  s.platform         = :ios, '13.0'
  s.pod_target_xcconfig = { 'DEFINES_MODULE' => 'YES', 'EXCLUDED_ARCHS[sdk=iphonesimulator*]' => 'i386' }
  s.swift_version    = '5.0'
end
