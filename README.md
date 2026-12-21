# 플립TV (셋톱박스 리모컨)

- fliptv-receiver.apk → 플립5(TV에 연결된 폰)에 설치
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
