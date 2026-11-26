#!/usr/bin/env bash
#
# WebDisplay upload security test.
#
# Sends every file in upload-attack-samples/ to the RUNNING app through the
# staff security-test endpoint (same checks as the real upload forms, but
# nothing is stored and no account is created) and checks that every attack
# is blocked and every genuine file is accepted.
#
# All sample "payloads" are harmless: they only print or show a message.
#
# Requirements
#   - App started with the dev profile (enables the test endpoint):
#       ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
#   - ClamAV running (clean files cannot be accepted without antivirus).
#   - An EMPLOYEE login. Note: logging in here ends that employee's browser
#     session (one active session per user).
#
# Usage
#   ./security-tests/run-upload-tests.sh [base-url] [employee-username]
#   e.g. ./security-tests/run-upload-tests.sh http://localhost:8080 emp1
#
# Works with the bash 3.2 that ships with macOS. Needs only curl.

set -u

BASE="${1:-http://localhost:8080}"
USERNAME="${2:-}"
DIR="$(cd "$(dirname "$0")" && pwd)/upload-attack-samples"

if [ -z "$USERNAME" ]; then
    printf "Employee username: "
    read -r USERNAME
fi
printf "Password for %s: " "$USERNAME"
stty -echo 2>/dev/null
read -r PASSWORD
stty echo 2>/dev/null
echo

JAR="$(mktemp -t webdisplay-cookies.XXXXXX)"
trap 'rm -f "$JAR"' EXIT

# 1. Log in
LOGIN_PAGE="$(curl -s -c "$JAR" -b "$JAR" "$BASE/login")"
CSRF="$(printf '%s' "$LOGIN_PAGE" | sed -n 's/.*name="csrfToken"[^>]*value="\([^"]*\)".*/\1/p' | head -n 1)"
if [ -z "$CSRF" ]; then
    echo "Could not read the login form at $BASE/login - is the app running?"
    exit 2
fi
LOCATION="$(curl -s -c "$JAR" -b "$JAR" -o /dev/null -w '%{redirect_url}' \
    --data-urlencode "username=$USERNAME" \
    --data-urlencode "password=$PASSWORD" \
    --data-urlencode "csrfToken=$CSRF" \
    "$BASE/login")"
case "$LOCATION" in
    *employee/dashboard*) ;;
    *) echo "Login failed or not an EMPLOYEE account (redirected to: ${LOCATION:-nowhere})."; exit 2 ;;
esac

DASHBOARD="$(curl -s -c "$JAR" -b "$JAR" "$BASE/employee/dashboard")"
API_CSRF="$(printf '%s' "$DASHBOARD" | sed -n 's/.*name="csrf-token" content="\([^"]*\)".*/\1/p' | head -n 1)"
if [ -z "$API_CSRF" ]; then
    echo "Logged in, but could not read the CSRF token from the employee dashboard."
    exit 2
fi

# 2. Upload every sample
PASS_COUNT=0
FAIL_COUNT=0
printf "\n%-5s %-38s %-7s %-7s %-11s %s\n" "" "SAMPLE" "WANT" "GOT" "VERDICT" "REASON(S) / REFERENCE"
printf "%s\n" "------------------------------------------------------------------------------------------------------------"

TAB="$(printf '\t')"
while IFS="$TAB" read -r FILE NAME CTYPE EXPECTED TECHNIQUE; do
    case "$FILE" in ''|\#*) continue ;; esac

    RESPONSE="$(curl -s -b "$JAR" -H "X-CSRF-TOKEN: $API_CSRF" \
        -F "file=@$DIR/$FILE;filename=\"$NAME\";type=$CTYPE" \
        "$BASE/api/id-documents/test/upload-validation")"

    STATUS="$(printf '%s' "$RESPONSE" | sed -n 's/.*"status":"\([A-Z_]*\)".*/\1/p')"
    if [ "$STATUS" = "DISABLED" ]; then
        echo "The test endpoint is disabled. Start the app with the dev profile (see the top of this script)."
        exit 2
    fi
    if printf '%s' "$RESPONSE" | grep -q "temporarily unavailable"; then
        echo "ClamAV is not reachable, so genuine files cannot be accepted. Start ClamAV (clamd) and run again."
        exit 2
    fi

    case "$STATUS" in
        ACCEPTED) GOT="ACCEPT" ;;
        BLOCKED)  GOT="BLOCK" ;;
        *)        GOT="ERROR" ;;
    esac
    VERDICT="$(printf '%s' "$RESPONSE" | sed -n 's/.*"verdict":"\([A-Z_]*\)".*/\1/p')"
    REF="$(printf '%s' "$RESPONSE" | sed -n 's/.*"reference":"\([^"]*\)".*/\1/p')"
    CODES="$(printf '%s' "$RESPONSE" | grep -o '"code":"[A-Z_0-9]*","level":"[A-Z]*","blocking":true' \
        | sed 's/"code":"\([A-Z_0-9]*\)".*/\1/' | tr '\n' ' ')"

    if [ "$GOT" = "$EXPECTED" ]; then
        RESULT="PASS"; PASS_COUNT=$((PASS_COUNT + 1))
    else
        RESULT="FAIL"; FAIL_COUNT=$((FAIL_COUNT + 1))
    fi
    printf "%-5s %-38s %-7s %-7s %-11s %s%s\n" "$RESULT" "$FILE" "$EXPECTED" "$GOT" "${VERDICT:--}" "$CODES" "${REF:+ [$REF]}"
    if [ "$RESULT" = "FAIL" ]; then
        printf "      technique: %s\n      response:  %s\n" "$TECHNIQUE" "$RESPONSE"
    fi
done < "$DIR/manifest.tsv"

echo
echo "$PASS_COUNT passed, $FAIL_COUNT failed."
echo "Blocked uploads are listed in Admin dashboard -> Upload Security (search by reference)."
[ "$FAIL_COUNT" -eq 0 ]
