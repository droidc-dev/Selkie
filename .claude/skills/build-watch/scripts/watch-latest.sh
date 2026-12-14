#!/bin/bash
# watch-latest.sh [BASE_SHA] - block until Selkie's rolling `latest` release points at a
# different commit than BASE_SHA (default: where it points now), or a new tagged release
# appears. Prints one line and exits. Run it as a background task so you are woken when it
# fires; do not poll it.
repo=${SELKIE_REPO:-droidc-dev/Selkie}
latest() { gh release view latest -R "$repo" --json targetCommitish --jq .targetCommitish 2>/dev/null; }
tags() { gh release list -R "$repo" --limit 20 --json tagName --jq '[.[].tagName | select(. != "latest")] | sort | join(",")' 2>/dev/null; }
base=${1:-$(latest)}; known=$(tags)
[ -n "$base" ] || { echo "cannot read the latest release of $repo" >&2; exit 1; }
while true; do
  t=$(latest); n=$(tags)
  if [ -n "$t" ] && [ "$t" != "$base" ]; then echo "new rolling build: $t (was $base)"; exit 0; fi
  if [ -n "$n" ] && [ "$n" != "$known" ]; then echo "tagged releases changed: $n (was $known)"; exit 0; fi
  sleep "${INTERVAL:-300}"
done
