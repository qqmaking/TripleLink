# TripleLink 三路網路聚合 v0.2.0-alpha

**狀態：原始碼開發版，尚未編譯 Android APK、未在手機上驗證。**
Android 最低 API 33 (Android 13)；預設 compile/target API 37。若 SDK 37 尚不可取得，可使用 `-PsdkApi=36`。

## 手機端設計

- 啟動後向 Android 申請保留行動網路，並列出不同網路介面上已通過 Android 網際網路驗證的最多兩條 Wi-Fi 與一條行動網路。
- 讀取雙 Wi-Fi 多網際網路支援能力、系統模式。若系統已啟用，嘗試提出兩個頻段的連線請求；系統可以拒絕，程式不會 Root、修改韌體或偽造第二條路徑。請先在小米／Redmi 的 WLAN／網路加速設定內啟用雙 WLAN，並連接受信任的網路。設定名稱依機型及版本不同。
- **v0.2.0 獨立網路速度測試頁面**：透過各 Android `Network.openConnection` 的 HTTPS 連線測量下載、上傳、HTTP 首回應延遲中位數、相鄰成功樣本的延遲差平均（抖動）、取樣成功數與應用層資料量。可選各路依序或同時測試；獨立測試要求 VPN 關閉，等待已驗證連線最多約 5 秒，缺少的路徑不生成假數值。
- **目前路由實測**：未開 VPN 時測系統預設網路；自有 VPN 建立且成為系統預設網路時，綁定該 VPN Network 測試實際端到端速度。若 VPN 未建立或未成為預設路由則拒絕測試，避免將普通網路誤報成聚合；測試前後若路由不同則提示重測。外部 VPN 另行標示，不算 TripleLink 聚合。VPN 測速不保證每路都實際分攤流量，不將三路獨立測速數字相加。
- 快速測試每路下載 2 MB、上傳 1 MB；進階測試每路下載 20 MB、上傳 5 MB；兩者各 5 個延遲取樣。三路快速/進階完整測試的應用層資料量最多約 9/75 MB，另有網路協定、可能的重傳與其他 App 流量。測試可能產生行動數據費用，僅在使用者按下測試後執行，不會自動週期測速。可取消、顯示進度及保留已完成結果（本次服務執行期間）；沒有永久歷史資料庫。
- 測試端點為 `https://speed.cloudflare.com/__down?bytes=N` / `__up?bytes=N`，按 Cloudflare 公開文件使用 HTTPS GET/POST；上傳為隨機測試資料。Cloudflare 可看到連線 IP 等一般網路中繼資料；端點若拒絕、逾時或中斷，顯示未完成。下載使用實際讀取的完整資料及讀取時間，排除 HTTP 回應標頭階段；上傳使用實際寫入資料並等待成功 HTTP 回應，包含連線及確認時間。有限大小短測不等同峰值頻寬，HTTP 延遲也不是 ICMP Ping，取樣失敗不等同封包遺失率。單一 HTTP 請求有連線、讀取逾時及最佳努力的整體期限；取消會嘗試中止連線。
- VPN 聚合需使用 Android 系統 VPN 授權及自有 Linux 伺服器。每條可用網路建立綁定該網路的 TLS/TCP 隧道，確認伺服器憑證與權杖後才建立 IPv4 TUN。以不同 TLS 隧道傳輸 IPv4 封包；並行上傳採輪替，備援上傳優先第一條；下行由伺服器輪替。所有隧道斷線時，VPN 介面仍在且流量暫停；停止 VPN 後恢復系統網路。未實作 Android always-on／開機自啟。
- 顯示當前隧道流量（非系統所有流量；重連重新計數），維持前景通知，可從通知停止。

## Android 建置

需要 JDK 17 或相容版本、Gradle 9.3.1、Android SDK 37、Build Tools 36.0.0。SDK/Gradle 可由 Android Studio 安裝。專案不附第三方二進位及簽章私鑰。

本機 Linux/macOS：

```bash
read -rsp 'Persistent signing password: ' TRIPLELINK_STORE_PASSWORD; echo
export TRIPLELINK_STORE_PASSWORD
./build.sh
# 若只有 SDK 36：./build.sh -PsdkApi=36
```

第一次在 `~/.android-signing/TripleLink/triplelink.p12` 建立 PKCS12；之後沿用該檔與相同密碼。妥善離線備份，切勿分享私鑰或上傳至 Git。APK 位置：`app/build/outputs/apk/release/app-release.apk`。若已安裝不同簽章的測試 APK，正式版無法覆蓋它。

GitHub Actions：本 ZIP 附 `.github/workflows/build.yml`。將內容放入自己的私有 GitHub repo（包含隱藏的 `.github` 目錄），設定 Actions Secrets：`TRIPLELINK_KEYSTORE_BASE64`（上述固定 p12 的 Base64 內容）及 `TRIPLELINK_STORE_PASSWORD`，在 Actions 手動執行 Build signed Android APK。成功後下載 `TripleLink-release-APK` artifact，解壓取得 APK。Actions 尚未在本環境執行，沒有現成 GitHub APK 下載連結。GitHub 方案的免費額度依帳戶方案而定。

## 自有伺服器（僅進階試驗，非上線服務）

需一台獨立且經自己授權管理的 Linux VM/VPS、可對外連線的網域、受 Android 信任且符合網域的 TLS 憑證與私鑰、Python 3.10+、TUN 支援。不要關閉 TLS 驗證或使用來路不明的公用 VPN 伺服器。伺服器會處理使用者封包及外連流量，可能產生費用。

先由管理者建立並配置專屬 TUN、啟用轉送與 NAT。請在隔離的試驗 VM 操作，不要任意修改現有生產主機防火牆。以下僅為參考配置，請自行替換 `eth0` 為真正對外網路介面，檢查 `10.231.0.0/30` 是否衝突。請保留既有防火牆政策，僅允許本 TUN 上的 IPv4 來源及已建立回程、限制 VPN 客戶端不能存取伺服器本機與內部私有子網。4433/TCP 需允許預期使用者連線。需具備 root 或相應網路管理權限。

```bash
sudo ip tuntap add dev tlbond0 mode tun user "$USER"
sudo ip address add 10.231.0.1/30 dev tlbond0
sudo ip link set dev tlbond0 mtu 1280 up
sudo sysctl -w net.ipv4.ip_forward=1
# Review these targeted rules before applying on a dedicated test VM.
sudo iptables -I INPUT 1 -i tlbond0 -j DROP
sudo iptables -I FORWARD 1 -i tlbond0 -j DROP
sudo iptables -I FORWARD 1 -i tlbond0 -o eth0 -s 10.231.0.2 -j ACCEPT
# Deny access to non-public networks before the above ACCEPT.
for subnet in 0.0.0.0/8 10.0.0.0/8 100.64.0.0/10 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.168.0.0/16 224.0.0.0/4 240.0.0.0/4; do
  sudo iptables -I FORWARD 1 -i tlbond0 -d "$subnet" -j DROP
done
sudo iptables -I FORWARD 1 -i eth0 -o tlbond0 -d 10.231.0.2 -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
sudo iptables -t nat -A POSTROUTING -s 10.231.0.2/32 -o eth0 -j MASQUERADE
```

請再依實際 VM 供應商網路封鎖其管理、metadata、私有及保留網段，設定存取 ACL、速率與使用量限制，並管理防火牆規則的復原。不建議在有其他使用者的 VPS 直接部署本試驗版。

使用安全的方式生成至少 24 字元隨機 token，勿將實際 token 放進原始碼或提交 Git。伺服器執行帳號需能讀取 TLS 私鑰（以適當最小權限設定）。

```bash
cd server
read -rsp 'VPN token: ' TRIPLELINK_TOKEN; echo
export TRIPLELINK_TOKEN
python3 triplelink.py --cert /path/to/fullchain.pem --key /path/to/privkey.pem --port 4433
```

手機輸入相同網域、4433、token；確認 Android VPN 權限後使用。現有伺服器最多一個使用者工作階段、三條連線，沒有帳號管理、流量計費或正式維運防護。沒有部署預設伺服器。

## 驗證與限制

v0.2.0 已使用 JDK 17 相容編譯模式執行 `bash tests/test-speed.sh`，4 組測試通過（本機 HTTP 模擬服務）：完整下載/上傳/延遲/抖動、部分下載與 HTTP 錯誤、取消、三工作執行緒並行。未使用真實網際網路或 Android VPN，不代表已驗證手機的三路路由；測試使用 HTTP loopback，正式 App 仍採 HTTPS。GitHub Actions 已加入此測試。

本機完成 `cd server && python3 -m unittest -v`：3 項測試通過，涵蓋三個 TCP 連線的同一 session 認證、上行封包、三路下行輪替、第四條連線拒絕、錯誤權杖/工作階段拒絕及 IPv4 封包檢查。測試以 loopback TCP 與 pipe 模擬 TUN，不含真實 TLS 握手、Linux NAT 或 Android 硬體。

尚未驗證：
1. APK 編譯、安裝、手機 UI、Android VPN 授權、API 37/36 相容性。
2. Redmi 及其他手機實際同時暴露三條可用路徑，背景保活與耗電。
3. 真實 TLS 憑證、端到端 IPv4 轉送、跨三條 ISP 的下載/上傳、斷線切換。
4. TCP-over-TCP 隧道可能出現 head-of-line blocking 和封包重排；沒有 Multipath QUIC、全域封包重排序、FEC、流量整形及延遲最佳化。不保證速度優於單路；不建議當成正式 VPN 或遊戲降延遲工具。沒有 IPv6 VPN 支援，可能導致 IPv6-only 服務不可用。
5. Wi-Fi 同時連線若共享同一個寬頻出口，網際網路帶寬不是兩條直接相加。雙 Wi-Fi 能否提供兩個獨立 Android Network 是系統層決定。

官方參考：
- https://developers.cloudflare.com/network-quality/reference/measurement-endpoints/
- https://github.com/cloudflare/speedtest
- https://source.android.com/docs/core/connect/wifi-sta-sta-concurrency
- https://dev.mi.com/distribute/doc/details?pId=1653
- https://developer.android.com/reference/android/net/VpnService
- https://developer.android.com/build/releases/agp-9-1-0-release-notes

## 2026-12-03 手機建置修正版

此版使用既有 qqmaking/TripleLink，不建立其他 repository。腳本確認目前登入帳號為 qqmaking；依使用者授權把該 repository 改為私人，重新驗證後才上傳。沿用 ~/.android-signing/TripleLink/ 固定簽章檔。GitHub Actions 仍需足夠的免費額度；若有付費方式，請先於 GitHub 設定 Actions 付費預算限制。尚未執行遠端建置或實機驗證。


## Public repository CI preview
Public source publication was authorized. GitHub Actions builds a separate experimental APK with application ID `tw.triplelink.boost.preview` when no persistent signing secrets are configured. It is a testing build, not a production VPN. Debug signing may differ between builds; uninstall the preview if Android rejects an update. Release builds require the owner-controlled persistent signing key. Never commit keystores, passwords, VPN tokens, or TLS keys.
