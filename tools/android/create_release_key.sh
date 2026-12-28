#!/usr/bin/env bash
# Creates the private key that signs the release versions of the app. Run it once, by hand, on the build laptop:
#
#   tools/android/create_release_key.sh
#
# Android only accepts an update that is signed with the same key, so a lost key means no more updates, ever.
# The key goes to ~/.local/share/scar-pirates/release/, its password only to the desktop's encrypted keyring.
# Neither is ever in the repository. To build with it, link the settings that this script writes:
#
#   ln -sfn ~/.local/share/scar-pirates/release/secure.properties android/app/secure.properties
set -euo pipefail

DIR="${1:-$HOME/.local/share/scar-pirates/release}"
KEY="$DIR/release.p12"
SETTINGS="$DIR/secure.properties"
ALIAS=release
MIN_LENGTH=16

for tool in keytool secret-tool; do
  command -v "$tool" >/dev/null || { echo "Missing: $tool (secret-tool is in the package libsecret-tools)" >&2; exit 1; }
done
if [[ -e "$KEY" ]]; then
  echo "There is a key already. It is never replaced: $KEY" >&2
  exit 1
fi

echo "Create a password in your password manager first, at least $MIN_LENGTH characters. It is not shown here."
IFS= read -rsp "Password: " PASSWORD; echo
IFS= read -rsp "Again:    " AGAIN; echo
[[ "$PASSWORD" == "$AGAIN" ]] || { echo "The two are not the same. Nothing was created." >&2; exit 1; }
(( ${#PASSWORD} >= MIN_LENGTH )) || { echo "Too short. Nothing was created." >&2; exit 1; }
unset AGAIN

umask 077
mkdir -p "$DIR"
PART="$KEY.part"
rm -f "$PART"
trap 'rm -f "$PART"' EXIT

# The password goes through the environment of keytool alone: arguments are visible to every process.
KEY_PASSWORD="$PASSWORD" keytool -genkeypair -storetype PKCS12 -keystore "$PART" -alias "$ALIAS" \
  -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Android release" -storepass:env KEY_PASSWORD
printf %s "$PASSWORD" | secret-tool store --label="App release key" app scar-pirates key "$KEY"
unset PASSWORD

# Read back the way a build does it, before the key gets its final name.
KEY_PASSWORD="$(secret-tool lookup app scar-pirates key "$KEY")" \
  keytool -list -v -keystore "$PART" -alias "$ALIAS" -storepass:env KEY_PASSWORD | grep -E 'SHA256:|until:'
mv -n "$PART" "$KEY"

cat > "$SETTINGS" <<EOF
// Read by android/groovy/application-signing.gradle. The password comes from the keyring, which must be unlocked.
def password = ['secret-tool', 'lookup', 'app', 'scar-pirates', 'key', '$KEY'].execute().text
ext {
  spropStoreFile = '$KEY'
  spropStorePassword = password
  spropKeyAlias = '$ALIAS'
  spropKeyPassword = password
}
EOF

echo
echo "The key is ready: $KEY"
echo "Now put this file in your password manager, next to its password. Without that copy, a dead laptop ends all updates."
