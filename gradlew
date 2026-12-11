#!/usr/bin/env bash

APP_HOME="$(cd -- "$(dirname -- "$0")" && pwd)"
GRADLE_ARGS=("$@")

if [[ "${1-}" == "port" ]]; then
    GRADLE_ARGS=("port")
    shift
    while (($#)); do
        case "$1" in
            --from) GRADLE_ARGS+=("-Pfrom=$2"); shift 2 ;;
            --to) GRADLE_ARGS+=("-Pto=$2"); shift 2 ;;
            --project) GRADLE_ARGS+=("-PprojectPath=$2"); shift 2 ;;
            --output) GRADLE_ARGS+=("-Poutput=$2"); shift 2 ;;
            --mapping-provider) GRADLE_ARGS+=("-PmappingProvider=$2"); shift 2 ;;
            --mapping-url) GRADLE_ARGS+=("-PmappingUrl=$2"); shift 2 ;;
            --apply) GRADLE_ARGS+=("-Papply=true"); shift ;;
            --fetch-mappings) GRADLE_ARGS+=("-PfetchMappings=true"); shift ;;
            --help|-h) GRADLE_ARGS+=("-Phelp=true"); shift ;;
            --dry-run) shift ;;
            *) echo "Unknown port option: $1" >&2; exit 2 ;;
        esac
    done
elif [[ "${1-}" == "createPortModule" ]]; then
    GRADLE_ARGS=("createPortModule")
    shift
    while (($#)); do
        case "$1" in
            --from) GRADLE_ARGS+=("-Pfrom=$2"); shift 2 ;;
            --to) GRADLE_ARGS+=("-Pto=$2"); shift 2 ;;
            *) echo "Unknown createPortModule option: $1" >&2; exit 2 ;;
        esac
    done
fi

exec java ${JAVA_OPTS:-} ${GRADLE_OPTS:-} \
    -Dorg.gradle.appname=gradlew \
    -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \
    org.gradle.wrapper.GradleWrapperMain "${GRADLE_ARGS[@]}"
