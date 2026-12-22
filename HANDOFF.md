# HANDOFF (2026-12-22, 1.4) — AM01에서 거실 TCL TV(안드로이드 11) 실측 순서
TV 주소는 집 공유기 기준(지난번 192.168.0.118). 결과는 항목마다 됨/안 됨과 `info` 한 줄을 적어 주세요.
수신기 명령은 TCP 8765 한 줄씩: `printf 'info\n' | nc -q1 TV 8765`

0. 설치(덮어쓰기, 같은 서명): `adb install -r apk/fliptv-receiver.apk` 뒤 접근성 껐다 켜기(README 메모대로). `info` → version=1.4 확인.
1. 비교 기준: `adb off` 후 `info`가 keys=fallback 인지. 넷플릭스·TV 홈에서 `key down`/`key ok` 안 되는 것 재확인.
2. 시도 A — TV 리모컨 서비스(디버깅 불필요)
   - `nc -z TV 6466; nc -z TV 6467` 로 포트 확인(둘 다 열려야 함). 닫혀 있으면 A는 이 TV에서 불가.
   - `atv pair` → TV 화면에 코드 6자리 뜸(`adb exec-out screencap -p > s.png`로 읽기) → `atv code XXXXXX` → `atv status`가 ready.
   - `info`가 keys=atv. TV 홈·넷플릭스·SmartTube에서 key up/down/left/right/ok/back/home, 재생 중 ok(일시정지).
   - 수신기 재시작(접근성 껐다 켜기) 뒤 코드 없이 다시 ready 되는지.
3. 시도 B — 플립TV 키 입력(디버깅 불필요)
   - `atv off`. `adb shell ime enable com.fliptv.receiver/.KeyIme && adb shell ime set com.fliptv.receiver/.KeyIme` (사용자는 TV 설정 › 키보드에서 같은 걸 고름).
   - `info`가 ime=ready keys=ime. 위와 같은 키 시험(home은 시스템 키라 기존 방식). 넷플릭스 검색칸에서 `text 오징어` 들어가는지.
   - 끝나면 원래 키보드로: `adb shell ime set <원래 값>` (`adb shell settings get secure default_input_method`로 미리 적어 두기).
4. 묶기 확인: `adb on`(디버깅 연결) 상태에서 keys=adb 로 바뀌는지, `adb off` 하면 atv/ime로 내려가는지.
5. 음성(폰 리모컨 1.4, 사용자 API 키): "유튜브에서 뉴진스 틀어줘", "넷플릭스 켜고 아래로 세 칸 내려서 틀어줘", "볼륨 세 칸 올려줘"를 keys=adb / atv / ime / fallback 에서 각각. 걸린 시간과 성공 여부.

## 1.4 실측 결과 (2026-12-22, AM01 검수 세션)
- 0 설치: 됨. 원래 키보드 `com.tcl.inputmethod.international/.T_IME`. 시험 내내 강제 종료 없음.
- 1 기준(keys=fallback): 넷플릭스 key down/ok `err nothing to select`, TV 홈 key ok `err click failed`.
- 2 시도 A(TV 리모컨 서비스): 안 됨. 6466·6467 열림, 코드 표시 됨. 코드 두 번(AA6353, 035C7A) 모두 checking 뒤 needs-pair(wrong-code 아님, TV 코드 창 닫힘). TV logcat에 6467 접속(TLSv1.3)은 있고 6466 접속 기록 없음. 코드 입력 약 1초 뒤 TV keystore가 `atvremote-…` 키·인증서 삭제. 수신기 쪽 로그 없음 → 다음 시도 땐 단계별 로그 필요.
- 3 시도 B(플립TV 키 입력): 됨. TV 홈 방향키·홈, 넷플릭스 이동·확인·재생·일시정지/재개·뒤로, SmartTube 4방향·확인·뒤로. 안 됨: 넷플릭스 검색칸 text(`err no text field`, mServedView=null, inputType=0x0 — 넷플릭스가 시스템 입력칸을 안 엶). SmartTube 재생 중 확인 일시정지 안 됨(adb 확인키도 같음 → 앱 동작).
- 4 전환: adb on → keys=adb(허용 창 없음), adb off → keys=ime. atv로 내려가는지는 미확인.
- 정리: 키보드 T_IME로 복귀, 키 입력 비활성, 디버깅 켬(`keys=adb`).

## 1.5 시험 순서 (수신기만 1.5)
0. `adb install -r apk/fliptv-receiver.apk`, 접근성 껐다 켜기, `info` version=1.5. 원래 키보드 값 다시 적어 두기.
1. 시도 A 다시: `adb off`, `atv forget`, `atv pair` → screencap으로 코드 읽기 → `atv code XXXXXX` → 1분 동안 `atv status`를 5초마다. ready가 되면 keys=atv로 TV 홈·넷플릭스·SmartTube 방향키·확인·뒤로·홈, 수신기 재시작 뒤 코드 없이 다시 붙는지.
   - 안 되면 `printf 'atv log\n' | nc -q2 TV 8765` 전체와 같은 시각 TV logcat(AtvRemote·keystore·ssl 줄)을 그대로 적기.
2. SmartTube 재생 중 일시정지 비교(영상 재생 중, 매번 재생 상태로 돌려 놓고):
   - 사용자에게 TV 실제 리모컨 확인키를 한 번 눌러 달라고 하고, 바로 `adb shell dumpsys input | grep -A12 RecentQueue`(없으면 `getevent -lt` 켜 둔 채 눌러 달라고 하기)로 진짜 키의 keyCode·source·deviceId·scanCode·누름 시간 적기.
   - 우리 키 각각 한 번씩: `rawkey adb keyboard 23`, `rawkey adb dpad 23`, `rawkey adb gamepad 23`, `rawkey adb dpad 66`, (`ime set` 후) `rawkey ime 23 0`, `rawkey ime 23 120 dpad`, (A가 되면) `rawkey atv 23`. 각각 멈췄는지.
3. 정리: 키보드 원래 값으로, 키 입력 비활성, 디버깅은 시작 때처럼.

## 1.5 실측 결과 (2026-12-22, AM01 → 거실 TCL TV, 안드로이드 11)
0. 설치 **됨**: `adb install -r` 성공, 접근성 껐다 켬, `info` version=1.5. 시작 상태 `adb=ready keys=adb`, 원래 키보드 `com.tcl.inputmethod.international/.T_IME`.
1. 시도 A(TV 리모컨 서비스) **안 됨**: `adb off` → `atv forget` → `atv pair`(코드 B4CE17, screencap으로 읽음) → `atv code` → 5초마다 status: checking-code → connecting(약 50초) → **needs-pair**.
   - `atv log` 핵심:
     ```
     12:55:28.287 pair: open 6467
     12:55:29.065 pair: connected 127.0.0.1 TLSv1.3
     12:55:29.215 pair: code shown on TV
     12:55:44.032 pair: secret answer status 200 fields [1, 2, 41]
     12:55:46.604 open 127.0.0.1:6466 tls SSLHandshakeException: connection closed / EOFException: connection closed
     12:55:46.612 open 127.0.0.1:6466 tls1.2 SSLHandshakeException: connection closed / EOFException: connection closed
     12:55:46.619 open 192.168.0.118:6466 tls SocketException: Connection reset
     12:55:46.625 open 192.168.0.118:6466 tls1.2 SocketException: Connection reset
     12:55:46.626 link: refused 1/10
     … (5초 간격, 2~10회째 모두 같은 4줄: 127.0.0.1/LAN × TLS1.3/1.2 → SSLHandshakeException connection closed, 가끔 Connection reset)
     12:56:32.587 link: refused 10/10
     ```
   - 같은 시각 TV logcat(AtvRemote·keystore·ssl):
     ```
     12:55:29.068 I/AtvRemote.TcpPairingServer(2189): New client connected: /127.0.0.1:52184 (TLSv1.3 TLS_AES_128_GCM_SHA256)
     12:55:44.019 W/KeyStore(2189): KeyStore exception
     12:55:44.019 W/KeyStore(2189): android.os.ServiceSpecificException:  (code 7)
       at android.security.keystore.AndroidKeyStoreSpi.engineGetCertificate(AndroidKeyStoreSpi.java:160)
       at java.security.KeyStore.getCertificate(KeyStore.java:1120)
       at cde.c(PG:100) / bun.a(PG:395) / cdi.run(PG:408)
     ```
   - 해석: 페어링(6467)은 TV가 200으로 받아 줌. 그 순간 리모컨 서비스가 키스토어에서 인증서를 못 찾음(code 7 = KEY_NOT_FOUND). 이후 6466 접속은 TV logcat에 한 줄도 안 남고 TLS 핸드셰이크 중 끊김 → TV가 우리 클라이언트 인증서를 등록하지 못한 것으로 보임. (1.4 때는 코드 입력 1초 뒤 `keystore: del USRPKEY/USRSKEY/USRCERT/CACERT_atvremote-593b771f`가 찍혔고, 이번엔 del 줄 없음.)
   - keys=atv 키 시험, 재시작 뒤 재연결, `rawkey atv 23`: 진행 불가(확인 못 함).
2. SmartTube 재생 중 일시정지(매번 재생 중·조작 메뉴 사라진 뒤 7초 대기 후 1회, AudioTrack 상태로 판정): **7가지 모두 안 멈춤**(답은 전부 ok)
   - `rawkey adb keyboard 23` / `adb dpad 23` / `adb gamepad 23` / `adb dpad 66` → started 유지
   - `rawkey ime 23 0` / `ime 23 120 dpad` / `ime 23 120 keyboard`(추가) → started 유지
   - 참고: `media playpause`는 멈춤.
   - 실제 리모컨 확인키 비교: **보류(사용자 귀가 후)**. 입력 장치 후보: `rtk_keypad`(/dev/input/event1, deviceId 1), `mtkinp`(/dev/input/event0, deviceId 65534), 그 밖에 `virtual-search`(event2, 74). 다음엔 `adb shell getevent -lt` 켠 채 리모컨 확인키 1회 → `dumpsys input | grep -A24 RecentQueue`로 keyCode·source·deviceId·scanCode·누름 시간 기록.
3. 정리 **됨**: 키보드 T_IME 복귀, KeyIme 비활성(enabled_input_methods=T_IME만), 디버깅 켬, SmartTube 일시정지.
   - 마지막 `info`: `ok sdk=30 adb=ready atv=needs-pair ime=off keys=adb version=1.5`

## androidtvremote2 비교 시험 (2026-12-22, AM01 → 거실 TCL TV)
- 환경: AM01 `~/atvtest`(python3-venv가 없어 `uv venv`로 같은 위치에 만듦), androidtvremote2 0.3.3. 수신기는 `atv off`(info `atv=off`).
- **판정: 우리 구현 문제.** 같은 TV에서 라이브러리는 페어링 뒤 6466 연결(`async_connect`)까지 됨. TV 쪽 리모컨 서비스는 정상.
- 라이브러리 출력 핵심(UTC):
  ```
  04:20:26.721 Connected to ('192.168.0.118', 6467)
  04:20:48.232 PAIRING FINISHED OK            (코드 0658E6, screencap으로 읽음)
  04:20:50.887 Connected to ('192.168.0.118', 6466)
  04:20:51.097 CONNECT OK device_info={'manufacturer': 'TCL', 'model': 'Smart TV Pro', 'sw_version': '7.1.1035172387'}
  04:22:57.456 Connected to ('192.168.0.118', 6466)   ← 다시 실행: 코드 없이 저장된 인증서로 바로 연결
  04:22:57.479 Device supports: [PING|KEY|IME|VOICE|UNKNOWN_1|POWER|VOLUME|APP_LINK: 639]
  ```
  (첫 연결 중 04:21:18 `Connection lost. Error: SSL shutdown timed out` 한 줄이 있었지만 이후 키는 모두 화면에 반영됨)
- TV logcat(두 번째 페어링 "AM01 atvtest2", KST):
  ```
  13:24:25.303 I/AtvRemote.TcpPairingServer: New client connected: /192.168.0.13:57400 (TLSv1.3 TLS_AES_256_GCM_SHA384)
  13:24:47.544 W/KeyStore: KeyStore exception / ServiceSpecificException (code 7)   ×3  ← 성공한 라이브러리에서도 같음 → 실패 원인 아님
  13:24:50.094 D/AtvRemote.ConnectedClients: Client 192.168.0.13:43646 connecting
  13:24:50.110 I/AtvRemote.PacketReaderThread: Communication starting with 192.168.0.13:43646
  13:24:50.352 W/KeyStore: (code 7) at conscrypt TrustManagerImpl.findTrustAnchorBySubjectAndPublicKey … checkClientTrusted   ← 6466에서 클라이언트 인증서 검사
  13:24:50.395 I/AtvRemote.ConnectedClients: Client 192.168.0.13:43646 connected
  13:24:50.471 I/AtvRemote.ConnectedClient: Build information received: … app_name=atvremote app_version=1.0.0
  ```
  수신기 1.5 때는 6466에 대해 `ConnectedClients … connecting` 줄조차 없었음(TLS 단계에서 끊김).
- 키가 움직였는지(TV 홈, 캡처로 확인): HOME **됨**, DPAD_DOWN **됨**(배너 "지금 보기"→추천 줄), DPAD_UP **됨**(배너로 복귀), DPAD_CENTER **됨**(작품 상세 화면 열림, 구매 버튼은 안 누름), HOME **됨**(홈 복귀).
- SmartTube 재생 중 DPAD_CENTER: **안 멈춤**(AudioTrack started 유지, 2회). 키는 도착함: TV에 `virtual-remote`(/dev/input/event3) 장치가 생기고 `EV_KEY KEY_SELECT DOWN`/`UP`이 같은 시각(누름 시간 0). 연결 직후 바로 보낸 첫 시도는 가상 장치 준비 전이라 KeyEvent가 안 남음 → 연결 뒤 2초쯤 기다려야 함.
  → TV 자체 리모컨 서비스 키로도 SmartTube는 안 멈추므로, 실제 리모컨은 다른 키(스캔코드·누름 시간·장치) 가능성. 실제 리모컨 비교(보류)가 필요.
- 수신기와 다른 점(원인 후보, 확인 안 됨):
  1. 클라이언트 인증서: 라이브러리 = 자체 서명, `CN=<클라이언트 이름>`, **Basic Constraints CA:TRUE, pathlen:0**, RSA 2048, sha256WithRSA, 유효 10년. 수신기 1.5 = `CN=atvremote`, **CA 아님**. TV가 6466에서 `checkClientTrusted`(trust anchor 검색)를 하므로 CA:TRUE 여부가 유력 후보.
  2. 접속 주소: 라이브러리는 LAN(192.168.0.13 → 192.168.0.118). 수신기는 TV 자신(127.0.0.1 / 192.168.0.118).
  3. 페어링 TLS 암호: 라이브러리 TLS_AES_256_GCM_SHA384, 수신기 TLS_AES_128_GCM_SHA256.
- 남은 것: TV에 페어링된 클라이언트 "AM01 atvtest", "AM01 atvtest2" 두 개가 등록돼 있음(인증서는 `~/atvtest/work*/`). 정리: SmartTube 일시정지, 키보드 T_IME, KeyIme 비활성, 디버깅 켬. 마지막 `info`: `ok sdk=30 adb=ready atv=off ime=off keys=adb version=1.5`

## 1.6 시험 순서 (수신기만 1.6, 인증서 CA:TRUE로 바꿈)
0. `adb install -r apk/fliptv-receiver.apk`, 접근성 껐다 켜기, `info` version=1.6.
1. `adb off` → `atv forget` → `atv pair` → screencap으로 코드 읽어 `atv code XXXXXX` → 30초 동안 `atv status`. ready면 `info` keys=atv.
2. keys=atv로 TV 홈에서 `key down`/`key up`/`key ok`/`key home`/`key back`, 넷플릭스 이동·재생·뒤로, SmartTube 방향키·확인·뒤로. 캡처로 확인.
3. 수신기 재시작(접근성 껐다 켜기) 뒤 코드 없이 `atv status` ready 되는지.
4. 안 되면 `atv log` 전체와 같은 시각 TV logcat(AtvRemote·KeyStore·ssl) 적기.
5. 정리: `adb on`(디버깅 시작 때처럼), 키보드 T_IME 그대로, SmartTube 일시정지. 결과는 이 파일 맨 아래 "1.6 실측 결과"로 적고 main에 push.

## 1.6 실측 결과 (2026-12-22, AM01 → 거실 TCL TV)
0. 설치 **됨**: `adb install -r`, 접근성 껐다 켬, `info` version=1.6.
1. 페어링·연결 **안 됨**: `adb off` → `atv forget` → `atv pair`(코드 506CD5, screencap) → `atv code` → checking-code → connecting(30초 넘게) → 약 50초 뒤 **needs-pair**. `info`: `ok sdk=30 adb=off atv=connecting ime=off keys=fallback version=1.6`(30초 시점).
2·3. keys=atv 키 시험, 재시작 뒤 재연결: 진행 불가(확인 못 함).
4. `atv log`(1.5와 같은 모양):
   ```
   13:29:46.797 pair: open 6467
   13:29:48.223 pair: connected 127.0.0.1 TLSv1.3
   13:29:48.387 pair: code shown on TV
   13:30:03.428 pair: secret answer status 200 fields [1, 2, 41]
   13:30:06.441 open 127.0.0.1:6466 tls SSLHandshakeException: connection closed / EOFException: connection closed
   13:30:06.459 open 127.0.0.1:6466 tls1.2 SocketException: Connection reset
   13:30:06.469 open 192.168.0.118:6466 tls SSLHandshakeException: connection closed / EOFException: connection closed
   13:30:06.481 open 192.168.0.118:6466 tls1.2 SSLHandshakeException: connection closed / EOFException: connection closed
   13:30:06.486 link: refused 1/10
   … (5초 간격 같은 4줄, 가끔 Connection reset)
   13:30:52.545 link: refused 10/10
   ```
   같은 시각 TV logcat:
   ```
   13:29:48.255 I/AtvRemote.TcpPairingServer: New client connected: /127.0.0.1:52362 (TLSv1.3 TLS_AES_128_GCM_SHA256)
   13:30:03.404~417 W/KeyStore: KeyStore exception (code 7) ×4   (engineGetCertificate … cde.c / bun.a / cdi.run)
   13:30:03.410 D/AtvRemote.KeyStoreManager: Deleting entry for atvremote-7ceffe28 + (CN=atvremote)
   13:30:03.410 I/keystore: del USRPKEY/USRSKEY/USRCERT/CACERT_atvremote-7ceffe28 10025
   ```
   6466에 대해서는 `AtvRemote.ConnectedClients … connecting` 줄이 한 번도 없음(라이브러리 성공 때는 connecting → Communication starting → checkClientTrusted → connected 순으로 찍힘).
- 추가 확인 1(원인 좁히기): androidtvremote2를 클라이언트 이름 **`atvremote`**로 페어링(인증서 `CN=atvremote`, `CA:TRUE, pathlen:0`, AM01에서 LAN 접속) → **6466 연결 됨**, DPAD_DOWN/UP 전송, TV logcat `Client 192.168.0.13:52484 connected`. 이때도 `Deleting entry for atvremote-6fdeee17 + (CN=atvremote)`가 찍힘 → 같은 CN의 이전 항목(수신기 1.6 것)을 정리하는 동작일 뿐, CN·CA 여부는 원인이 아님.
- 추가 확인 2: TV 서버 인증서(6466·6467) subject = `CN=atvremote/G03_4K_GB/BeyondTV4/Smart TV Pro/84:C8:A0:5B:9E:72`(자체 서명).
- 남은 차이(원인 후보): ① 수신기는 **TV 자기 자신**(127.0.0.1 / 192.168.0.118)에서 6466에 붙음 — 라이브러리는 다른 기기(LAN)에서 붙음. TV가 6466에서 자기 기기발 연결을 TLS 단계에서 끊는지 의심. ② 그 밖의 인증서 세부(유효 시작일·확장·서명) 또는 핸드셰이크 중 클라이언트 인증서가 실제로 안 나가는 경우. 수신기 인증서는 앱이 디버그 빌드가 아니라(`run-as: package not debuggable`) 꺼내서 AM01에서 같은 인증서로 붙어 보는 비교는 못 함. 다음 판에서 `atv log`에 보낸 클라이언트 인증서 subject·basicConstraints·notBefore와 핸드셰이크 중 서버가 요청한 CA 목록을 찍어 주면 가릴 수 있음.
5. 정리 **됨**: `adb on`, 키보드 T_IME 그대로, SmartTube 재생 멈춤(AudioTrack idle). TV에 시험용 페어링 클라이언트 "AM01 atvtest", "AM01 atvtest2", "atvremote"(라이브러리)가 등록돼 있음.
   - 마지막 `info`: `ok sdk=30 adb=ready atv=needs-pair ime=off keys=adb version=1.6`
## 1.7 시험 순서 (수신기만 1.7: 클라이언트 인증서 항상 보냄 + TLS 기록)
0. `adb install -r apk/fliptv-receiver.apk`, 접근성 껐다 켜기, `info` version=1.7.
1. `adb off` → `atv forget` → `atv pair` → screencap으로 코드 읽어 `atv code XXXXXX` → 30초 동안 `atv status`.
2. ready면 keys=atv로 TV 홈 `key down`/`key up`/`key ok`/`key home`, 넷플릭스 이동·뒤로, 수신기 재시작 뒤 코드 없이 다시 붙는지.
3. 결과와 상관없이 `atv log` 전체를 적기. 특히 `tls: TV asks for a client certificate …` 줄이 6466에서도 찍혔는지, issuers 목록, `sent our certificate` 값.
   - 6466에서 그 줄이 찍히고 인증서를 보냈는데도 끊기면 → "TV가 자기 기기발 연결을 막음"으로 판정.
   - 6466에서 그 줄이 아예 없으면(요청 전에 끊김) → 역시 TV 쪽 차단으로 판정. 같은 시각 TV logcat 적기.
4. 정리: `adb on`, 키보드 T_IME 그대로, SmartTube 일시정지. 결과는 이 파일 맨 아래 "1.7 실측 결과"로 적고 main에 push.

## 1.7 실측 결과 (2026-12-22, AM01 → 거실 TCL TV)
- **판정: TV가 자기 기기발 연결을 막음.** 6466에서는 인증서 요청(`tls: TV asks for a client certificate`) 전에 끊김.
0. 설치 **됨**: `adb install -r`, 접근성 껐다 켬, `info` version=1.7.
1. 페어링·연결 **안 됨**: 코드 FE5730(screencap) → checking-code → connecting(30초 넘게) → **needs-pair**. 30초 시점 `info`: `ok sdk=30 adb=off atv=connecting ime=off keys=fallback version=1.7`.
2. keys=atv 키 시험·재시작 재연결: 진행 불가(확인 못 함).
3. `atv log` 전체(58줄, 5~10회째 반복부 생략):
   ```
   13:38:57.196 pair: open 6467
   13:38:57.295 cert: CN=atvremote CA=true from Mon Dec 21 13:29:47 GMT+09:00 2026 sig SHA256withRSA
   13:38:57.431 tls: TV asks for a client certificate, key types [EC, RSA], issuers []
   13:38:57.466 tls: 127.0.0.1:6467 TLSv1.3 TLS_AES_128_GCM_SHA256 sent our certificate: true
   13:38:57.467 pair: connected 127.0.0.1 TLSv1.3
   13:38:57.663 pair: code shown on TV
   13:39:14.029 pair: secret answer status 200 fields [1, 2, 41]
   13:39:16.715 open 127.0.0.1:6466 tls SSLHandshakeException: connection closed / EOFException: connection closed
   13:39:16.796 open 127.0.0.1:6466 tls1.2 SSLHandshakeException: connection closed / EOFException: connection closed
   13:39:16.935 open 192.168.0.118:6466 tls SSLHandshakeException: connection closed / EOFException: connection closed
   13:39:16.998 open 192.168.0.118:6466 tls1.2 SSLHandshakeException: connection closed / EOFException: connection closed
   13:39:16.999 link: refused 1/10
   … (13:39:22 ~ 13:40:02, 5초 간격 같은 4줄씩)
   13:40:02.348 link: refused 10/10
   ```
   - "TV asks for a client certificate" 줄: **6467(페어링)에서만 1번**. 6466에서는 40번 시도 모두 **안 찍힘** → 인증서 요청 전에 끊김.
   - issuers 목록: `[]`(빈 목록), key types `[EC, RSA]` (6467).
   - "sent our certificate": **true** (6467). 6466은 그 단계까지 못 감.
   - 같은 시각 TV logcat:
     ```
     13:38:57.490 I/AtvRemote.TcpPairingServer: New client connected: /127.0.0.1:52464 (TLSv1.3 TLS_AES_128_GCM_SHA256)
     13:39:14.002~ W/KeyStore: KeyStore exception (code 7) ×여러 번
     13:39:14.007 D/AtvRemote.KeyStoreManager: Deleting entry for atvremote-1313ad8d + (CN=atvremote)
     13:39:14.008 I/keystore: del USRPKEY/USRSKEY/USRCERT/CACERT_atvremote-1313ad8d 10025
     ```
     수신기의 6466 시도(127.0.0.1·192.168.0.118 모두)에 대한 AtvRemote 줄은 **0줄**.
   - 대조(같은 날 13:40:42, AM01에서 클라이언트 인증서 없이 `openssl s_client -connect 192.168.0.118:6466`): TV가 서버 인증서를 보내 핸드셰이크가 진행되고 TV logcat에 `ConnectedClients: Client 192.168.0.13:33788 connecting` → `PacketReaderThread: Communication starting` → `TcpClient: Incoming connection from unknown device` → `connecting failure`가 찍힘. 즉 다른 기기발 연결은 모르는 기기여도 TV 처리기까지 들어오는데, TV 자신에서 온 연결은 그 전에 버려짐.
4. 정리 **됨**: `adb on`, 키보드 T_IME 그대로, SmartTube 재생 멈춤(AudioTrack idle).
   - 마지막 `info`: `ok sdk=30 adb=ready atv=needs-pair ime=off keys=adb version=1.7`

## TV 원격 켜기 시험 (2026-12-23 06:11~06:19 KST, AM01 Wi-Fi 192.168.0.13 → 거실 TCL TV 192.168.0.118)
- **결론: 깊은 대기에 들어간 TV는 AM01에서 켜지지 않음.** adb WAKEUP·리모컨 서비스 POWER·Wake-on-LAN(브로드캐스트·직접) 모두 안 됨. 대기 진입 뒤 약 40초~1분 안에는 네트워크가 살아 있어(ping·5555·6466·8765 열림) 그 사이엔 켤 수 있을 가능성이 있으나 시험 못 함.
1. 시험 시작 때 상태: TV는 **켜져 있었음**(`mWakefulness=Awake`, `Display Power: state=ON`, 화면 씨네탭 TV). ping 응답, 5555·6466·6467·8765 모두 열림, adb 연결됨.
   - 관련 설정·속성(바꾸지 않음): `hdmi_control_auto_wakeup_enabled=1`, `wifi_wakeup_enabled=0`(안드로이드 "Wi-Fi 자동 켜기", WoL과는 별개로 보임), `wifi_sleep_policy=2`, `standby_save_bootsource=0`, `secure: screensaver_activate_on_sleep=1`, `sleep_timeout=-1`, `ro.config.fastboot=on`, `persist.tcl.totalstrtimes=399`, `sys.tcl.powerstatus=wakeup`, `sys.tcl.cec.standby=false`, `mLastSleepReason=power_button`.
   - `settings list global/secure/system`에서 WoL·"네트워크 대기"·"LAN으로 켜기"에 해당하는 이름은 찾지 못함(TCL 자체 설정 앱 안에 있을 수 있음, 확인 못 함).
2. `input keyevent KEYCODE_SLEEP`(06:11:52) → 5초 뒤 `mWakefulness=Asleep`, `Display Power: state=OFF`, `sys.tcl.powerstatus=suspend`.
   - 30초마다: 06:12:35 ping·5555·6466·8765 **열림**(adb도 Asleep 응답) → 06:13:13부터 ping·포트 전부 **닫힘**, `adb: device offline` → 06:15:37 `device not found`. 즉 대기 약 40초~1분 뒤 네트워크까지 꺼짐(STR 대기).
3. 깊은 대기 상태에서 켜기 시험(각각 뒤 ping 확인):
   - adb `KEYCODE_WAKEUP`: **안 됨** — `adb connect` → `failed to connect to '192.168.0.118:5555': No route to host`.
   - androidtvremote2 POWER(기존 페어링 인증서 ~/atvtest/work): **안 됨** — `Couldn't connect to 192.168.0.118:6466. Error: [Errno 113] Connect call failed`.
   - Wake-on-LAN(MAC 84:C8:A0:5B:9E:72): **안 됨** — 192.168.0.255:9/7, 255.255.255.255:9로 3번씩, 이어서 192.168.0.118:9로 직접 3번. 각 60초·40초 동안 ping 무응답. AM01 ARP도 `192.168.0.118 FAILED/INCOMPLETE`.
   - 참고: AM01과 TV 모두 Wi-Fi. Wi-Fi 쪽 WoL(WoWLAN)은 TV·공유기 지원이 필요해 흔히 안 됨. 유선 LAN 연결이나 TV 설정의 네트워크 대기 기능이 있으면 결과가 달라질 수 있음(확인 못 함).
4. TV 설정 변경 없음.
5. 끝 상태: TV **대기**(06:19 KST, ping 무응답). 시험 시작 때는 켜져 있었지만, 요청대로 대기 상태로 둠.

## TV 원격 켜기 시험 2(유선) (2026-12-23 06:23~06:26 KST, AM01 → 거실 TCL TV, TV는 대기 그대로)
- **결론: 대기 중이라 TV의 유선 주소·MAC을 찾지 못해 유선 쪽 켜기 시험은 하지 않고 멈춤.** 192.168.0.118 / 84:C8:A0:5B:9E:72가 Wi-Fi 쪽인지 유선 쪽인지도 이번엔 가리지 못함.
1. 유선 주소·MAC 찾기:
   - AM01은 집 대역(192.168.0.0/24)에 **Wi-Fi(wlp2s0, 192.168.0.13)로만** 붙어 있음(유선 enp1s0은 다른 망 180.83.235.x).
   - `ip neigh`(wlp2s0): 주소를 아는 항목은 공유기 `192.168.0.1 lladdr 58:86:94:b4:25:57`뿐. `192.168.0.118`은 `FAILED`.
   - ping 훑기(192.168.0.1~254, nmap 없음 → `ping -c1 -W1` 병렬): 응답 **192.168.0.1, 192.168.0.13 두 개뿐**. 나머지 모두 ARP `INCOMPLETE`.
   - 공유기(ipTIME) DHCP 목록: `http://192.168.0.1/` 응답 없음(curl 000). 관리 화면은 로그인이 필요해 들어가지 않음 → 확인 못 함.
   - 84:C8:A0:5B:9E:72는 TV 리모컨 서비스 인증서 이름(`CN=atvremote/G03_4K_GB/BeyondTV4/Smart TV Pro/84:C8:A0:5B:9E:72`)에서 읽은 값. 어느 인터페이스 것인지 기록이 없음.
2. 대기 상태의 유선 주소: 찾지 못함(위 훑기에서 TV로 보이는 응답 없음).
3. 유선 MAC WoL·유선 IP adb·POWER: **시험 안 함**(유선 주소·MAC 모름).
4. TV 설정·공유기 설정 변경 없음. TV는 대기 그대로.
- 다음에 할 것(TV가 켜져 있을 때): `adb shell ip -o link; adb shell ip -4 -o addr`로 eth0·wlan0 각각의 MAC·주소를 적고, 공유기 DHCP 목록(사용자 로그인)으로 대조. 그 뒤 대기로 보내 유선 MAC으로 WoL(192.168.0.255:9/7, 유선 IP 직접) 시험.
