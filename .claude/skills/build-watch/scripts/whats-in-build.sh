#!/bin/bash
# whats-in-build.sh [FROM [TO]] - what a build contains compared with another.
#   FROM  Selkie commit of the installed build (default: found from the installed droidc commit)
#   TO    Selkie commit to compare with (default: the `latest` release)
# Works through the GitHub API only, so it does not need a clone or a working git.
sel=${SELKIE_REPO:-droidc-dev/Selkie}; eng=${DROIDC_REPO:-droidc-dev/droidc}
ref_at() { gh api "repos/$sel/contents/droidc.ref?ref=$1" --jq .content 2>/dev/null | base64 -d | tr -d '[:space:]'; }
to=${2:-$(gh release view latest -R "$sel" --json targetCommitish --jq .targetCommitish)}
from=$1
installed=$(droidc --version 2>/dev/null | sed -n 's/.*(\(.*\)).*/\1/p')
if [ -z "$from" ] && [ -n "$installed" ]; then
  # Newest Selkie commit on main whose droidc.ref starts with the installed droidc commit.
  for sha in $(gh api "repos/$sel/commits?path=droidc.ref&per_page=30" --jq '.[].sha'); do
    case "$(ref_at "$sha")" in "$installed"*) from=$sha; break;; esac
  done
fi
echo "installed droidc: ${installed:-unknown}"
echo "latest release:   $(gh release view latest -R "$sel" --json name,publishedAt --jq '"\(.name), published \(.publishedAt)"')"
[ -n "$from" ] || { echo "could not work out the installed Selkie commit; pass it as the first argument"; exit 1; }
echo "comparing Selkie ${from:0:7} (oldest build with the installed droidc) .. ${to:0:7}"
echo; echo "== Selkie changes (ci, test, docs and chore lines are filtered out)"
gh api "repos/$sel/compare/$from...$to" --jq '.commits[] | select((.parents|length)==1) | "\(.sha[0:7]) \(.commit.message | split("\n")[0])"' \
  | grep -v -P '^[0-9a-f]{7} ((ci|test|docs|build|style|refactor)(\(|:)|chore(\([a-z-]*\))?: (?!pin))' | cut -c1-140
a=$(ref_at "$from"); b=$(ref_at "$to")
echo; echo "== droidc ${a:0:7} .. ${b:0:7}"
[ "$a" = "$b" ] && echo "(unchanged)" || gh api "repos/$eng/compare/$a...$b" --jq '.commits[] | select((.parents|length)==1) | "\(.sha[0:7]) \(.commit.message | split("\n")[0])"' \
  | grep -v -E '^[0-9a-f]{7} (ci|test|docs|chore|build|style|refactor)(\(|:)' | cut -c1-140
echo; echo "== main ahead of the latest release"
gh api "repos/$sel/compare/$to...main" --jq '"\(.ahead_by) commits; newest: \(.commits[-1].commit.message // "none" | split("\n")[0])"'
gh run list -R "$sel" --branch main --workflow Android --limit 3 --json headSha,status,conclusion --jq '.[] | "  Android run \(.headSha[0:7]): \(.status) \(.conclusion)"'
