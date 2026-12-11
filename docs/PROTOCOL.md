# AKAsend wire protocol v1

The same application protocol runs over both transports:

| Transport | Link | TLS |
|-----------|------|-----|
| Wi-Fi | TCP on the local network, receiver bound to its Wi-Fi IPv4 address on an ephemeral port | `SSLSocket` (platform Conscrypt) |
| Bluetooth Classic | Secure RFCOMM (`listenUsingRfcommWithServiceRecord` / `createRfcommSocketToServiceRecord`), service UUID `8844a371-08dd-4140-a6fc-45ff4105647e` | `SSLEngine` over the RFCOMM streams (`SslEngineStreams`) |

TLS 1.3 only. Server = receiver. No client certificates.

## 1. QR payload (temporary secret)

```
Wi-Fi:      akasend1;w;<ipv4>;<port>;<token>;<fingerprint>
Bluetooth:  akasend1;b;<token>;<fingerprint>
```

* `token`: 24 random bytes (192 bits, `SecureRandom`), base64url without padding (32 chars).
* `fingerprint`: SHA-256 of the receiver's DER certificate, base64url without padding (43 chars).
* `ipv4`: dotted literal only (never a host name, so nothing is ever resolved via DNS). Port 1024–65535.
* Parsing is strict: exact prefix and field count, canonical base64, exact lengths, max 200 chars. Anything else is rejected.
* The payload is never logged and never written to history.

## 2. Connection setup

1. Sender connects (TCP or RFCOMM).
2. TLS 1.3 handshake. The sender's `PinnedTrustManager` compares the SHA-256 of the presented leaf
   certificate with the scanned fingerprint (constant time). Mismatch → handshake aborts; nothing
   else is sent. TLS's CertificateVerify proves the receiver holds the matching private key.
3. Everything below is inside the authenticated, encrypted channel.

## 3. Framing

```
frame  = type:u8  length:u32 (big-endian)  payload[length]
string = len:u16  utf8[len]        (strict UTF-8; per-field byte limits)
```

`length` is checked against a per-type maximum **before** any payload is read:
DATA ≤ 64 KiB (non-empty), OFFER ≤ 512 KiB, everything else ≤ 4 KiB. Unknown types, truncated
payloads, trailing bytes and invalid UTF-8 are protocol errors that close the connection.

| Type | Name | Direction | Payload |
|------|------|-----------|---------|
| 0x01 | HELLO | S→R | version u16, token len u8 (=24), token, sender name (≤64 B) |
| 0x02 | HELLO_OK | R→S | version u16, receiver name (≤64 B) |
| 0x03 | OFFER | S→R | count u16 (1–1000), then per file: name (≤255 B), size i64 (−1 = unknown, else 0–1 TiB), MIME (≤127 B) |
| 0x04 | ACCEPT | R→S | – |
| 0x05 | DECLINE | R→S | reason u8 (1 user, 2 timeout, 3 insufficient space, 4 busy) |
| 0x06 | FILE_START | S→R | index u16 |
| 0x07 | DATA | S→R | 1–65536 bytes of file content |
| 0x08 | FILE_END | S→R | index u16, byte count i64, SHA-256 (32 B) |
| 0x09 | FILE_SKIP | S→R | index u16 (sender could not read the file) |
| 0x0A | FILE_RESULT | R→S | index u16, status u8, saved name |
| 0x0B | DONE | S→R | – |
| 0x0C | DONE_OK | R→S | – |
| 0x0D | CANCEL | both | reason u8 (1 user, 2 timeout, 3 storage full, 4 source changed, 5 internal) |
| 0x0E | ERROR | both | code u8 (1 protocol, 2 version, 3 invitation invalid, 4 expired, 5 used, 6 rate limited, 7 internal) |
| 0x0F | KEEPALIVE | both | – |

FILE_RESULT status: 0 saved, 1 digest mismatch, 2 size mismatch, 3 save failed, 4 storage full, 5 skipped by sender.

Sum of known sizes in an OFFER is capped at 4 TiB; acceptance is further bounded by free space.

## 4. Sequence

```
S: HELLO(v1, token, name)
R: consume token atomically ─ invalid/expired/used/locked → (1 s delay) ERROR, close
R: HELLO_OK
S: OFFER(files)
R: space check ─ too small → DECLINE(insufficient space)
R: shows names, count, known total to the user; waits ≤ 90 s
   (any frame other than CANCEL/KEEPALIVE here is a protocol violation → close; nothing is written)
R: ACCEPT | DECLINE
for each file i:
  S: FILE_START(i) DATA… FILE_END(i, n, sha256)     | FILE_SKIP(i)
  R: stream to private staging, hashing; abort the connection if bytes exceed the declared size
  R: verify n == bytes received == declared size (if known) and SHA-256 → commit to destination
  R: FILE_RESULT(i, status, savedName)              (KEEPALIVE every 5 s while exporting)
S: DONE
R: DONE_OK
```

The sender marks a file as delivered **only** after `FILE_RESULT(SAVED)`.

## 5. Invitations and rate limiting

* One current invitation per receive session; lifetime 3 minutes, then a new QR code is shown.
* `consume()` is synchronized: check + mark-used is atomic; a used token is remembered (by hash) and
  rejected as `USED`.
* After 5 failed presentations the store locks and receive mode closes; it must be reopened.
* Each failure is delayed by 1 s before the ERROR is sent.
* One connection is handled at a time; receive mode closes after 10 minutes or after one transfer.

## 6. Timeouts

| Phase | Limit |
|-------|-------|
| TCP connect / RFCOMM connect | 10 s / 20 s |
| TLS handshake | 15 s (Wi-Fi) / 30 s (Bluetooth) |
| HELLO, OFFER | 20 s, 30 s |
| Receiver decision | 90 s (auto-decline) |
| Sender waiting for decision | 120 s |
| Silence while data is expected | 30 s (KEEPALIVE resets) |
| A single blocked write | 30 s (watchdog aborts the transport) |

Cancellation sends CANCEL (bounded 1.5 s), then closes TLS (bounded 1 s) and the transport,
which unblocks any blocked read or write. Partially received files are deleted from staging.
