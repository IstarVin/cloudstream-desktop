#!/bin/sh
# Seeds the config on the first start (the volume starts empty), then runs the server.
set -e
conf="$XDG_CONFIG_HOME/cloudstream-desktop/config.toml"
if [ ! -f "$conf" ]; then
    mkdir -p "$(dirname "$conf")"
    cp /app/default-config.toml "$conf"
fi
# A bind mount owned by another uid leaves the app user unable to write downloads; say so instead of failing every one.
dl="${CLOUDSTREAM_DOWNLOAD_DIR:-/downloads}"
if [ ! -d "$dl" ] || [ ! -w "$dl" ]; then
    echo "WARNING: $dl isn't writable by $(id -un) (uid $(id -u)); downloads will fail. Make the mounted folder writable for uid $(id -u), e.g. chown $(id -u) <host folder>." >&2
fi
# JAVA_OPTS replaces the default heap limit (e.g. JAVA_OPTS="-Xmx2g").
# shellcheck disable=SC2086 # JAVA_OPTS is a list of options
exec java --enable-native-access=ALL-UNNAMED ${JAVA_OPTS:--Xmx1g} -XX:G1PeriodicGCInterval=300000 -XX:MaxHeapFreeRatio=30 -XX:MinHeapFreeRatio=10 -jar /app/cloudstream-desktop.jar "$@"
