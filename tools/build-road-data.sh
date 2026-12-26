#!/usr/bin/env bash
# Build the road pack that lets PickMyRoute find routes on the phone with no signal.
#
#   tools/build-road-data.sh <work-dir> <us-state>...
#   tools/build-road-data.sh ~/scratch/roads vermont new-hampshire
#
# Needs Docker, about 2 GB of disk per state while it runs, and writes <work-dir>/roads.tar.
# Then: adb push roads.tar /sdcard/Android/data/com.stonecode.pickmyroute/files/roads.tar
set -euo pipefail
[ $# -ge 2 ] || { sed -n '2,9p' "$0"; exit 1; }
work=$(mkdir -p "$1" && cd "$1" && pwd); shift
# Keep in step with the Valhalla inside the valhalla-mobile version in gradle/libs.versions.toml.
image=ghcr.io/valhalla/valhalla:3.9.2

for state in "$@"; do
  [ -s "$work/$state.osm.pbf" ] ||
    curl -fL -o "$work/$state.osm.pbf" "https://download.geofabrik.de/north-america/us/$state-latest.osm.pbf"
done

docker run --rm --user "$(id -u):$(id -g)" -v "$work:/work" -w /work --entrypoint bash "$image" -c '
  set -e
  rm -rf tiles roads.tar
  valhalla_build_config --mjolnir-tile-dir /work/tiles --mjolnir-tile-extract /work/roads.tar \
    --mjolnir-timezone "" --mjolnir-admin "" > valhalla.json
  valhalla_build_tiles -c valhalla.json '"$(printf '/work/%s.osm.pbf ' "$@")"'
  valhalla_build_extract -c valhalla.json -v
  rm -rf tiles valhalla.json
'
ls -lh "$work/roads.tar"
