#!/usr/bin/env bash

APP_HOME="$(cd -- "$(dirname -- "$0")" && pwd)"
GRADLE_ARGS=("$@")

if [[ "${1-}" == "port" ]]; then
    GRADLE_ARGS=("port")
    shift
    while (($#)); do
        case "$1" in
            --from) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-Pfrom=$2"); shift 2 ;;
            --to) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-Pto=$2"); shift 2 ;;
            --from-namespace) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-PfromNamespace=$2"); shift 2 ;;
            --to-namespace) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-PtoNamespace=$2"); shift 2 ;;
            --project) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-PprojectPath=$2"); shift 2 ;;
            --output) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-Poutput=$2"); shift 2 ;;
            --apply) GRADLE_ARGS+=("-Papply=true"); shift ;;
            --help|-h) GRADLE_ARGS+=("-Phelp=true"); shift ;;
            --dry-run) GRADLE_ARGS+=("-PdryRun=true"); shift ;;
            -P*|--info|--debug|--stacktrace|--no-daemon|--rerun-tasks|--quiet|-q) GRADLE_ARGS+=("$1"); shift ;;
            *) echo "Unknown port option: $1" >&2; exit 2 ;;
        esac
    done
elif [[ "${1-}" == "createPortModule" ]]; then
    GRADLE_ARGS=("createPortModule")
    shift
    while (($#)); do
        case "$1" in
            --from) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-Pfrom=$2"); shift 2 ;;
            --to) [[ $# -ge 2 ]] || { echo "Missing value for $1" >&2; exit 2; }; GRADLE_ARGS+=("-Pto=$2"); shift 2 ;;
            -P*|--info|--debug|--stacktrace|--no-daemon|--rerun-tasks|--quiet|-q) GRADLE_ARGS+=("$1"); shift ;;
            *) echo "Unknown createPortModule option: $1" >&2; exit 2 ;;
        esac
    done
fi

exec java ${JAVA_OPTS:-} ${GRADLE_OPTS:-} \
    -Dorg.gradle.appname=gradlew \
    -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \
    org.gradle.wrapper.GradleWrapperMain "${GRADLE_ARGS[@]}"
