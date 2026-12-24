# Signs the release build with the permanent key, so a new version installs over the old one.
# The key lives in a draft release (only people who can edit the repository see drafts). The password here protects nothing; keytool asks for one.
set -euo pipefail
BT=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
trap 'rm -f k.jks' EXIT
export PW=nihul-kita
key=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases" --jq '.[] | select(.draft and .name == "signing-key") | .assets[] | select(.name == "k.jks") | .id')
if [ -n "$key" ]; then
  gh api "repos/$GITHUB_REPOSITORY/releases/assets/$(head -1 <<< "$key")" -H 'Accept: application/octet-stream' > k.jks
else
  keytool -genkeypair -keystore k.jks -alias app -keyalg RSA -keysize 2048 -validity 20000 -storepass:env PW -keypass:env PW -dname "CN=Nihul Kita" 2>/dev/null
  if [ "$GITHUB_REF" = refs/heads/main ]; then   # the first time only
    gh release create signing-key k.jks --draft --title signing-key --notes "The app's permanent key. Do not delete and do not publish: without it phones cannot be updated."
  fi
fi
$BT/zipalign -f -p 4 android/app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
$BT/apksigner sign --ks k.jks --ks-pass env:PW --key-pass env:PW --out nihul-kita.apk aligned.apk
$BT/apksigner verify --print-certs nihul-kita.apk | grep SHA-256 | tee fingerprint.txt
cp nihul-kita.apk release.apk; cp android/app/build/outputs/apk/debug/app-debug.apk debug.apk
