#!/usr/bin/env bash
set -euo pipefail

APP_ID="me.azraftaohid.miniclient"
ARTIFACT_PREFIX="miniclient-android"
KEY_ALIAS_NAME="${KEY_ALIAS:-key0}"
EXPLICIT_ALIAS=false
[[ -n "${KEY_ALIAS:-}" ]] && EXPLICIT_ALIAS=true
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
KEYSTORE_FILE="${KEYSTORE_PATH:-${REPO_ROOT}/miniclient-release.jks}"

OUTPUT_DIR=""
SKIP_BUILD=false
CLEAN_BUILD=false
ALLOW_DIRTY=false

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Builds a signed, minified MiniClient release APK and packages the two files
ready for uploading to a GitHub release:
  - ${ARTIFACT_PREFIX}-v<versionName>-c<versionCode>.apk
  - ${ARTIFACT_PREFIX}-v<versionName>-c<versionCode>.apk.sha256

This script does not run unit, lint, or device tests. Run the required checks
before starting a release build (see docs/RELEASE.md and AGENTS.md).

Signs with key '${KEY_ALIAS_NAME}' from '$(basename "${KEYSTORE_FILE}")' in the repository root
(auto-detecting a single private key alias if '${KEY_ALIAS_NAME}' is absent unless --alias is passed).
The keystore and key passwords are prompted for on every run and are never
written to disk: they are passed to Gradle only through the environment of
that one process, with the Gradle daemon and configuration cache disabled.

Options:
  -k, --keystore PATH    Path to release keystore (default: \$KEYSTORE_PATH or miniclient-release.jks)
  -a, --alias ALIAS      Key alias inside the keystore (default: '${KEY_ALIAS_NAME}')
  -o, --output-dir DIR   Directory for output files (default: build/release/v<versionName>)
  --clean                Run ':app:clean' before ':app:assembleRelease'
  --skip-build           Skip ':app:assembleRelease' and package/verify the existing signed APK
                         (no password prompt)
  --allow-dirty          Skip the confirmation prompt if the git working tree is dirty
  -h, --help             Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -k|--keystore)
            if [[ $# -lt 2 || -z "$2" ]]; then
                echo "Error: $1 requires a keystore path." >&2
                exit 2
            fi
            KEYSTORE_FILE="$2"
            shift 2
            ;;
        -a|--alias)
            if [[ $# -lt 2 || -z "$2" ]]; then
                echo "Error: $1 requires a key alias." >&2
                exit 2
            fi
            KEY_ALIAS_NAME="$2"
            EXPLICIT_ALIAS=true
            shift 2
            ;;
        -o|--output-dir)
            if [[ $# -lt 2 || -z "$2" ]]; then
                echo "Error: $1 requires an output directory." >&2
                exit 2
            fi
            OUTPUT_DIR="$2"
            shift 2
            ;;
        --clean)
            CLEAN_BUILD=true
            shift
            ;;
        --skip-build)
            SKIP_BUILD=true
            shift
            ;;
        --allow-dirty)
            ALLOW_DIRTY=true
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Error: Unknown option '$1'." >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [[ "${CLEAN_BUILD}" == true && "${SKIP_BUILD}" == true ]]; then
    echo "Error: --clean and --skip-build cannot be used together." >&2
    exit 2
fi

find_sdk_dirs() {
    [[ -n "${ANDROID_HOME:-}" ]] && echo "${ANDROID_HOME}"
    [[ -n "${ANDROID_SDK_ROOT:-}" ]] && echo "${ANDROID_SDK_ROOT}"

    if [[ -f "${REPO_ROOT}/local.properties" ]]; then
        local sdk_dir
        sdk_dir="$(awk -F= '/^[[:space:]]*sdk\.dir[[:space:]]*=/{sub(/^[[:space:]]*sdk\.dir[[:space:]]*=[[:space:]]*/, ""); print; exit}' "${REPO_ROOT}/local.properties" | tr -d '\r')"
        sdk_dir="${sdk_dir//\\:/:}"
        sdk_dir="${sdk_dir//\\\\/\\}"
        [[ -n "${sdk_dir}" ]] && echo "${sdk_dir}"
    fi

    echo "${HOME}/Android/Sdk"
    echo "${HOME}/Library/Android/sdk"
}

find_first_sdk_dir() {
    local sdk_dir
    while IFS= read -r sdk_dir; do
        if [[ -n "${sdk_dir}" && -d "${sdk_dir}" ]]; then
            echo "${sdk_dir}"
            return 0
        fi
    done < <(find_sdk_dirs)
    return 1
}

find_build_tool() {
    local tool="$1"
    if command -v "${tool}" >/dev/null 2>&1; then
        command -v "${tool}"
        return 0
    fi

    local sdk_dir candidate
    while IFS= read -r sdk_dir; do
        [[ -d "${sdk_dir}/build-tools" ]] || continue
        candidate="$(find "${sdk_dir}/build-tools" -mindepth 2 -maxdepth 2 -name "${tool}" -type f 2>/dev/null | sort -V | tail -n 1)"
        if [[ -n "${candidate}" && -x "${candidate}" ]]; then
            echo "${candidate}"
            return 0
        fi
    done < <(find_sdk_dirs)

    return 1
}

resolve_java_home() {
    if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
        echo "${JAVA_HOME}"
        return 0
    fi
    local candidate
    candidate="$(find "${HOME}/.jdks" -mindepth 1 -maxdepth 1 -type d -name 'jbr-21*' 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -n "${candidate}" && -x "${candidate}/bin/java" ]]; then
        echo "${candidate}"
        return 0
    fi
    return 1
}

find_keytool() {
    local java_home="$1"
    if [[ -n "${java_home}" && -x "${java_home}/bin/keytool" ]]; then
        echo "${java_home}/bin/keytool"
        return 0
    fi
    if command -v keytool >/dev/null 2>&1; then
        command -v keytool
        return 0
    fi
    return 1
}

parse_metadata() {
    local metadata_file="$1"
    if command -v python3 >/dev/null 2>&1; then
        python3 - "${metadata_file}" <<'PY'
import json, sys

with open(sys.argv[1], "r", encoding="utf-8") as f:
    data = json.load(f)

elements = data.get("elements") or []
if len(elements) != 1:
    sys.stderr.write(f"Error: Expected 1 APK element in {sys.argv[1]}, found {len(elements)}.\n")
    sys.exit(1)

elem = elements[0]
fields = [
    str(data.get("applicationId", "")),
    str(data.get("variantName", "")),
    str(elem.get("versionName", "")),
    str(elem.get("versionCode", "")),
    str(elem.get("outputFile", "")),
]
print("\t".join(fields))
PY
    elif command -v jq >/dev/null 2>&1; then
        local count
        count="$(jq -r '.elements | length' "${metadata_file}")"
        if [[ "${count}" != "1" ]]; then
            echo "Error: Expected 1 APK element in ${metadata_file}, found ${count}." >&2
            return 1
        fi
        jq -r '[.applicationId, .variantName, .elements[0].versionName, (.elements[0].versionCode | tostring), .elements[0].outputFile] | @tsv' "${metadata_file}"
    else
        echo "Error: Need 'python3' or 'jq' to read '${metadata_file}'." >&2
        return 1
    fi
}

# Passwords live only in these shell variables (never exported, never logged)
# and are cleared on exit.
STORE_PW=""
KEY_PW=""
GRADLE_LOG=""
cleanup() {
    STORE_PW=""
    KEY_PW=""
    unset STORE_PW KEY_PW
    [[ -n "${GRADLE_LOG}" ]] && rm -f "${GRADLE_LOG}"
    return 0
}
trap cleanup EXIT

RESOLVED_JAVA_HOME="$(resolve_java_home || true)"
RESOLVED_ANDROID_HOME="${ANDROID_HOME:-}"
if [[ -z "${RESOLVED_ANDROID_HOME}" && -z "${ANDROID_SDK_ROOT:-}" && ! -f "${REPO_ROOT}/local.properties" ]]; then
    RESOLVED_ANDROID_HOME="$(find_first_sdk_dir || true)"
fi

# --- Preflight: Git status ---
GIT_BRANCH=""
GIT_COMMIT=""
if command -v git >/dev/null 2>&1 && git -C "${REPO_ROOT}" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    GIT_BRANCH="$(git -C "${REPO_ROOT}" symbolic-ref --short HEAD 2>/dev/null || echo "detached")"
    GIT_COMMIT="$(git -C "${REPO_ROOT}" rev-parse --short HEAD 2>/dev/null || echo "unknown")"
    echo "Repository: ${REPO_ROOT} (${GIT_BRANCH} @ ${GIT_COMMIT})"

    dirty_status="$(git -C "${REPO_ROOT}" status --porcelain)"
    if [[ -n "${dirty_status}" && "${ALLOW_DIRTY}" == false ]]; then
        echo
        echo "Warning: Working tree has uncommitted changes:"
        printf '%s\n' "${dirty_status}" | sed 's/^/  /'
        echo
        if [[ ! -t 0 ]]; then
            echo "Error: Refusing to build a release from a dirty working tree (commit/stash changes or pass --allow-dirty)." >&2
            exit 1
        fi
        read -r -p "Continue building release anyway? [y/N]: " confirm_dirty
        case "${confirm_dirty}" in
            y|Y|yes|YES) ;;
            *)
                echo "Cancelled."
                exit 0
                ;;
        esac
    fi
    echo
fi

# --- Signing credentials ---
if [[ "${SKIP_BUILD}" == false ]]; then
    if [[ ! -f "${KEYSTORE_FILE}" ]]; then
        echo "Error: Keystore not found at '${KEYSTORE_FILE}'." >&2
        echo "Place 'miniclient-release.jks' in the repository root or pass --keystore <path>." >&2
        exit 1
    fi
    if [[ ! -t 0 ]]; then
        echo "Error: Passwords must be typed at a terminal; stdin is not a TTY." >&2
        exit 1
    fi

    KEYTOOL="$(find_keytool "${RESOLVED_JAVA_HOME}" || true)"
    if [[ -z "${KEYTOOL}" ]]; then
        echo "Error: Could not find 'keytool'. Set JAVA_HOME to a JDK 21 installation." >&2
        exit 1
    fi

    echo "Keystore: ${KEYSTORE_FILE}"
    echo "Key alias: ${KEY_ALIAS_NAME}"
    while true; do
        read -r -s -p "Keystore password: " STORE_PW
        echo
        if [[ -z "${STORE_PW}" ]]; then
            echo "The keystore password cannot be empty."
            continue
        fi
        # -storepass:env reads the password from the environment of this one
        # keytool process, so it never appears in its argument list.
        if KT_STOREPASS="${STORE_PW}" "${KEYTOOL}" -list -keystore "${KEYSTORE_FILE}" \
            -storepass:env KT_STOREPASS -alias "${KEY_ALIAS_NAME}" >/dev/null 2>&1; then
            break
        fi
        if list_out="$(KT_STOREPASS="${STORE_PW}" "${KEYTOOL}" -list -keystore "${KEYSTORE_FILE}" \
            -storepass:env KT_STOREPASS 2>/dev/null)"; then
            detected_aliases=()
            while IFS= read -r a; do
                [[ -n "${a}" ]] && detected_aliases+=("${a}")
            done < <(awk -F',' '/PrivateKeyEntry/{print $1}' <<< "${list_out}")
            if [[ "${EXPLICIT_ALIAS}" == false && ${#detected_aliases[@]} -eq 1 ]]; then
                KEY_ALIAS_NAME="${detected_aliases[0]}"
                echo "Using key alias '${KEY_ALIAS_NAME}' from keystore."
                break
            fi
            echo "Error: Keystore unlocked, but alias '${KEY_ALIAS_NAME}' was not found." >&2
            if [[ ${#detected_aliases[@]} -gt 0 ]]; then
                echo "Available private key aliases: ${detected_aliases[*]} (re-run with --alias <name>)." >&2
            fi
            exit 1
        fi
        echo "Wrong keystore password, or the keystore has no key '${KEY_ALIAS_NAME}'. Try again (Ctrl+C to cancel)."
    done

    read -r -s -p "Key password for '${KEY_ALIAS_NAME}' (Enter to reuse the keystore password): " KEY_PW
    echo
    [[ -z "${KEY_PW}" ]] && KEY_PW="${STORE_PW}"
    echo
fi

# --- Build (no tests) ---
GRADLE_ENV=()
[[ -n "${RESOLVED_JAVA_HOME}" ]] && GRADLE_ENV+=("JAVA_HOME=${RESOLVED_JAVA_HOME}")
[[ -n "${RESOLVED_ANDROID_HOME}" ]] && GRADLE_ENV+=("ANDROID_HOME=${RESOLVED_ANDROID_HOME}")

APP_BUILD_DIR=""
if [[ "${SKIP_BUILD}" == false ]]; then
    BUILD_TASKS=()
    if [[ "${CLEAN_BUILD}" == true ]]; then
        BUILD_TASKS+=(":app:clean")
    fi
    BUILD_TASKS+=(":app:assembleRelease")

    echo "==> Building signed release APK (${BUILD_TASKS[*]})..."
    echo "    (No daemon and no configuration cache, so the passwords are not kept"
    echo "    in a long-lived process or in Gradle's on-disk cache; no tests are run.)"
    GRADLE_LOG="$(mktemp)"
    # The signing variables are set only in the environment of this Gradle
    # process (app/build.gradle.kts reads them); nothing else inherits them.
    env ${GRADLE_ENV[@]+"${GRADLE_ENV[@]}"} \
        KEYSTORE_PATH="${KEYSTORE_FILE}" \
        STORE_PASSWORD="${STORE_PW}" \
        KEY_ALIAS="${KEY_ALIAS_NAME}" \
        KEY_PASSWORD="${KEY_PW}" \
        "${REPO_ROOT}/gradlew" -p "${REPO_ROOT}" --no-daemon --no-configuration-cache \
        "${BUILD_TASKS[@]}" :app:properties --property buildDir 2>&1 | tee "${GRADLE_LOG}"
    STORE_PW=""
    KEY_PW=""
    APP_BUILD_DIR="$(awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' "${GRADLE_LOG}" | tr -d '\r')"
else
    echo "==> Locating existing release APK (--skip-build)..."
    APP_BUILD_DIR="$(env ${GRADLE_ENV[@]+"${GRADLE_ENV[@]}"} "${REPO_ROOT}/gradlew" -q -p "${REPO_ROOT}" :app:properties --property buildDir | awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' | tr -d '\r')"
fi

APP_BUILD_DIR="${APP_BUILD_DIR:-${REPO_ROOT}/app/build}"
APK_DIR="${APP_BUILD_DIR}/outputs/apk/release"
METADATA_FILE="${APK_DIR}/output-metadata.json"

if [[ ! -f "${METADATA_FILE}" ]]; then
    echo "Error: Release metadata not found at '${METADATA_FILE}'." >&2
    exit 1
fi

IFS=$'\t' read -r META_APP_ID META_VARIANT VERSION_NAME VERSION_CODE OUTPUT_FILE < <(parse_metadata "${METADATA_FILE}")

if [[ "${META_APP_ID}" != "${APP_ID}" ]]; then
    echo "Error: Unexpected applicationId '${META_APP_ID}' (expected '${APP_ID}')." >&2
    exit 1
fi
if [[ "${META_VARIANT}" != "release" ]]; then
    echo "Error: Unexpected variantName '${META_VARIANT}' (expected 'release')." >&2
    exit 1
fi
if [[ -z "${VERSION_NAME}" || -z "${VERSION_CODE}" || -z "${OUTPUT_FILE}" ]]; then
    echo "Error: Incomplete release metadata in '${METADATA_FILE}'." >&2
    exit 1
fi
if [[ "${OUTPUT_FILE}" == *unsigned* ]]; then
    echo "Error: Release APK '${OUTPUT_FILE}' is unsigned. Run without --skip-build with a valid keystore." >&2
    exit 1
fi

APK_PATH="${APK_DIR}/${OUTPUT_FILE}"
if [[ ! -f "${APK_PATH}" ]]; then
    echo "Error: Signed release APK not found at '${APK_PATH}'." >&2
    exit 1
fi

# --- Verify APK signature & manifest ---
APKSIGNER="$(find_build_tool apksigner || true)"
if [[ -z "${APKSIGNER}" ]]; then
    echo "Error: Could not find 'apksigner' in Android SDK build-tools. Cannot verify release signature." >&2
    exit 1
fi

APKSIGNER_PATH="${PATH}"
[[ -n "${RESOLVED_JAVA_HOME}" && -x "${RESOLVED_JAVA_HOME}/bin/java" ]] && APKSIGNER_PATH="${RESOLVED_JAVA_HOME}/bin:${PATH}"
if ! PATH="${APKSIGNER_PATH}" command -v java >/dev/null 2>&1; then
    echo "Error: Could not find 'java' to run apksigner. Set JAVA_HOME to a JDK." >&2
    exit 1
fi

echo
echo "==> Verifying APK signature..."
if ! VERIFY_OUTPUT="$(PATH="${APKSIGNER_PATH}" "${APKSIGNER}" verify --print-certs "${APK_PATH}" 2>&1)"; then
    echo "${VERIFY_OUTPUT}" >&2
    echo "Error: '${APK_PATH}' failed signature verification." >&2
    exit 1
fi
CERT_DN="$(grep -m 1 -E '^Signer #1 certificate DN:' <<< "${VERIFY_OUTPUT}" || true)"
CERT_SHA256="$(grep -m 1 -E '^Signer #1 certificate SHA-256 digest:' <<< "${VERIFY_OUTPUT}" || true)"
[[ -n "${CERT_DN}" ]] && echo "  ${CERT_DN}"
[[ -n "${CERT_SHA256}" ]] && echo "  ${CERT_SHA256}"

AAPT2="$(find_build_tool aapt2 || true)"
if [[ -n "${AAPT2}" ]]; then
    BADGING="$("${AAPT2}" dump badging "${APK_PATH}")"
    if grep -q '^application-debuggable$' <<< "${BADGING}"; then
        echo "Error: Built APK has android:debuggable=true; refusing to package as release." >&2
        exit 1
    fi
    EXPECTED_PKG="package: name='${APP_ID}' versionCode='${VERSION_CODE}' versionName='${VERSION_NAME}'"
    if ! grep -Fq "${EXPECTED_PKG}" <<< "${BADGING}"; then
        echo "Error: APK badging does not match output-metadata.json." >&2
        echo "Expected prefix: ${EXPECTED_PKG}" >&2
        grep -m 1 '^package:' <<< "${BADGING}" >&2 || true
        exit 1
    fi
fi

# --- Package GitHub release artifacts (.apk + .apk.sha256) ---
VERSION_TAG="v${VERSION_NAME#v}"
APK_NAME="${ARTIFACT_PREFIX}-${VERSION_TAG}-c${VERSION_CODE}.apk"
SHA_NAME="${APK_NAME}.sha256"

DEFAULT_OUTPUT=false
if [[ -z "${OUTPUT_DIR}" ]]; then
    OUTPUT_DIR="${REPO_ROOT}/build/release/${VERSION_TAG}"
    DEFAULT_OUTPUT=true
fi

mkdir -p "${OUTPUT_DIR}"
if [[ "${DEFAULT_OUTPUT}" == true ]]; then
    rm -f "${OUTPUT_DIR}/${ARTIFACT_PREFIX}-${VERSION_TAG}"-*.apk \
          "${OUTPUT_DIR}/${ARTIFACT_PREFIX}-${VERSION_TAG}"-*.apk.sha256
fi

FINAL_APK="${OUTPUT_DIR}/${APK_NAME}"
FINAL_SHA="${OUTPUT_DIR}/${SHA_NAME}"

cp -f "${APK_PATH}" "${FINAL_APK}"

echo
echo "==> Generating and verifying SHA-256 checksum..."
if command -v sha256sum >/dev/null 2>&1; then
    (
        cd "${OUTPUT_DIR}"
        sha256sum "${APK_NAME}" > "${SHA_NAME}"
        sha256sum -c "${SHA_NAME}"
    )
elif command -v shasum >/dev/null 2>&1; then
    (
        cd "${OUTPUT_DIR}"
        shasum -a 256 "${APK_NAME}" > "${SHA_NAME}"
        shasum -a 256 -c "${SHA_NAME}"
    )
else
    echo "Error: Neither 'sha256sum' nor 'shasum' is available to generate checksums." >&2
    exit 1
fi

APK_SIZE="$(du -h "${FINAL_APK}" | awk '{print $1}')"
SHA_CONTENT="$(cat "${FINAL_SHA}")"

echo
echo "========================================================================"
echo "GitHub release artifacts ready"
echo "========================================================================"
echo "Version:      ${VERSION_TAG} (versionCode ${VERSION_CODE})"
[[ -n "${GIT_COMMIT}" ]] && echo "Commit:       ${GIT_COMMIT} (${GIT_BRANCH})"
[[ -n "${CERT_SHA256}" ]] && echo "Signing cert: ${CERT_SHA256#*: }"
echo "Output dir:   ${OUTPUT_DIR}"
echo "Files:"
echo "  1) ${FINAL_APK} (${APK_SIZE})"
echo "  2) ${FINAL_SHA}"
echo
echo "SHA-256:"
echo "  ${SHA_CONTENT}"
echo
echo "Next steps (manual):"
echo "  1. Tag & push the release commit if not already tagged:"
echo "       git tag ${VERSION_TAG} && git push origin ${GIT_BRANCH:-main} ${VERSION_TAG}"
echo "  2. Upload both files to a GitHub release (draft or publish):"
echo "       gh release create ${VERSION_TAG} \\"
echo "         \"${FINAL_APK}\" \\"
echo "         \"${FINAL_SHA}\" \\"
echo "         --title \"${VERSION_TAG}\" --generate-notes --draft"
echo "========================================================================"
