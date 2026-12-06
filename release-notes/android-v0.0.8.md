# Android 0.0.8

## Added

- Added QR code scanning and one-time sign-in links for pairing Android devices with a Cloudstream server.
- Added number-matching approval prompts, so the signed-in device can confirm the requesting device by choosing the code shown on it.
- Added in-app camera permission handling for QR scanning.

## Fixed

- Declining or mismatching a sign-in request now consumes the request and applies a cooldown to prevent repeated approval attempts.

## Upgrade

- For QR and number-matching device approval, use server 0.0.7 or newer.
