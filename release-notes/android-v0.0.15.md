# Android 0.0.15

## Added

- **Several servers in one app.** The app now keeps every server you sign in to. Add one under **Settings → Connection → Add server**. Once there are two, a server button on Home switches between them without signing in again. Each server keeps its own library, history and sources, and Home remembers the source you last used on each.
- The server list shows whether each server is online, not reachable or needs a new sign-in. Removing a server from the list signs this device out of it; your history and library stay on that server.
- When a session expires or you unpair, the sign-in screen offers your other saved servers.

## Notes

- Switching servers closes a video that is still playing, including in picture-in-picture. Its last position is saved to the server it was playing from.
- Your current server is kept when you update; you don't need to sign in again.
