# OhMyFuStar

从福star（福建师范大学，`com.systoon.fushida`）中提取个人课表功能的研究项目。

当前阶段：**已跑通课表数据导出**。静态侦察见 [notes/01-recon.md](notes/01-recon.md)，抓包与接口逆向见 [notes/02-timetable-api.md](notes/02-timetable-api.md)，完整的接口 / 字段 / 客户端 CodeMap 见 [CODE_MAP.md](CODE_MAP.md)。

## 目录

| 路径 | 用途 |
|---|---|
| `work/fustar.apk` | 样本软链（指向 `~/Downloads/fustar.apk`，不入库） |
| `work/` | 解包中间产物、抓包结果（不入库） |
| `sources/` | jadx 反编译输出（不入库） |
| `tools/recon.py` | 静态侦察：manifest、dex 统计、关键词扫描 |
| `tools/frida-dump.js` | 运行时侦察：WebView URL、JS bridge、OkHttp 请求 |
| `tools/capture.py` | mitmproxy addon：抓取并保存 fjnu/systoon 相关流量（含请求参数/cookie） |
| `tools/fetch_kb.py` | 用抓到的会话查询课表，导出 JSON + ICS |
| `tools/token_probe.py` | 探测工作台 token 是否仍有效，结果追加到日志 |
| `tools/systemd/` | 探针的 systemd user timer 单元 |
| `tools/make_qr.py` | 把最新换票 URL 生成二维码，供 App 扫码导入 |
| `tools/build_app.sh` | 构建 Android APK（可加 `--install` 直接装到手机） |
| `app/` | 原生 Android 客户端（Kotlin + Compose） |
| `notes/` | 侦察报告、domains 映射、manifest |
| `CODE_MAP.md` | 福Star H5 / 教务接口的 CodeMap、字段与算法手册 |

## 快速结论

- APK 170 MB，`versionName 1.9.2`（versionCode `2125075152`），minSdk 21 / targetSdk 30。
- 使用 **梆梆加固**（`com.secneo.apkwrapper.CP`、`libRiskStub.so`、`RiskStub.dex`）。`classes.dex` 名义上 31 MB，实际只有 5 个类 —— 真实业务代码在运行时解密，静态反编译拿不到。
- 应用是 systoon 的 **LEGO 模块化混合框架**：底部 tab（消息/办事/主页/资讯）、`assets/JsBridge.js`（`AEJSBridge` + `toonJSBridge` + `yy://` 协议）、首页/模块配置由服务端下发。
- 42 组域名映射把虚拟 host 转发到 `*.fjnu.edu.cn`，例如
  - `api.workbench.torg.systoon.com` → `https://org.app.fjnu.edu.cn/workbench`
  - `api.ocmconfig.systoon.com` → `https://opmp.app.fjnu.edu.cn/appconfig`
- dex、`resources.arsc`、LEGO 配置里都**没有**「课表 / timetable / schedule」字样 → 课表是服务端下发的微应用/H5，不在包内。

## 复现

```bash
# 静态侦察（需要 androguard）
python3 tools/recon.py work/fustar.apk

# 反编译（jadx 1.5.7 已放在 tools/jadx/）
tools/jadx/bin/jadx -d sources --no-res --threads-count 8 work/fustar.apk

# 动态侦察（真机/模拟器 + frida-server）
pipx install frida-tools frida-dexdump
frida-ps -U
frida -U -f com.systoon.fushida -l tools/frida-dump.js

# 抓包（设备代理指向本机 8080，安装 mitmproxy CA）
pipx install mitmproxy
mitmdump -s tools/capture.py --listen-port 8080
```

## 抓包结论（动态阶段）

- 课表是教务系统的 H5 微应用，不在 APK 内。入口：
  `org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew?...&appId=37...`
  → `jwglxt.fjnu.edu.cn/jwglxt/auth/auth_cxKbxs.html` → 写入 `JSESSIONID`。
- 数据接口：`POST https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html`
  参数 `xnm=2026&xqm=3&kblx=1&doType=app&zs=<周次>`，课程在 `kbList`。
- APK 的 `network_security_config` 信任用户证书（`overridePins=true`），所以**无需 root** 即可抓 HTTPS。
- 实测一次导出：12 门课 → 148 个日历事件，ICS 可直接导入日历。

## Token 从哪来、怎么取

token 不是我们生成的，而是福star 登录后由工作台签发的，会以明文参数出现在这个请求里：

```
GET https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew
      ?token=<工作台 token>&sno=...&userId=...&orgId=2001&appId=37&state=2222&redirectUri=...
```

官方 App 打开课表时会构造它并交给 WebView，所以它同时出现在 Android 日志和网络请求里。两种取法：

### 1. logcat（不需要代理和证书）

```bash
adb logcat -c
adb logcat -v time > work/logcat.txt
# 然后在手机上打开一次「个人课表查询」，停留几秒

grep -o 'https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew?[^ "]*' work/logcat.txt \
  | tail -1 > work/oauth37.txt
```

`work/oauth37.txt` 就是后续脚本和两个客户端读取的换票 URL。

### 2. mitmproxy 抓包

按「重新抓包流程」启动 `tools/capture.py` 后，请求会写到 `work/capture/*.meta.json` 的 `url` 字段，脚本同样能读。

### 脚本的查找顺序

`tools/fetch_kb.py` 的 `find_oauth_url()`：

1. 15 分钟内还在写入的 `work/logcat.txt`（取最后一条 `appId=37`）
2. 按修改时间最新的 `work/capture/*.meta.json`
3. 兜底的 `work/oauth37.txt`

拿到 URL 后，脚本/客户端直接用它换 `JSESSIONID`，全程不接触账号密码。

注意：token 等同于登录态，`work/`、`out/` 都已 gitignore；二维码和桌面配置里的明文 token 也不要外传。

## 提取课表

```bash
# 首次（或工作台 token 过期后）：手机打开一次「个人课表查询」
# 之后脚本自动用工作台 token 换新会话，不再需要手机
python3 tools/fetch_kb.py --week 16
# -> out/timetable-2026-3.json  /  out/timetable-2026-3.ics
```

认证优先级：`--jsessionid` > `--oauth-url` / 自动从抓包找 `appId=37` 的换票 URL > 最新抓到的 `JSESSIONID`。

## 手动测试 token

定时器在本机是**关闭**的（`systemctl --user disable --now ohmyfustar-probe.timer`，linger 也保持关闭）。
探针设计成「跑一次、记一行、退出」，手动执行即可：

```bash
cd /mnt/projects/Tools/Mix/Campus/OhMyFuStar
python3 tools/token_probe.py
```

输出示例：

```
2026-12-16T15:10:00+08:00  ok      200   2104ms  jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

- `ok`：token 还能换票，退出码 `0`
- `expired`：token 失效，退出码 `2`
- `error` / `unknown`：网络或异常，退出码 `1`

结果追加到 `work/token-probe.log`，不会覆盖历史。建议每天固定时间跑一次：

| 日志 | 含义 |
|---|---|
| 一直 `ok` | token 至少活了这么久，继续测到出现 `expired` |
| 某天变 `expired` | 该行时间减去最后一次在 App 打开课表的时间 ≈ token 寿命 |

更省事的写法：

```bash
alias kbcheck='cd /mnt/projects/Tools/Mix/Campus/OhMyFuStar && python3 tools/token_probe.py'
```

注意：每次探测都会在教务系统侧新建一个 `JSESSIONID`，也可能被工作台算作一次活跃。低频（每天一次）测寿命影响可以忽略；高频探测则可能把 token「保活」，让结果偏长。

需要恢复定时探测时：

```bash
systemctl --user enable --now ohmyfustar-probe.timer   # 登录后每小时一次
systemctl --user list-timers ohmyfustar-probe.timer
```

## Android App

原生客户端：周视图 + 今日课程，扫码导入 token。首次构建会自动下载 Android SDK 组件（约 1 GB）。

```bash
# 构建 debug APK
tools/build_app.sh

# 构建并安装到已连接的手机，然后启动
tools/build_app.sh --install
```

产物：`out/ohmyfustar-debug.apk`。

### 导入 token

1. 电脑上生成二维码：

   ```bash
   .venv-tools/bin/python tools/make_qr.py
   # 二维码写到 out/token-qr.png，并自动用系统看图器打开
   ```

2. 手机打开「课表」App → 扫码导入 token。
3. token 过期时 App 会提示，重新执行第 1 步扫码即可。提示之前 App 会先自动清空会话、从头重试一次，只有重试仍失败才判定 token 失效（偶发的换票失败、cookie 残留不会再误报）。

调试时也可以跳过扫码，直接把 URL 塞给 App：

```bash
URL=$(cat work/oauth37.txt)
adb shell am start -n dev.ohmyfustar.app/.MainActivity --es oauth_url "$URL"
```

### 性能

- **首次导入 / 会话失效**：需要走一次 OAuth 换票（约 3 秒）。
- **冷启动**：先显示本地缓存；10 分钟内再次打开完全不联网。
- **刷新 / 切周**：复用持久化的 `JSESSIONID` + 学期缓存，只发一个查询请求，通常 0.4–0.8 秒；进程重启后也不需要重新换票。
- 学期缓存命中条件：今天在「第 1 周周一 + 20 周」区间内；学期变化会自动重新识别。
- 教务系统本身仍可能偶发 1–5 秒响应，属服务端波动。

### 说明与限制

- **桌面小组件**：添加「课表」小部件即可看到今天全部课程；数据随 App 刷新，系统也会每 30 分钟自动更新。
- **下一节课通知**：一条低优先级的常驻通知，显示下一节课的名称、时间、地点，并用系统倒计时显示还有多久；点通知进「今日」，点「隐藏」可收起，下次打开 App 会自动恢复。
- **深色模式**：跟随系统，Android 12+ 使用系统动态取色；桌面端同样跟随系统 `prefers-color-scheme`。
- **学期自动识别**：换票后会查询候选学期的第 1 周日期，判断今天落在哪个区间；设置里留空即自动，也可以手动填 `xnm` / `xqm` 覆盖。
- **课前提醒**：默认课前 45 / 23 分钟，可在设置里修改；需要通知权限，精确触发还需要「闹钟和提醒」权限，MIUI 建议允许自启动。
- **快速跳转**：点顶部「第 N 周」打开周次面板，直接选周；在周视图点任意日期标题进入那一天的课程列表，日视图支持前一天/后一天（跨周会自动加载）和「今天」。
- 周次按教务返回的第 1 周周一自动推算，也可以手动切上一周/下一周。
- token 与教务会话 cookie 用 Android Keystore 加密后存在 `EncryptedSharedPreferences` 里（旧版本的明文数据会在首次启动时自动迁移并清除），仅本人设备使用。
- 必须处于校园网/VPN，否则 `jwglxt` 无法访问。
- 目前只有 debug 签名，未配置 release 签名与混淆。

## 桌面端（Tauri）

原生窗口，Rust 后端 + 本地网页界面，功能和手机端一致：周视图、今日、切周、学期自动识别、会话复用、课前提醒（托盘常驻），界面跟随系统深浅色。

快捷键：`←` / `→` 或 `H` / `L` 切换周，`Tab` 切换周视图/今日，`T` 回到今天。

顶部「跳转」栏可直接选周、点「选择日期」跳到任意一天，或点「今天」；周视图里点日期标题也能进入那一天的课程列表。

```bash
# 构建（首次会拉取 Rust 依赖，走 desktop/.cargo/config.toml 里的镜像）
# 构建完会顺便安装/刷新应用菜单入口，Starter / fuzzel / rofi 里搜
# 「OhMyFuStar」即可启动
desktop/build.sh

# 运行
desktop/src-tauri/target/debug/ohmyfustar-desktop
```

菜单入口是 `~/.local/share/applications/dev.ohmyfustar.desktop.desktop`（模板在 `desktop/ohmyfustar.desktop`），文件名和应用的 Wayland `app_id` 一致，任务栏图标也能正确匹配。

首次打开点「设置 → 从项目导入」，会读取 `work/oauth37.txt`（或 logcat/抓包里的最新换票 URL）；也可以直接粘贴。

如果项目不在默认路径，用环境变量指定：

```bash
OHMYFUSTAR_DIR=/path/to/OhMyFuStar desktop/src-tauri/target/debug/ohmyfustar-desktop
```

设置里还有「显示二维码」：会用当前 token 生成二维码和明文 URL，手机端点「扫码导入」即可同步，token 过期时也能用它给手机换新。

- 配置和缓存存在 Tauri 的应用配置目录（`~/.config/dev.ohmyfustar.desktop/config.json`）。
- token 失效后需要重新导入换票 URL（同样会先自动从头重试一次，仍失败才报错）；`JSESSIONID` 在进程内复用，重启后第一次会重新换票。
- 课前提醒依赖托盘常驻：关闭窗口会隐藏到托盘，退出托盘后不再提醒；开机自启默认开启，开机时以 `--hidden` 启动、直接折叠到托盘，不弹窗口（托盘不可用时仍会显示窗口）。
- 同样需要校园网/VPN。

## 重新抓包流程

以下情况需要重抓：`token_probe.py` 报 `expired`、想确认新接口、或要看新的 H5 页面。

### 前置

- 电脑能访问 `jwglxt.fjnu.edu.cn`（校园网/VPN）；
- 手机开启 USB 调试，`adb devices` 能看到设备；
- mitmproxy 已装在 `.venv-tools/`（没有就 `python3 -m venv .venv-tools && .venv-tools/bin/pip install mitmproxy`）。

### 步骤

```bash
cd /mnt/projects/Tools/Mix/Campus/OhMyFuStar

# 1) 启动抓包（首次运行会生成 ~/.mitmproxy 下的 CA）
.venv-tools/bin/mitmdump -s tools/capture.py --listen-port 8080 -w work/flows.mitm

# 2) 另开一个终端：建立反向代理并设置系统代理
adb reverse tcp:8080 tcp:8080
adb shell settings put global http_proxy 127.0.0.1:8080

# 3) 导出 CA 并推到手机（DER 格式，扩展名 .crt）
openssl x509 -in ~/.mitmproxy/mitmproxy-ca-cert.pem -outform DER \
  -out work/mitmproxy-ca-cert.crt
adb push work/mitmproxy-ca-cert.crt /sdcard/Download/

# 4) 可选：同时开 logcat，token 的换票 URL 也会出现在日志里
adb logcat -c
adb logcat -v time > work/logcat.txt
```

手机上：

1. 设置 → 密码与安全 → 系统安全 → 加密与凭据 → 安装证书 → CA 证书 → 仍要安装 → 选 `Download/mitmproxy-ca-cert.crt`；
2. 浏览器打开 `http://mitm.it`，能看到证书状态页说明代理通了；
3. 打开 **福star → 个人课表查询**，停留十几秒。

回到电脑，验证并提取：

```bash
grep -a 'xskbcxMobile_cxXsgrkb' work/mitm.log | tail        # 应看到 200
python3 tools/fetch_kb.py --week <当前周次>                  # 自动从新抓包/日志取 token
```

### 收尾（重要）

不清理会导致手机断网或 HTTPS 报错：

```bash
adb shell settings delete global http_proxy
adb reverse --remove-all
# 停掉 mitmdump（Ctrl-C 或 kill）
adb shell rm -f /sdcard/Download/mitmproxy-ca-cert.crt
```

然后在手机「用户凭据」里删除 mitmproxy 证书。

### 轻量方案：只续 token，不抓包

如果只是 token 过期，不需要看请求内容，可以只开 logcat（不需要证书和代理）：

```bash
adb logcat -c
adb logcat -v time > work/logcat.txt      # 保持运行
# 手机上打开一次「个人课表查询」
python3 tools/fetch_kb.py                  # 自动从 work/logcat.txt 找新的换票 URL
```

当前版本 App 会把 `getOauthCodeNew` 的完整 URL 打进日志；若某天日志里没有了，再回到上面的完整抓包流程。

## 下一步

1. token 寿命：每天手动跑一次 `tools/token_probe.py`，记录 `expired` 出现的时间，再决定是否需要全自动登录。
2. 学期自动识别：从首页/教务页面读取当前学年学期，避免手改 `--xnm/--xqm`。
3. 需要的话，把导出做成桌面小组件、订阅日历或本地网页。

## License

GPL-3.0-only，完整文本见 [LICENSE](LICENSE)。

## 免责声明

- 本项目是个人学习与自用工具，与福建师范大学、systoon（福star 开发方）及官方 App 无任何关联，也未获其授权。
- 仅用于导出**本人账号**的课表数据。请遵守学校的信息系统使用规定，不要用于未授权访问、批量抓取或对外提供服务。
- token、cookie 等凭证由使用者自行保管；因泄露、滥用或违反校规造成的后果由使用者自行承担。
- 项目按“现状”提供，不保证与学校系统的持续兼容，也不对数据准确性或使用后果作任何担保。
- 如果学校或相关方认为本项目不妥，请联系删除。