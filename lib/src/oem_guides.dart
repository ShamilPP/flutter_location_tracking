import 'models.dart';

/// Returns brand-specific instructions to disable OEM Smart Control,
/// Autostart restrictions, and sleeping-app killers on Android.
OemSetupGuide getOemSetupGuide(String manufacturer) {
  final brand = manufacturer.toLowerCase();
  if (brand.contains('oppo') ||
      brand.contains('realme') ||
      brand.contains('oneplus')) {
    return const OemSetupGuide(
      brandLabel: 'OnePlus / Oppo / Realme',
      steps: [
        'App Battery Usage: turn OFF "Smart Control" / "Optimize" and select "Don\'t optimize" / "Allow background activity".',
        'Auto-launch / Startup Manager: turn ON for this app.',
        'Recents screen: lock this app so it is not cleared automatically.',
        'Keep Power Saving / Super Power Saving Mode OFF while tracking.',
      ],
    );
  }
  if (brand.contains('xiaomi') ||
      brand.contains('redmi') ||
      brand.contains('poco')) {
    return const OemSetupGuide(
      brandLabel: 'Xiaomi / Redmi / POCO',
      steps: [
        'Battery saver: set this app to "No restrictions".',
        'Autostart: enable Background Autostart for this app.',
        'Recents screen: long-press this app and tap the Lock icon.',
        'Keep Battery Saver / Ultra Battery Saver OFF while tracking.',
      ],
    );
  }
  if (brand.contains('vivo') || brand.contains('iqoo')) {
    return const OemSetupGuide(
      brandLabel: 'Vivo / iQOO',
      steps: [
        'Background power consumption: allow "High background power consumption" / "Don\'t restrict".',
        'Autostart: enable for this app.',
        'Lock this app in Recents and keep Super Battery Saver OFF while tracking.',
      ],
    );
  }
  if (brand.contains('samsung')) {
    return const OemSetupGuide(
      brandLabel: 'Samsung',
      steps: [
        'Battery usage: set this app to "Unrestricted".',
        'Background usage limits: remove this app from "Sleeping apps" and "Deep sleeping apps" (add to "Never sleeping apps").',
        'Keep Power Saving / Ultra Power Saving Mode OFF while tracking.',
      ],
    );
  }
  if (brand.contains('huawei') || brand.contains('honor')) {
    return const OemSetupGuide(
      brandLabel: 'Huawei / Honor',
      steps: [
        'App launch: switch from Automatic to "Manage manually" and enable Auto-launch, Secondary launch, and Run in background.',
        'Keep Ultra Power Saving Mode OFF while tracking.',
      ],
    );
  }
  return const OemSetupGuide(
    brandLabel: 'Android Device',
    steps: [
      'Location: select "Allow all the time" and enable "Use precise location".',
      'Battery: set this app to "Unrestricted" / "Don\'t optimize" (turn off Smart Control / Adaptive restriction).',
      'Keep Battery Saver / Super Power Saving Mode OFF while tracking.',
    ],
  );
}
