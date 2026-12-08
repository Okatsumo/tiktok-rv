#!/usr/bin/env bash
# Decode and validate the configured release keystore. Print only its type.
set -euo pipefail

fail() {
  printf '::error::%s\n' "$1" >&2
  exit 1
}

[[ -n "${KEYSTORE_B64:-}" ]] || fail 'Set KEYSTORE_B64 to the Base64 of the original .p12 or .jks file.'
[[ -n "${KEYSTORE_PASSWORD:-}" ]] || fail 'Set KEYSTORE_PASSWORD to the password of that keystore.'
[[ -n "${KEY_ALIAS:-}" ]] || fail 'Set KEY_ALIAS to the alias of the signing key.'

keystore=$1
umask 077
if ! printf '%s' "$KEYSTORE_B64" | tr -d '\r\n' | base64 --decode > "$keystore" 2>/dev/null; then
  fail 'KEYSTORE_B64 is not valid Base64. Encode the original binary keystore file once.'
fi

case "$(od -An -N4 -tx1 "$keystore" | tr -d ' \n')" in
  feedfeed) type=JKS ;;
  30*) type=PKCS12 ;;
  *) fail 'KEYSTORE_B64 decodes to neither a binary JKS nor a PKCS#12 keystore. Encode the actual keystore file, without a data-URL prefix.' ;;
esac

keytool_args=(-J-Duser.language=en -J-Duser.country=US -list -storetype "$type" \
  -keystore "$keystore" -storepass:env KEYSTORE_PASSWORD)

if ! keytool "${keytool_args[@]}" >/dev/null 2>&1; then
  fail 'The decoded keystore could not be opened. Check KEYSTORE_PASSWORD and that KEYSTORE_B64 contains the complete original keystore.'
fi

if ! entry=$(keytool "${keytool_args[@]}" -v -alias "$KEY_ALIAS" 2>/dev/null); then
  fail 'KEY_ALIAS was not found in the decoded keystore.'
fi

if ! grep -q '^Entry type: PrivateKeyEntry' <<< "$entry"; then
  fail 'KEY_ALIAS must refer to a private signing key, not a certificate-only entry.'
fi

printf '%s\n' "$type"
