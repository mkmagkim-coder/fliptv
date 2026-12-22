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
