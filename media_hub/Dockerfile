# The Rust Media Hub's image: the binary is built on the PC, not here (no Rust toolchain on the Pi).
#   PC:  cargo zigbuild --release --target aarch64-unknown-linux-musl   (in code/media-hub/media_hub)
#        copy target/aarch64-unknown-linux-musl/release/media-hub next to this file on the Pi
#   Pi:  docker build -t media-hub-rs:<git sha> .   then that tag in /srv/home/compose.yaml
# Same ports (8765, 8766 HTTPS), volumes (/share, /ssl, /data/options.json) and files as the Go hub.
FROM alpine:3
# ffmpeg makes the music's small copies and waveforms; it only runs while converting.
RUN apk add --no-cache tzdata ffmpeg
COPY --chmod=755 media-hub /usr/bin/media-hub
# Home watch restarts the container when this check fails (GET /health), not only when it exits.
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:8765/health || exit 1
CMD ["/usr/bin/media-hub"]
