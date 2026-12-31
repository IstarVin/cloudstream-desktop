# Browser extension 0.1.1

## Fixed

- **The extension no longer wakes every minute.** It used to ask the server for your providers and devices each time it woke. Providers are now refreshed every 30 minutes, and devices are fetched when you open a list of them.

## Requirements and installation

Requires server 0.0.6 or newer and enabled providers. Chrome-family browsers can load the extracted Chrome zip through Developer mode. Firefox needs site access granted during setup; if the release contains an unsigned Firefox zip, use a temporary installation through about:debugging or a Firefox edition configured to allow unsigned add-ons.
