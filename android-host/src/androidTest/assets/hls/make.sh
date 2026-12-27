#!/bin/sh
# Makes the streams that HlsEngineTest downloads: a few seconds each, as small as they get.
set -e
cd "$(dirname "$0")"
rm -rf -- ts apart ac3 eac3 break ranges packed
picture="-f lavfi -i testsrc2=s=128x72:r=24"
sound="-f lavfi -i sine=440:r=44100"
x264="-c:v libx264 -preset veryfast -crf 40 -bf 2 -g 24 -pix_fmt yuv420p"
aac="-c:a aac -b:a 24k -ac 1"
hls="-f hls -hls_time 1 -hls_list_size 0 -hls_playlist_type vod"
make() { out=$1; shift; mkdir -p "$out"; ffmpeg -v error -y "$@"; }
make ts $picture $sound -t 4 $x264 $aac $hls -hls_segment_filename ts/%d.ts ts/index.m3u8
make ac3 $picture $sound -t 3 $x264 -c:a ac3 -b:a 32k -ac 1 $hls -hls_segment_filename ac3/%d.ts ac3/index.m3u8
make eac3 $picture $sound -t 3 $x264 -c:a eac3 -b:a 32k -ac 1 $hls -hls_segment_type fmp4 -hls_segment_filename eac3/%d.m4s eac3/index.m3u8
make ranges $picture $sound -t 3 $x264 $aac $hls -hls_segment_type fmp4 -hls_flags single_file ranges/index.m3u8
# Sound of its own, half a second late, which the fragments say themselves (frag_discont) as those of real packagers do.
make apart $picture -itsoffset 0.5 $sound -t 4 -map 0:v $x264 $hls -hls_segment_type fmp4 -hls_segment_options movflags=+frag_discont -hls_fmp4_init_filename v.mp4 -hls_segment_filename apart/v%d.m4s apart/v.m3u8 \
  -t 3.5 -map 1:a $aac $hls -hls_segment_type fmp4 -hls_segment_options movflags=+frag_discont -hls_fmp4_init_filename a.mp4 -hls_segment_filename apart/a%d.m4s apart/a.m3u8
make packed $sound -t 4 $aac -f segment -segment_time 1 -segment_format adts packed/%d.aac
make break $picture $sound -t 2 $x264 $aac $hls -hls_segment_filename break/a%d.ts break/a.m3u8
make break $picture $sound -t 2 $x264 $aac $hls -hls_segment_filename break/b%d.ts break/b.m3u8
{ grep -v ENDLIST break/a.m3u8; echo '#EXT-X-DISCONTINUITY'; sed -n '/EXTINF/,$p' break/b.m3u8; } > break/index.m3u8
rm break/a.m3u8 break/b.m3u8
{ echo '#EXTM3U'; echo '#EXT-X-TARGETDURATION:2'; for f in $(ls packed | sort -n); do printf '#EXTINF:1.0,\n%s\n' "$f"; done; echo '#EXT-X-ENDLIST'; } > packed/a.m3u8
master() { printf '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="s",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="%s"\n#EXT-X-STREAM-INF:BANDWIDTH=90000,RESOLUTION=64x36,AUDIO="s"\nnone.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=128x72,AUDIO="s"\n%s\n' "$1" "$2"; }
master a.m3u8 v.m3u8 > apart/index.m3u8
master a.m3u8 ../ts/index.m3u8 > packed/index.m3u8
