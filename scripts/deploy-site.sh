#!/usr/bin/env bash
# Publishes site/ at https://halcyon.tel/slapster/: the home page, help, privacy
# policy and terms. The app and Google Play link to these.
#
# Where it goes is in local.properties, which isn't in git:
#   site.host=user@server
#   site.folder=/path/to/the/web/root/slapster
#   site.owner=user:group
# Only ever writes inside that folder, which has to be called "slapster", as the
# same server has other sites next to it.
#
# Styles, scripts and pictures are cached for a week. When one changes, give it a
# new name, such as slapster-2.css.
set -euo pipefail
cd "$(dirname "$0")/.."

setting() { sed -n "s/^site\.$1=//p" local.properties; }
host="$(setting host)" folder="$(setting folder)" owner="$(setting owner)"
[ -n "$host" ] && [ -n "$owner" ] && [ "$(basename "$folder")" = slapster ] || { echo "Set site.host, site.folder and site.owner in local.properties" >&2; exit 1; }

ssh "$host" "mkdir -p '$folder'"
rsync -rlt --delete --chmod=D755,F644 "$@" site/ "$host:$folder/"
ssh "$host" "chown -R '$owner' '$folder'"

# Everything has to be there, including what the pages use.
(cd site && find . -type f -printf '%P\n' | sed 's/index\.html$//' | sort) | while read -r file; do
    status="$(curl -s -o /dev/null -w '%{http_code}' "https://halcyon.tel/slapster/$file")"
    [ "$status" = 200 ] || echo "$status https://halcyon.tel/slapster/$file"
done
echo "Published https://halcyon.tel/slapster/"
