# Android TV Remote v2: implementation notes (consult-1, 2026-11-28)

For `odd/tasks/lan-devices.md` T2. V = verified in the cited implementation or
schema; A = recommendation, not a protocol guarantee. Reverse-engineered
protocol, not an official Google specification.

Sources: [polo.proto](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/polo.proto),
[pairing.py](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/pairing.py),
[remotemessage.proto](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/remotemessage.proto),
[remote.py](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/remote.py),
[base.py framing](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/base.py),
[certificate_generator.py](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/certificate_generator.py),
[AOSP PoloChallengeResponse](https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/refs/heads/master/java/src/com/google/polo/pairing/PoloChallengeResponse.java),
[Home Assistant](https://www.home-assistant.io/integrations/androidtv_remote/),
[wire notes](https://github.com/Aymkdn/assistant-freebox-cloud/wiki/Google-TV-(aka-Android-TV)-Remote-Control-(v2)).

## Discovery, TLS, framing

- V: mDNS `_androidtvremote2._tcp`; pairing TLS on 6467, remote TLS on 6466.
- V: client cert: self-signed RSA-2048, e=65537, SHA-256, subject
  `CN=<client_name>`, DNS SAN with that name. Both ports present it; persist
  and reuse the same key + cert after pairing.
- V: the reference disables server cert/hostname verification. A: after
  pairing, pin the TV's public key and require re-pairing when it changes.
- V: framing on both channels = unsigned varint byte length + protobuf
  message; buffer partial reads, several messages per read. A: cap frame size.

## 1. Pairing (6467)

proto2; ints/enums wire type 0; strings/bytes/messages wire type 2.

```proto
enum Status { STATUS_OK = 200; STATUS_ERROR = 400; STATUS_BAD_CONFIGURATION = 401; STATUS_BAD_SECRET = 402; }
enum Role { ROLE_UNKNOWN = 0; INPUT = 1; OUTPUT = 2; }
enum EncodingType { ENC_UNKNOWN = 0; ALPHANUMERIC = 1; NUMERIC = 2; HEXADECIMAL = 3; QRCODE = 4; }
message Encoding { required EncodingType type = 1; required uint32 symbol_length = 2; }
message PairingRequest { required string service_name = 1; optional string client_name = 2; }
message PairingRequestAck { optional string server_name = 1; }
message Options { repeated Encoding input_encodings = 1; repeated Encoding output_encodings = 2; optional Role preferred_role = 3; }
message Configuration { required Encoding encoding = 1; required Role client_role = 2; }
message ConfigurationAck {}
message Secret { required bytes secret = 1; }
message SecretAck { required bytes secret = 1; }
message OuterMessage {
  required uint32 protocol_version = 1 [default = 1];
  required Status status = 2;
  optional PairingRequest pairing_request = 10;
  optional PairingRequestAck pairing_request_ack = 11;
  optional Options options = 20;
  optional Configuration configuration = 30;
  optional ConfigurationAck configuration_ack = 31;
  optional Secret secret = 40;
  optional SecretAck secret_ack = 41;
}
```

Exchange (V; outgoing `protocol_version=2`, `status=200`):
1. send `pairing_request{service_name:"atvremote", client_name:<name>}`;
2. on `pairing_request_ack` send `options{input_encodings:[{HEXADECIMAL,6}], preferred_role:INPUT}`;
3. on `options` send `configuration{encoding:{HEXADECIMAL,6}, client_role:INPUT}`;
4. on `configuration_ack` the TV shows a 6-hex code: get it from the owner;
5. send `secret{secret:<32-byte digest>}`; success = `secret_ack` with status 200
   (401 bad configuration, 402 bad secret). The reference does not verify
   `secret_ack.secret`.

PIN computation (V):

```text
nonce  = hexDecode(pin[2..5])        // two bytes
digest = SHA256(mag(clientModulus) || mag(clientExponent) ||
                mag(serverModulus) || mag(serverExponent) || nonce)
require digest[0] == hexDecode(pin[0..1])[0]
send all 32 bytes of digest
```

`mag()` = minimal unsigned big-endian magnitude (strip leading 0x00 from
`BigInteger.toByteArray()`, including the sign byte); never DER. 65537 ->
`01 00 01`. Server key = the peer certificate of the pairing TLS session.
Validate exactly six hex characters first.

## 2. Remote (6466)

proto3; all RemoteMessage fields are nested messages (wire type 2).

```proto
message DeviceInfo { string model = 1; string vendor = 2; int32 unknown1 = 3; string unknown2 = 4; string package_name = 5; string app_version = 6; }
message Configure { int32 code1 = 1; DeviceInfo device_info = 2; }
message SetActive { int32 active = 1; }
message PingRequest { int32 val1 = 1; int32 val2 = 2; }
message PingResponse { int32 val1 = 1; }
enum Direction { UNKNOWN_DIRECTION = 0; START_LONG = 1; END_LONG = 2; SHORT = 3; }
message KeyInject { int32 key_code = 1; Direction direction = 2; }
message Start { bool started = 1; }
message SetVolumeLevel { uint32 unknown1 = 1; uint32 unknown2 = 2; string player_model = 3; uint32 unknown4 = 4; uint32 unknown5 = 5; uint32 volume_max = 6; uint32 volume_level = 7; bool volume_muted = 8; }
message AppLinkLaunchRequest { string app_link = 1; }
message RemoteMessage {
  Configure remote_configure = 1;
  SetActive remote_set_active = 2;
  PingRequest remote_ping_request = 8;
  PingResponse remote_ping_response = 9;
  KeyInject remote_key_inject = 10;
  Start remote_start = 40;
  SetVolumeLevel remote_set_volume_level = 50;
  AppLinkLaunchRequest remote_app_link_launch_request = 90;
}
```

- V: the TV sends `remote_configure` first; reply with `remote_configure`
  carrying (TV code1 AND our features) and `device_info` (reference:
  unknown1=1, unknown2="1", package_name="atvremote", app_version="1.0.0").
- V: on `remote_set_active` reply `active=<negotiated mask>`; `remote_start`
  = session ready (its `started` reports power state).
- V: feature bits PING=1, KEY=2, IME=4, VOICE=8, POWER=32, VOLUME=64,
  APP_LINK=512; advertise only implemented ones (avoid IME: it can pop a
  "use the phone keyboard" screen).
- V: answer `remote_ping_request` with `remote_ping_response.val1 =
  request.val1` (TV pings ~5 s idle, drops after 3 missed; reference idle
  timeout 16 s).
- V: keys = `remote_key_inject{key_code, direction:SHORT}` with Android
  KeyEvent codes: power 26, volume up 24, down 25, mute 164, home 3, back 4,
  dpad up 19, down 20, left 21, right 22, center 23, play/pause 85.
- V: `remote_set_volume_level` is received state, not a command: use keys.
- V: deep links = `remote_app_link_launch_request{app_link:"https://www.youtube.com"}`;
  A: handling depends on the installed app.

## Pitfalls

- A: wait for the active handshake and `remote_start` before keys/links.
- A: deep standby, network isolation, OEM Remote Service versions and
  certificate changes can break connections; reconnect and report, do not
  assume power-on can wake an unreachable TV.
