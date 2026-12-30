import 'package:flutter/material.dart';

/// Displays a Google Play-compliant prominent disclosure dialog explaining why
/// background location is needed before requesting `ACCESS_BACKGROUND_LOCATION`.
///
/// Returns `true` if the user accepted and chose to continue, `false` otherwise.
Future<bool> showLocationDisclosureDialog(
  BuildContext context, {
  required String appName,
  String? purpose,
  String confirmLabel = 'Continue',
  String cancelLabel = 'Not Now',
}) async {
  final body = purpose ??
      '$appName collects location data to enable continuous route tracking, '
          'distance calculation, and stop detection even when the app is closed '
          'or not in use while tracking is active.';

  final accepted = await showDialog<bool>(
    context: context,
    barrierDismissible: false,
    builder: (ctx) => AlertDialog(
      title: const Text('Background Location Disclosure'),
      content: Text(body),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(ctx).pop(false),
          child: Text(cancelLabel),
        ),
        FilledButton(
          onPressed: () => Navigator.of(ctx).pop(true),
          child: Text(confirmLabel),
        ),
      ],
    ),
  );

  return accepted == true;
}
