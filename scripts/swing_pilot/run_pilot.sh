#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
dataset="${1:?usage: run_pilot.sh <pinned-dataset.csv>}"
cd "$repo_root"

python3 scripts/swing_pilot/validate_dataset.py "$dataset"
mvn -q -f backend/pom.xml -DskipTests compile

m2_repo="${M2_REPO:-$HOME/.m2/repository}"
dependency_classpath="$(find "$m2_repo" -type f -name '*.jar' -print | paste -sd: -)"
classpath="backend/target/classes${dependency_classpath:+:$dependency_classpath}"
work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT

javac -cp "$classpath" -d "$work_dir" scripts/swing_pilot/PilotHarness.java
java -cp "$work_dir:$classpath" PilotHarness "$dataset"
