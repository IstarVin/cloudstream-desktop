# Server 0.2.0

## Changed

- **The web player checks a file's sound before playing it,** in Chrome and other Chromium browsers. A file whose audio the browser can't decode no longer runs silently before it is converted or swapped for another link.
- The server and the Docker image are distributed under the GPL-3.0, because they include the Cloudstream library. The source code stays under the MIT License. The licenses and the lists of libraries are linked under **Settings → General**, and are in the image under `/usr/share/doc/cloudstream-desktop/`.
- The parts of the server that run plugins moved into a shared module, which Android 0.2.0 also uses to run without a server.

## Fixed

- **Plugin settings that were never saved have the right type.** Under **Raw settings**, an on/off setting is a true/false choice, and it and numbers are saved as such. They used to be saved as text, which the plugin ignored.
