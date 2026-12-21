# HANDOFF (2026-12-21)
- 목표: TCL TV(192.168.0.118)에 receiver APK 설치·실측. 완료: 설치, 접근성 켜기(adb), key/launch/vol/text/clicktext/screen, SmartTube 검색→재생(session PLAYING, 15초 재생 확인).
- 변경: README.md 실측 메모 추가(커밋 5ac7f80, 푸시됨). 코드·APK 변경 없음.
- 미해결: dispatchGesture 즉시 false(click/tap/swipe/scroll/longclick), TGuard의 수신기 강제종료(1~4초 재시작), 미시험: youtube/url/media/enter/UDP 8766.
- 다음: JDK+android jar 있는 환경에서 (1) 포그라운드 서비스 (2) click을 노드 ACTION_CLICK 폴백으로 구현. build.sh의 signing/ 키가 저장소에 없어 재빌드 시 서명이 달라져 TV에서 재설치 필요.
