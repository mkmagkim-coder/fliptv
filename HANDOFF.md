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
