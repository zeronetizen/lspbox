# Provider cross-device research (2026-12-17)

Goal: real credential vault capability in the container. Add and
verify both work, and both can be completed from another device by
scanning a QR code.

## Protocol shape

Cross-device completion is the WebAuthn hybrid transport (caBLE v2,
now also called the Proximity Exchange Protocol):

1. Client platform shows a QR code encoding a `FIDO:/` URI: CBOR map
   with a compressed P-256 public key, a 16-byte QR secret, tunnel
   domain count, optional timestamp and operation hint, digit-encoded
   for QR efficiency.
2. The other device scans it and emits a BLE advertisement (service
   0xFFF9) carrying an encrypted proximity payload derived from the
   QR secret. This is the proximity proof.
3. Both sides connect to a tunnel service over WebSocket (well-known
   operators: Apple cable.auth.com, Google cable.ua5v.com, plus an
   assigned-domain list derived from a hash). CTAP2 messages run over
   an end-to-end encrypted Noise channel inside the tunnel.
4. One CTAP2 command per session: make-credential for add,
   get-assertion for verify. The credential itself is created and
   kept on the other device.

Newer variants add a direct BLE L2CAP data channel (CTAP 2.3) and
state-assisted transactions (remembered device, no QR rescan).

## Existing implementations

- LibreCaBLE (github.com/GN998/LibreCaBLE, Kotlin, GPL-3.0):
  standalone hybrid transport bridge for Android 14+, no Play
  Services dependency. Client Platform mode implements
  CredentialProviderService, shows FIDO:/ QR codes, scans BLE
  advertisements, binds caller origins, assembles WebAuthn
  responses. This is exactly the role our provider component needs
  for phase 3. Experimental proof of concept, no security audit.
- webauthn-authenticator-rs cable module (Rust): initiator and
  authenticator sides, based on Chromium behavior; notes the public
  spec omits details needed to interoperate.
- joostd/fido-hybrid-transport (Python, Apache-2.0): client,
  authenticator and self-hosted tunnel server for testing.
- baseman70/cable-uhid-bridge (Rust, Linux): QR + BLE + tunnel to
  iOS/Android phones, tested against iCloud Keychain.

## Open questions for our container

1. Does the container virtualization let a provider service register
   and receive begin-create / begin-get calls? (Phase 1 test,
   provider 0.1.0/0.2.0, awaiting on-device check.)
2. Can an app inside the container scan BLE advertisements
   (0xFFF9) through the virtualization layer? Host is Android 11;
   Bluetooth access from guest apps is unknown.
3. Tunnel reachability from the container network to the well-known
   tunnel domains.
4. Licensing: LibreCaBLE is GPL-3.0. User decided 2026-12-17 that
   GPL is fine since lspbox is public anyway. Reuse is the plan:
   integrate its client-platform mode into the provider component
   (or ship a fork as a sibling component), keeping GPL notices.

## Suggested order

1. Verify provider registration and local create/get (phase 1-2).
2. Probe BLE scan visibility inside the container with a minimal
   scanner screen in the provider app.
3. Decide reuse vs reimplement for the hybrid transport, then build
   QR display + tunnel + CTAP2 for add, then verify.
