#!/usr/bin/env bash
# Fixed owner-private pilot delivery; no cloud changes or broker access.
set -Eeuo pipefail
umask 077
stage=PRECHECK
trap 'printf "MIND_ML_FAILED_STAGE:%s\n" "$stage"' ERR
[[ $# == 1 && "$1" =~ ^[a-f0-9]{64}$ ]]
digest="$1"
source_sha=a1f29e8c027d8c2da9ef78829b685963089b1d83
[[ "$(id -u)" == 0 && "$(uname -m)" == aarch64 ]]
[[ "$(awk '/MemAvailable:/ {print $2}' /proc/meminfo)" -ge 1228800 ]]
[[ "$(df -Pk /var/lib | awk 'NR==2 {print $4}')" -ge 4194304 ]]
root=/var/lib/minttick/research-artifacts
install -d -m 700 "$root"
exec 8>"$root/.opportunity-delivery.lock"
flock -n 8
# Avoid re-running an already verified pilot on a release retry.
if [[ -f "$root/opportunity-${source_sha}.complete" ]]; then
  echo 'MIND_ML_ALREADY_COMPLETE'
  exit 0
fi
work=$(mktemp -d "$root/.opportunity-release.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
stage=ARTIFACT_FETCH
aws s3 cp "s3://aitrading-paper-releases-098859530205/releases/$source_sha/opportunity/$digest/bundle.tar" \
  "$work/bundle.tar" --region ap-south-1 --no-progress --only-show-errors
stage=ARTIFACT_INTEGRITY
printf '%s  %s\n' "$digest" "$work/bundle.tar" | sha256sum -c - >/dev/null
expected=$(printf '%s\n' image.tar.gz image-id.txt source-sha.txt python-base.txt run_opportunity_pilot.sh export_opportunity_pilot.sql | LC_ALL=C sort)
[[ "$(tar -tf "$work/bundle.tar" | LC_ALL=C sort)" == "$expected" ]]
python3 - "$work/bundle.tar" <<'PY'
import sys, tarfile
with tarfile.open(sys.argv[1]) as archive:
    members = archive.getmembers()
    assert len(members) == 6 and all(m.isfile() and "/" not in m.name for m in members)
PY
tar -xf "$work/bundle.tar" -C "$work"
[[ "$(cat "$work/source-sha.txt")" == "$source_sha" ]]
image=$(cat "$work/image-id.txt")
[[ "$image" =~ ^sha256:[a-f0-9]{64}$ ]]
[[ "$(cat "$work/python-base.txt")" =~ @sha256:[a-f0-9]{64}$ ]]
bash -n "$work/run_opportunity_pilot.sh"
stage=IMAGE_LOAD
docker load --input "$work/image.tar.gz" >/dev/null
[[ "$(docker image inspect "$image" --format '{{.Id}}')" == "$image" ]]
[[ "$(docker image inspect "$image" --format '{{.Architecture}}')" == arm64 ]]
stage=PRIVATE_TRAINING
started_ns=$(date +%s%N)
# Preserve the existing guard and avoid emitting any private training data or metrics to CI.
bash "$work/run_opportunity_pilot.sh" "$image" >"$work/training.log" 2>&1
stage=RECEIPT_VERIFY
python3 - "$root" "$source_sha" "$started_ns" <<'PY'
import hashlib, json, os, sys
from pathlib import Path
root, sha = Path(sys.argv[1]), sys.argv[2]
receipts = sorted(root.glob("opportunity-v1-*/output/model/pilot-receipt.json"),
                  key=lambda p: p.stat().st_mtime_ns, reverse=True)
receipts = [p for p in receipts if p.stat().st_mtime_ns >= int(sys.argv[3])]
assert len(receipts)==1
path=receipts[0]
r=json.loads(path.read_text())
assert r["status"]=="EXPLORATORY_RESEARCH_ONLY" and r["train_examples"]==6600
assert r["promotion_allowed"] is False and r["capital_authority"] is False
assert r["holdout_previously_observed"] is True
for name in ("LIGHTGBM","CATBOOST","STATISTICAL","UNCONDITIONAL"):
    assert r["reports"][name]["rows"]==6600
    assert 0<=r["reports"][name]["brier_score"]<=1
assert set(r["artifact_sha256"])=={"lightgbm.txt","catboost.cbm","statistical.json"}
for name,expected in r["artifact_sha256"].items():
    assert hashlib.sha256((path.parent/name).read_bytes()).hexdigest()==expected
marker=root/f"opportunity-{sha}.complete"
temp=marker.with_suffix(".tmp")
temp.write_text(json.dumps({"source_sha":sha,"receipt_sha256":hashlib.sha256(path.read_bytes()).hexdigest(),"receipt":str(path.relative_to(root))}))
os.chmod(temp,0o600)
os.replace(temp,marker)
PY
echo 'MIND_ML_PRIVATE_RECEIPT_VERIFIED'
