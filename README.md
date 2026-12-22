# 플립TV (셋톱박스 리모컨)

- fliptv-receiver.apk → 플립5(TV에 연결된 폰) 또는 안드로이드 TV(8 이상)에 설치
- fliptv-remote.apk → 손에 드는 폰에 설치

## 명령 (TCP 8765, 한 줄에 하나, 답은 ok / err … / 여러 줄+end)
key up|down|left|right|ok|back|home|recents · mouse dx dy · click · longclick · scroll dx dy · swipe up|down|left|right
text 글자 · append 글자 · backspace · enter · vol up|down|mute · media playpause|next|prev|ff|rew
launch 패키지 · youtube 검색어 · url 주소 · apps · screen · clicktext 글자 · cursor · ping
찾기: UDP 8766으로 "FLIPTV?" 보내면 "FLIPTV 8765 기기이름" 응답

## 다시 빌드 (Ubuntu)
sudo apt install aapt apksigner dalvik-exchange android-sdk-platform-23 zipalign default-jdk-headless
android-all-13-robolectric-9030017.jar (Maven Central)을 ~/dl/aa.jar 로 받고,
그 안의 resources.arsc + AndroidManifest.xml 만 묶어 ~/sdk/framework-res.jar 로 만든 뒤
bash build.sh receiver ; bash build.sh remote
(같은 signing/fliptv.p12 로 서명해야 업데이트 설치가 돼요)

## TCL 스마트 TV(Android 11) 설치 실측 메모 (2026-12-21, adb 설치·테스트)
설치·켜기(adb, TV에서 손으로 안 해도 됨):
```
adb connect <TV_IP>:5555 && adb install -r apk/fliptv-receiver.apk
adb shell appops set com.fliptv.receiver APP_AUTO_START allow     # TCL 필수 (아래 1번)
adb shell settings put secure enabled_accessibility_services com.fliptv.receiver/com.fliptv.receiver.RemoteService
adb shell settings put secure accessibility_enabled 1
adb shell dumpsys deviceidle whitelist +com.fliptv.receiver       # 선택, 효과는 확인 못 함
```
1. **TCL "TclAppBoot"**: `APP_AUTO_START` appop이 허용 안 되면 접근성 서비스가 "켜짐"으로 보여도 바인딩이 거부돼 8765 포트가 안 열린다(logcat `forbid bind … OP_AUTO_START`). 위 appop 허용 후 접근성 설정을 껐다 켜면 바인딩된다.
2. **TCL "TGuard" 메모리 관리자**: SmartTube 같은 앱을 켜면 수신기 프로세스를 죽인다(`tguard-kill`). 서비스는 1~4초 뒤 자동 재시작하므로 그동안 8765 접속이 거부된다. 클라이언트는 `connection refused`면 몇 초 간격으로 재시도해야 한다. 근본 해결 후보(미구현): 알림이 있는 포그라운드 서비스.
3. **`dispatchGesture`가 즉시 false** (`click`/`tap`/`longclick`/`swipe`/`scroll` → `err gesture`): 이 TV에서는 접근성 제스처 주입이 거부된다(capability 33에 제스처 권한은 포함). 방향키·확인·뒤로·홈·`clicktext`·글자 입력·앱 실행·볼륨은 정상. 대안 후보(미구현): 커서 위치의 노드를 찾아 `ACTION_CLICK`.
4. 글자 입력(`text`/`append`)은 입력창이 열려 있을 때만 된다(`err no text field`). SmartTube는 검색 화면을 먼저 연다.
5. `adb screencap`은 이 TV에서 영상 재생 화면이 통째로 검게 나온다(재생 여부는 `dumpsys media_session`의 state/position으로 확인).

## 1.2 (Dec 22)
- 수신기: 안드로이드 8~12(진짜 방향키 주입 불가)용 방향키 보강
  - 아무것도 선택 안 됐으면 첫 방향키가 커서에서 가장 가까운 항목을 선택
  - 앱이 포커스를 못 받아도 수신기가 직접 선택을 기억하고 노란 테두리로 표시, 확인은 그 항목을 누름
  - 앱의 포커스 검색이 비면 화면 위치로 다음 항목을 찾고, 끝이면 목록을 한 칸 넘긴 뒤 다시 찾음
  - 스크롤·스와이프 대체가 13 전용 방향키 동작 대신 위 방식을 씀
- 안드로이드 8.x에서 커서 오버레이가 죽을 수 있던 API 28 전용 설정을 버전 확인 뒤에만 씀
- 1.0·1.1과 같은 서명이라 덮어 설치 가능. 실기기 미검증

## 1.1 (Dec 21)
- 수신기: 알림이 붙은 포그라운드 서비스로 실행해 TV 메모리 관리(TGuard)가 끄지 않게 함
- 수신기: 제스처가 거부되면 커서 밑 화면 요소를 직접 누르고(click/longclick/tap), 스크롤은 접근성 스크롤 동작 → 안 되면 방향키로 대신함
- 리모컨: 연결이 끊기면 약 8초 동안 자동으로 다시 연결해 명령을 보냄
- 1.0과 같은 서명이라 덮어 설치 가능
