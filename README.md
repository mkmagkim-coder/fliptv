# 플립TV (셋톱박스 리모컨)

폰 하나로 안드로이드 TV나 TV에 연결한 플립5를 조작하는 리모컨이에요. 방향키·터치패드·글자 입력에 더해, 말로 시키면 Claude가 대신 눌러 줘요.

- 설명 페이지: [docs/index.html](docs/index.html)
- 업데이트 기록: [CHANGELOG.md](CHANGELOG.md)
- 받기: [수신기 APK](apk/fliptv-receiver.apk) · [리모컨 APK](apk/fliptv-remote.apk)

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
