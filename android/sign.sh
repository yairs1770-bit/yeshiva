# Signs the release build with the permanent key. Without the secret, a branch build gets a key of its own, for checking only.
set -euo pipefail
BT=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
trap 'rm -f k.jks' EXIT
make_key() { keytool -genkeypair -keystore k.jks -alias app -keyalg RSA -keysize 2048 -validity 20000 -storepass:env PW -keypass:env PW -dname "CN=Nihul Kita" 2>/dev/null; }
if [ -z "${PW:-}" ]; then
  [ "$GITHUB_REF" != refs/heads/main ] || { echo "::error::The secret KITA_KEY_PASS is missing"; exit 1; }
  export PW=$(openssl rand -hex 16); make_key
else
  [ ${#PW} -ge 20 ] || { echo "::error::KITA_KEY_PASS is too short, 20 characters at least"; exit 1; }
  drafts=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases" --jq '.[] | select(.draft and .name == "signing-key") | .assets[] | select(.name == "key.enc") | .id')
  if [ -n "$drafts" ]; then
    gh api "repos/$GITHUB_REPOSITORY/releases/assets/$(head -1 <<< "$drafts")" -H 'Accept: application/octet-stream' > key.enc
    openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -in key.enc -out k.jks -pass env:PW || { echo "::error::KITA_KEY_PASS does not open the key"; exit 1; }
  elif [ "$GITHUB_REF" = refs/heads/main ]; then
    make_key   # the first time only
    openssl enc -aes-256-cbc -pbkdf2 -iter 600000 -salt -in k.jks -out key.enc -pass env:PW
    gh release create signing-key key.enc --draft --title signing-key --notes "The app's permanent key, encrypted. Do not delete: without it phones cannot be updated."
  else make_key; fi
  rm -f key.enc
fi
$BT/zipalign -f -p 4 android/app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
$BT/apksigner sign --ks k.jks --ks-pass env:PW --key-pass env:PW --out nihul-kita.apk aligned.apk
$BT/apksigner verify --print-certs nihul-kita.apk | grep SHA-256 | tee fingerprint.txt
cp nihul-kita.apk release.apk; cp android/app/build/outputs/apk/debug/app-debug.apk debug.apk
