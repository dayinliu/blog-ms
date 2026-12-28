#!/usr/bin/env bash
# Run on the target host. Keep output private. No environment values or application logs.
set -euo pipefail
date -u +%FT%TZ
hostname
df -h /
free -h
docker version --format 'Docker {{.Server.Version}}'
docker compose ls
ids=$(docker ps -q)
if [[ -z "$ids" ]]; then
  echo 'No running containers in this Docker context' >&2
  exit 1
fi
while read -r id; do
  docker inspect --format '{{.Name}} {{.Config.Image}} {{.Image}} {{.State.Status}} restarts={{.RestartCount}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' "$id"
  docker inspect --format '{{range .Mounts}}{{println .Type .Source "->" .Destination}}{{end}}' "$id"
  image=$(docker inspect --format '{{.Image}}' "$id")
  docker image inspect --format 'digests={{json .RepoDigests}} revision={{with .Config.Labels}}{{index . "org.opencontainers.image.revision"}}{{end}}' "$image"
done <<< "$ids"
if command -v systemctl >/dev/null; then
  systemctl list-timers --all --no-pager | grep -Ei 'backup|dump|snapshot|restic' || true
fi
