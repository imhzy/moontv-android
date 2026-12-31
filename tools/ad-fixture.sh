#!/bin/sh
# Reproducible VOD fixture. All media is generated locally and discarded on exit.
set -eu
work="$(mktemp -d)"
trap 'rm -f "$work"/*.m3u8 "$work"/main/*.ts "$work"/insert/*.ts; rmdir "$work/main" "$work/insert" "$work"' EXIT
mkdir "$work/main" "$work/insert"
cd "$work"
ffmpeg -loglevel error -f lavfi -i testsrc2=size=320x180:rate=10 -an -t 618 \
    -c:v libx264 -preset ultrafast -crf 35 -pix_fmt yuv420p -g 30 -sc_threshold 0 \
    -f hls -hls_time 3 -hls_playlist_type vod -hls_segment_filename "main/%d.ts" base.m3u8
for i in 0 1 2 3 4 5; do mv "main/$i.ts" "insert/$i.ts"; done

block() {
    for i in $(seq "$2" "$3"); do printf '#EXTINF:3.0,\n%s/%s.ts\n' "$1" "$i"; done
}
{
    printf '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n'
    block insert 0 5
    echo '#EXT-X-DISCONTINUITY'
    block main 6 105
    echo '#EXT-X-DISCONTINUITY'
    block insert 0 5
    echo '#EXT-X-DISCONTINUITY'
    block main 106 205
    echo '#EXT-X-DISCONTINUITY'
    block insert 0 5
    echo '#EXT-X-ENDLIST'
} > media.m3u8
printf '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=600000\nmedia.m3u8\n' > master.m3u8
sed '/^#EXT-X-DISCONTINUITY/d' media.m3u8 > unmarked.m3u8
python3 -m http.server 37921 --bind 127.0.0.1
