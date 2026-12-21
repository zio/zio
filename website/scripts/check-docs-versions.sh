#!/usr/bin/env bash
# check-docs-versions.sh: read-only check that every @zio.dev/<project> docs package pinned in
# website/package.json matches the project's latest release, and that zio.dev shows that version.
# Needs: gh (authenticated, read access is enough), jq, curl, npm. Writes Markdown to stdout.
# Exit code: 0 = all up to date, 1 = at least one row needs attention.
set -uo pipefail

PKG="${1:-website/package.json}"
UA="zio-docs-version-check"
LEGACY="zio2-interop-cats2"              # frozen legacy line: listed, not checked
declare -A MAVEN=( [zio-aws]="dev/zio/zio-aws-core_3" )   # projects without GitHub releases

# Latest release: GitHub's "latest" release (never a draft or a prerelease). For a project that
# publishes no GitHub releases, the <release> in its Maven Central metadata.
expected_version() {
  local repo="$1" tag
  tag=$(gh api "repos/zio/$repo/releases/latest" --jq .tag_name 2>/dev/null) && { echo "${tag#v}"; return; }
  [ -n "${MAVEN[$repo]:-}" ] && curl -fsS --max-time 30 "https://repo1.maven.org/maven2/${MAVEN[$repo]}/maven-metadata.xml" \
    | sed -n 's:.*<release>\(.*\)</release>.*:\1:p'
}

# Docs packages with a hash version (YYYY.M.D-<12 hex chars>) are built from that commit.
# They count as current when the commit is the release tag's commit or comes after it.
hash_is_current() {
  local repo="$1" version="$2" sha status
  sha="${version##*-}"
  status=$(gh api "repos/zio/$repo/compare/v$3...$sha" --jq .status 2>/dev/null) || return 1
  [ "$status" = "identical" ] || [ "$status" = "ahead" ]
}

# Most frequent version in the sbt dependency lines of a zio.dev page ("" if none).
live_version() {
  local p="$1" page v
  for page in "" "getting-started"; do
    v=$(curl -fsSL --max-time 30 -A "$UA" "https://zio.dev/$p/$page" 2>/dev/null \
      | sed 's/<[^>]*>//g; s/&quot;/"/g' \
      | grep -oE '"[a-z.]+" *%%%? *"[A-Za-z0-9_.-]+" *% *"[0-9][^"]*"' \
      | grep -oE '"[0-9][^"]*"$' | tr -d '"' | sort | uniq -c | sort -rn | awk 'NR==1{print $2}')
    [ -n "$v" ] && { echo "$v"; return; }
  done
}

bad=0
echo "| Project | Latest release | Pin | Newest npm docs | Shown on zio.dev | Status |"
echo "|---|---|---|---|---|---|"
for p in $(jq -r '.dependencies | keys[] | select(startswith("@zio.dev/")) | sub("@zio.dev/"; "")' "$PKG"); do
  pin=$(jq -r --arg k "@zio.dev/$p" '.dependencies[$k]' "$PKG")
  newest=$(npm view "@zio.dev/$p" time --json 2>/dev/null \
    | jq -r 'to_entries | map(select(.key != "created" and .key != "modified")) | sort_by(.value) | last.key')
  if [ "$p" = "$LEGACY" ]; then
    echo "| $p | (legacy line) | $pin | $newest | $(live_version "$p") | not checked |"; continue
  fi
  archived=$(gh api "repos/zio/$p" --jq .archived 2>/dev/null || echo missing)
  exp=$(expected_version "$p")
  live=$(live_version "$p")
  notes=()
  [ "$archived" = "true" ] && notes+=("repo archived")
  [ "$archived" = "missing" ] && notes+=("repo not found")
  if [ -z "$exp" ]; then notes+=("no release found")
  elif [[ "$pin" =~ ^[0-9]{4}\.[0-9]+\.[0-9]+-[0-9a-f]{12}$ ]]; then
    hash_is_current "$p" "$pin" "$exp" || notes+=("pin built before v$exp")
  elif [ "$pin" != "$exp" ]; then
    notes+=("pin $pin, release $exp")
    npm view "@zio.dev/$p@$exp" version >/dev/null 2>&1 || notes+=("no npm docs for $exp")
  fi
  if [ -z "$live" ]; then notes+=("no version on page")
  elif [ -n "$exp" ] && [ "$live" != "$exp" ]; then notes+=("zio.dev shows $live"); fi
  if [ ${#notes[@]} -eq 0 ]; then status="OK"
  else status="⚠ $(printf '%s; ' "${notes[@]}")"; status="${status%; }"; [ "${notes[*]}" != "no version on page" ] && bad=1; fi
  echo "| $p | ${exp:-?} | $pin | $newest | ${live:-–} | $status |"
done

# Is the last pin change live? site.yml deploys only on a zio/zio release or a manual run.
last_pin=$(gh api "repos/zio/zio/commits?sha=series/2.x&path=website/package.json&per_page=1" --jq '.[0].sha')
deployed=$(gh run list -R zio/zio -w site.yml -s success -L 1 --json headSha --jq '.[0].headSha')
status=$(gh api "repos/zio/zio/compare/$last_pin...$deployed" --jq .status 2>/dev/null)
echo
if [ "$status" = "identical" ] || [ "$status" = "ahead" ]; then
  echo "Deploy: the last pin change (${last_pin:0:11}) is live (deployed ${deployed:0:11})."
else
  echo "Deploy: ⚠ the last pin change (${last_pin:0:11}) is not deployed yet (last deploy ${deployed:0:11})."; bad=1
fi
# Open docs bump PRs; a PR whose version is already the pin has nothing left to do.
open=$(gh pr list -R zio/zio --state open -L 200 --json number,title,createdAt \
  --jq '.[] | select(.title | test("@zio\\.dev/")) | "\(.number)\t\(.createdAt[:10])\t\(.title)"' \
  | while IFS=$'\t' read -r n d t; do
      p=$(grep -oE '@zio\.dev/[a-z0-9-]+' <<<"$t" | head -1); v=$(grep -oE '[^ v]+$' <<<"$t")
      [ "$(jq -r --arg k "$p" '.dependencies[$k] // ""' "$PKG")" = "$v" ] && x=" (already the pin: can be closed)" || x=""
      echo "- #$n ($d) $t$x"
    done)
[ -n "$open" ] && { echo; echo "Open docs bump PRs:"; echo "$open"; }
exit $bad
