#!/usr/bin/env bash
set -euo pipefail
account_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ "$(uname -s)" == "Darwin" ]]; then
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE:-/var/run/docker.sock}"
  if [[ -z "${DOCKER_HOST:-}" ]]; then
    export DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
  fi
fi
audit_api_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../obs-audit-service" && pwd)"
mvn -B -ntp -f "$account_root/../obs-tls/pom.xml" install -DskipTests
mvn -B -ntp -f "$audit_api_root/pom.xml" -N install -DskipTests
mvn -B -ntp -f "$audit_api_root/api/pom.xml" install -DskipTests
mvn -B -ntp -f "$account_root/../obs-messaging-contract/pom.xml" install -DskipTests
mvn -B -ntp -f "$account_root/../obs-messaging/pom.xml" install -DskipTests
mvn -B -ntp -f "$account_root/pom.xml" verify
