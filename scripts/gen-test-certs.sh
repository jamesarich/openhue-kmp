#!/usr/bin/env bash
# Writes the synthetic TLS test chain to openhue/testResources/certs/ (needs OpenSSL 3.4+ for -not_before).
# The leaves mirror a real bridge leaf: v3, EC P-256, CN = bridge id in uppercase, serial = bridge id,
# BasicConstraints CA:FALSE and KeyUsage digitalSignature (both critical), EKU serverAuth, SKI, AKI, no SAN.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/openhue/testResources/certs"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"

cat > "$tmp/ext.cnf" <<'EOF'
[ca]
basicConstraints = critical, CA:TRUE
keyUsage = critical, keyCertSign, cRLSign
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid

[leaf]
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid, issuer
EOF

key() { openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$1"; }

# root <name> <CN>
root_ca() {
  key "$tmp/$1.key"
  openssl req -new -key "$tmp/$1.key" -subj "/C=NL/O=Test Hue/CN=$2" -config /dev/null -out "$tmp/$1.csr"
  openssl x509 -req -in "$tmp/$1.csr" -key "$tmp/$1.key" -set_serial 1 -sha256 \
    -not_before 20250101000000Z -not_after 20500101000000Z \
    -extfile "$tmp/ext.cnf" -extensions ca -out "$tmp/$1.pem"
}

# leaf <name> <CN> <issuer name or "self">
leaf() {
  local name="$1" cn="$2" issuer="$3"
  key "$tmp/$name.key"
  openssl req -new -key "$tmp/$name.key" -subj "/C=NL/O=Philips Hue/CN=$cn" -config /dev/null -out "$tmp/$name.csr"
  local signer=(-CA "$tmp/$issuer.pem" -CAkey "$tmp/$issuer.key")
  [ "$issuer" = self ] && signer=(-key "$tmp/$name.key")
  openssl x509 -req -in "$tmp/$name.csr" "${signer[@]}" -set_serial "0x$cn" -sha256 \
    -not_before 20250101000000Z -not_after 20380119031407Z \
    -extfile "$tmp/ext.cnf" -extensions leaf -outform DER -out "$out/$name.der"
}

root_ca test-root "test-root"
root_ca other-root "other-root"
leaf leaf-good 0017880000ABCDEF test-root
leaf leaf-wrong-cn 0017880000000000 test-root
leaf leaf-untrusted 0017880000ABCDEF self

cp "$tmp/test-root.pem" "$tmp/other-root.pem" "$out/"
# PKCS#8 PEM, the form okhttp-tls HeldCertificate.decode reads.
openssl pkcs8 -topk8 -nocrypt -in "$tmp/leaf-good.key" -out "$out/leaf-good.key"

for f in leaf-good leaf-wrong-cn leaf-untrusted; do
  openssl x509 -inform DER -in "$out/$f.der" -noout -subject -issuer
done
