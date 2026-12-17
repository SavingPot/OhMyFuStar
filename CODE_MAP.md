# 福Star 课表 CodeMap 与 API 手册

> 记录时间：2026-12-17（2026-2027 学年第 1 学期）
> 样本：福Star Android `com.systoon.fushida` 1.9.2 + 教务 H5
> 目的：把「课表从哪来、代码在哪、接口怎么调、字段怎么解析」固定下来，方便后续维护。
>
> 隐私：本文所有课程、教师、教室、学号均为占位示例。真实抓包保存在 `work/`、`out/`，两者都在 `.gitignore` 中，不要提交。

---

## 0. 一句话结论

福Star 本体是加固过的 LEGO 混合壳，**课表逻辑不在 APK 里**；课表是 `jwglxt.fjnu.edu.cn` 上的 H5，通过工作台换票（`appId=37`）进入。真正需要维护的「CodeMap」是：

```
福Star App → workbench/getOauthCodeNew → jwglxt H5
                                          ├─ xskbcxMobile_cxTimeTableIndex.html  页面
                                          ├─ cxTimetables.js                     页面逻辑
                                          ├─ cxTimetable.min.js                  课表渲染
                                          └─ cxXsgrkb.html                       课表数据接口
```

---

## 1. 福Star App 的代码分布

### 1.1 静态反编译结论

| 项目 | 结果 |
|---|---|
| 包名 / 版本 | `com.systoon.fushida` / `1.9.2` (versionCode `2125075152`) |
| 体积 | 约 170 MB |
| 加固 | 梆梆（Bangcle）+ secneo：`classes.dex` 只有 5 个 class_defs，真实 dex 运行时解密 |
| jadx 产出 | 233 个 `.java`，集中在壳和第三方 SDK |
| 课表关键词 | `课表 / timetable / kcb / schedule` 在 dex、资源、LEGO 配置中零命中 |

所以**不要**在 APK 里继续找课表实现。APK 里值得记的只有框架信息。

### 1.2 LEGO 混合框架

`assets/LEGO_MODULES_CONFIG/` 里的模块：

```
com_legoboot_core                  com_systoon_torg
com_systoon_tconfigcenter          com_systoon_customhomepage
com_systoon_tuser                  com_systoon_toonauth
com_systoon_tdns                  com_systoon_tskin
com_systoon_tsplash                com_systoon_interact_interactive
com_systoon_tshare                 com_systoon_tutils
com_email_t_message                com_zhengtoon_tuser
com_systoon_voicetotext            ...
```

- 首页 tab 由 `uitemplate.json` 定义：消息 / 办事 / 主页 / 资讯。
- 首页卡片、微应用列表由 `workbench` / `appconfig` 服务端下发，`hp_page_config.json` 的 `content.config` 为空。
- H5 与原生桥：`assets/JsBridge.js` 暴露 `AEJSBridge`，native 对象名 `toonJSBridge`，协议 `yy://return/_fetchQueue/...`，消息体 base64。

课表就是「办事 / 微应用」里的一个入口，点开后用系统 WebView 打开教务 H5。

### 1.3 从 App 到课表页的链路

```
福Star 首页「个人课表查询」
  └─ GET https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew
          ?token=<工作台 token>
          &sno=<学号>
          &userId=<uid>
          &orgId=2001
          &appId=37
          &state=2222
          &redirectUri=https://jwglxt.fjnu.edu.cn/jwglxt/auth/auth_cxKbxs.html
  └─ 302  org.app.fjnu.edu.cn
  └─ 302  jwglxt.fjnu.edu.cn/jwglxt/auth/auth_cxKbxs.html
  └─ 302  jwglxt.fjnu.edu.cn/jwglxt/auth/auth_wapLogin.html
  └─ 200  jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

`appId=37` 是教务（课表）微应用的编号。换票成功后浏览器/WebView 里只剩教务系统的 Cookie，后续请求不再需要工作台 token。

---

## 2. 课表 H5 CodeMap

### 2.1 页面

```
GET https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

页面是正方（zftal）移动端模板 + Vue/MUI/Zepto 混用。可加 `?hasHeader=true`，不影响数据。

### 2.2 关键文件

H5 资源不在 APK 里，是登录后从教务服务器按需加载的。核心只有 3 个：

| 文件 | 大小 | 作用 |
|---|---|---|
| `js/comp/jwglxt/pkgl/app/cxTimetables.js` | ~17 KB | 页面逻辑：参数组装、周次切换、请求课表、填充表格 |
| `js/comp/jwglxt/pkgl/app/cxTimetable.min.js` | ~29 KB | 课表渲染引擎（构造函数 `Timetables`，负责网格、合并、配色） |
| `kbcx/xskbcxMobile_cxTimeTableIndex.html` | — | 页面骨架、隐藏字段、周次/学期选择器、tab |

其余为 vendor / 皮肤：

```
jquery-min.js  mui.min.js  zepto.min.js  vue.min.js  vant.min.js
mui.picker*.js  mui.poppicker.js  layer.js  picker.js  select.js
jwglxt-mobile_zh_CN.js   httpVueLoader.js
```

### 2.3 页面里的关键状态

| 位置 | 名称 | 含义 |
|---|---|---|
| hidden input | `#xnm_hide` | 学年，`2026` = 2026-2027 |
| hidden input | `#xqm_hide` | 学期：`3`=第1学期，`12`=第2学期，`16`=第3学期 |
| hidden input | `#zs_hide` | 当前周次，1 起 |
| JS 全局 | `kblx_str` | `'1'`=学生个人课表（默认），`'2'`=班级课表 |
| JS 全局 | `z` / `#zccd` | `cxZc` 返回的周次数组 / 周数 |
| JS 全局 | `courseTable[7][12]` | 7 天 × 12 节的渲染网格 |
| JS 全局 | `rqxxList` | 当前周 7 天日期，来自 `rqazcList` |

注意：**页面 hidden 的 `xnm/xqm` 常常指向默认学期（经常是下一学期）**，不能直接当“当前学期”用，必须按日期探测（见 6.3）。

### 2.4 渲染流程

1. 页面初始化。
2. `POST /kbcx/xskbcxMobile_cxZc.html {xnm, xqm}` 取整个学期的周次列表。
3. 默认选中第 1 周，写入 `#zs_hide`。
4. 组装请求参数（`cxTimetables.js` 的 `paramMap`）：
   ```js
   { xnm, zs, doType: 'app', xqm, kblx: '1' }
   ```
5. `POST /kbcx/xskbcxMobile_cxXsgrkb.html` 取数据：
   - `data.kblx`：渲染列数（实测为 7）
   - `data.rqazcList`：当前周 7 天日期
   - `data.kbList`：课程条目
6. 按 `xqj - 1`、`jcs` 的起始节次放入 `courseTable`，交给 `Timetable.setOption(...)` 渲染。
7. 「上一周 / 下一周」只改 `#zs_hide`（范围 1..`#zccd`）再重新请求。

### 2.5 如何重新拉取 H5 源码

先有有效会话（3.1），然后：

```bash
python3 - <<'PY'
import re, os, requests
from urllib.parse import urljoin, urlparse

base = "https://jwglxt.fjnu.edu.cn"
page = "/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html"
out = "/tmp/opencode/jwglxt_js"
os.makedirs(out, exist_ok=True)

OAUTH_URL = os.environ["OAUTH_URL"]  # 3.1 里的换票 URL
s = requests.Session()
s.headers["User-Agent"] = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
s.get(OAUTH_URL, timeout=20)
html = s.get(base + page, timeout=20).text
open(os.path.join(out, "index.html"), "w").write(html)

for src in re.findall(r'(?:src|href)="([^"]+\.(?:js|css))(?:\?[^"]*)?"', html):
    url = urljoin(base, src)
    if urlparse(url).netloc != "jwglxt.fjnu.edu.cn":
        continue
    name = os.path.basename(urlparse(url).path)
    r = s.get(url, timeout=20)
    open(os.path.join(out, name), "wb").write(r.content)
    print(name, len(r.content))
PY
```

定位技巧：

```bash
grep -n "cxXsgrkb\|xskbcxMobile_cxZc\|paramMap\|cxKbContent" *.js index.html
grep -n "zcd\|xqj\|jcs\|cdmc" cxTimetables.js | head
```

> H5 代码版权归正方/学校所有，只用于调试，不要把 vendor JS 复制进本仓库。

---

## 3. 鉴权

### 3.1 OAuth 换票

```
GET https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew
    ?token=<工作台 token>
    &sno=<学号>
    &userId=<uid>
    &orgId=2001
    &appId=37
    &state=2222
    &redirectUri=https://jwglxt.fjnu.edu.cn/jwglxt/auth/auth_cxKbxs.html
```

返回一串 302，最终落到：

```
/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

并写入 Cookie：

| Cookie | 说明 |
|---|---|
| `JSESSIONID` | 教务会话，短寿命 |
| `SF_cookie_3` | 学校网关附加 Cookie |

至少会下发 `JSESSIONID` 和 `SF_cookie_3`。用 `requests.Session()` 自动保存即可；不要只手工带 `JSESSIONID`。

### 3.2 token 寿命

- **工作台 token**（URL 里的 `token`）：寿命长，是自动续期的关键。
- **JSESSIONID**：短寿命，但可以用工作台 token 重新换。
- 只要工作台 token 未过期，就能无限续会话；过期后需要在 App 里重新打开一次「个人课表查询」，拿新 URL。

`tools/token_probe.py` 每小时探测一次并记录到 `work/token-probe.log`：

```
2026-12-16T14:27:38+08:00  ok      200   2758ms  jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

### 3.3 客户端如何拿 token

| 端 | 方式 |
|---|---|
| Python 脚本 | 从 `work/logcat.txt`、`work/capture/*.meta.json`、`work/oauth37.txt` 里找最新的 `appId=37` URL |
| 桌面端 | `discover_oauth()` 扫描仓库下的 `work/oauth37.txt` / `work/logcat.txt` / `work/capture/` |
| Android | 扫二维码导入：电脑 `python3 tools/make_qr.py` 生成含完整 OAuth URL 的二维码，App 内扫码 |
| 手动 | 直接把 URL 设为配置里的 `oauth_url` |

登录态迁移：

```
oauth URL（含工作台 token）
  → GET（跟随 302）
  → 新 JSESSIONID + SF_cookie_3
  → POST 课表接口
```

Android 把 Cookie 存进 `EncryptedSharedPreferences`；桌面端存在 `~/.config/dev.ohmyfustar.desktop/config.json` 的 `cache_json` / `oauth_url` 中。

### 3.4 验证会话是否有效

- 返回 HTML（以 `<` 开头）→ 会话失效。
- 返回 JSON 但 `xsxx` 为空 → 参数或权限问题。
- 最终停在登录页（不再落到课表页）→ 工作台 token 过期。

---

## 4. 接口清单

所有接口都在 `https://jwglxt.fjnu.edu.cn` 下，除特别说明外为 `POST` + `application/x-www-form-urlencoded`。

### 4.1 学生课表（主接口）

```
POST /jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html
```

| 参数 | 必填 | 含义 |
|---|---|---|
| `xnm` | 是 | 学年，`2026` = 2026-2027 |
| `xqm` | 是 | `3`=第1学期，`12`=第2学期，`16`=第3学期 |
| `doType` | 建议 | 固定 `app`；实测省略仍可返回数据 |
| `kblx` | 建议 | H5 传 `1`（学生）/ `2`（班级）；实测本账号返回相同数据 |
| `zs` | 否 | 周次 1..N。**省略时返回整学期**（见下） |

实测行为（2026-12-17）：

| 请求 | `kbList` | `rqazcList` | 说明 |
|---|---|---|---|
| 带 `zs=10` | 本账号 14 条 | 7 天 | 只返回第 10 周的常规课 + 第 10 周的单周课 |
| 不带 `zs` | 本账号 18 条 | 空 | 返回整学期全部常规课 + 全部单周课 |

**这是调课识别最省事的方式**：一次请求拿全，再按 `jxb_id` 对比，不需要逐周探测。

PC 变体同样可用，参数与返回一致：

```
POST /jwglxt/kbcx/xskbcx_cxXsKb.html
```

### 4.2 周次列表

```
POST /jwglxt/kbcx/xskbcxMobile_cxZc.html
  xnm=2026&xqm=3
```

返回数组，每项：

```json
{ "zs": "1", "rq": "2026-08-31/2026-09-06", "sfkckkb": true }
```

`zs` 从 1 到学期总周数（本学年实测 **25 周**），`rq` 是该周的起止日期。这是「学期共几周 / 每周起止」的权威来源。

### 4.3 节次时间

```
POST /jwglxt/jzgl/skxxMobile_cxRsdjc.html
  xnm=2026&xqm=3&xqh_id=2
```

返回 12 节：

```json
{ "jcmc": "1", "qssj": "08:20:00", "jssj": "09:05:00", "rsdm": "2", "rsdmc": "上午" }
```

`xqh_id` 来自课表条目的 `xqh_id`（校区），实测传 `2` 可用。客户端目前把时间硬编码在 `PERIOD_TIMES` 中，失败时应回退到这份常量。

共享的课表 JS 里还会请求：

```
POST /jwglxt/kbcx/jskbcxMobile_cxXqjc.html   # 节次配置（教师课表页共用）
```

### 4.4 其他已知但未使用的入口

| 接口 | 作用 |
|---|---|
| `GET /jwglxt/kbcx/xskbcxMobile_cxQtkbView.html?hasHeader=true` | 「其他课表」页面 |
| `GET /jwglxt/kbcx/xskbcxMobile_cxLiveVideoView.html?xqh_id=&xnm=&xqm=&cdbh=&zcd=&xqj=&jcor=` | 教室直播/录播入口 |
| `GET /jwglxt/auth/auth_cxKbxs.html` | 换票后的中转认证页 |
| `GET /jwglxt/auth/auth_wapLogin.html` | 认证页 |

### 4.5 验证码说明

H5 里有 `sfxyyzm` / `cxyzmlx`（正方 / 网易 / 顶象）验证码逻辑，但走工作台换票的会话不会触发。**不要**把换票接口当成绕过验证码的手段；它只是校方给 App 的单点登录。

---

## 5. 数据模型

### 5.1 响应顶层

```json
{
  "xsxx": {},
  "kbList": [],
  "rqazcList": [],
  "sjkList": [],
  "jxhjkcList": [],
  "xqjmcMap": { "1": "星期一" },
  "kblx": 7,
  "qsxqj": "1",
  "zs": null,
  "sjfwkg": true
}
```

另有 `xkkg`、`sfxsd`、`zckbsfxssj`、`xnxqsfkz`、`xskbsfxstkzt` 等功能开关字段，客户层目前不依赖。

| 字段 | 说明 |
|---|---|
| `xsxx` | 学生信息：`XM` 姓名、`XH` 学号、`BJMC` 班级、`ZYMC` 专业、`XNMC` 学年、`XQMMC` 学期 |
| `kbList` | 课程条目（核心） |
| `rqazcList` | 当前周 7 天日期；不带 `zs` 时为空 |
| `sjkList` | 实践课，H5 存进 `sessionStorage`，本账号为空 |
| `jxhjkcList` | 计划/合班课，同上，本账号为空 |
| `xqjmcMap` | 星期编号 → 中文 |
| `kblx` | 渲染列数，实测 7（与请求的 `kblx` 无关） |
| `qsxqj` | 课表起始星期（周末课表用），本账号为 1 |

### 5.2 `kbList` 关键字段

| 字段 | 类型 | 示例 | 说明 |
|---|---|---|---|
| `kcmc` | string | `课程A` | 课程名 |
| `xqj` | **string** | `"3"` | 星期 1..7。注意是字符串 |
| `xqjmc` | string | `星期三` | 星期中文 |
| `jc` | string | `1-2节` | 节次展示文本 |
| `jcs` | string | `1-2` | 节次数字，解析用这个 |
| `zcd` | string | `2-5周,8-19周` | 周次表达式（见 6.1） |
| `cdmc` | string | `教室A` | 教室，可能是在线教学 |
| `xm` | string | `教师A` | 教师 |
| `jxbmc` | string | `课程A-01班` | 教学班名 |
| `kch` | string | `1000000001` | 课程号 |
| `jxb_id` | string | `ABC123...` | **教学班 ID，调课对比的连接键** |
| `jxbsftkbj` | string | `"1"` | 「教学班是否调课班级」= 班级级历史标记，**不能**用来标某一周 |
| `oldjc` | string | `3` | 节次位掩码：bit0=第1节（`1-2` → `0b11`） |
| `oldzc` | string | `524286` | 周次位掩码：bit0=第1周（示例为第 2–19 周） |
| `xnm` / `xqm` | string | `2026` / `3` | 学年 / 学期 |
| `xqh_id` / `xqmc` | string | `2` / `校区A` | 校区 ID / 名称 |
| `cd_id` / `cdbh` | string | ... | 教室 ID / 编号 |
| `xf` / `zxs` | string | `4` / `64` | 学分 / 总学时 |

`oldjc` / `oldzc` 名字有误导性：它们不是“调课前的旧值”，而是当前节次 / 周次的位掩码。实测：

- `jc=1-2节` → `oldjc=3`（bit0+bit1）
- `jc=7-8节` → `oldjc=192`（bit6+bit7）
- `oldzc=524286` 展开为第 2–19 周（bit1..bit18）

### 5.3 `rqazcList`

```json
[
  { "xqj": "1", "xqjmc": "星期一", "rq": "2026-11-02" },
  ...
]
```

只包含所请求的那一周（7 天）。**不带 `zs` 时该数组为空**，需要另取周次列表或单周日期。

### 5.4 字段陷阱

1. `xqj` 是字符串，不是数字。Kotlin 用 `optInt` 能兼容；Rust/JS 必须显式转。
2. 优先用 `jcs`（`1-2`）解析节次，`jc`（`1-2节`）只用于展示。
3. `zcd` 不只有区间，还有 `第10周` 这种单周覆盖（见 6.1）。
4. `jxbsftkbj` 是班级级历史标记，不是“本周调课”。
5. 同一个 `jxb_id` 会有多条记录（常规 + 多条单周），必须用 `jxb_id` 关联。
6. 单周记录的 `cdmc` 可能为空；对比教室前先判断非空。
7. `kblx` 请求值和服务端返回值不是一回事，别拿响应里的 7 当“学生/班级”判断。

---

## 6. 解析与调度算法

### 6.1 周次 `zcd`

语法（实测）：

```
2-5周,8-19周
8-10周(双)
2-3周,5周,8-10周(双),11-19周
第4周
第10周
```

解析规则：

1. 去掉 `周`、`第`、`(`、`)`、`（`、`）`。
2. 按 `,`、`，`、`、` 分段。
3. 每段匹配：
   - `a-b[单双]`：取区间，按单/双周过滤
   - `a[单双]`：取单周
4. 返回排序去重的周次集合。

伪代码：

```text
for token in split(zcd):
    token = trim(remove(token, "周第()（）"))
    if match ^(\d+)-(\d+)([单双])?$:
        for w in a..b:
            if parity == 单 and w even: skip
            if parity == 双 and w odd:  skip
            add w
    elif match ^(\d+)([单双])?$:
        add a
```

`第N周` 必须支持，否则会丢掉所有调课/补课记录（这是之前真实踩过的坑）。

### 6.2 节次

```text
jcs = "1-2"  → start=1, end=2
jcs = "5"    → start=5, end=5
```

时间表（2026 学年，来自 `skxxMobile_cxRsdjc`）：

| 节 | 时间 | 节 | 时间 |
|---|---|---|---|
| 1 | 08:20–09:05 | 7 | 15:50–16:35 |
| 2 | 09:15–10:00 | 8 | 16:45–17:30 |
| 3 | 10:20–11:05 | 9 | 18:30–19:15 |
| 4 | 11:15–12:00 | 10 | 19:25–20:10 |
| 5 | 14:00–14:45 | 11 | 20:20–21:05 |
| 6 | 14:55–15:40 | 12 | 21:15–22:00 |

### 6.3 学期与周次定位

页面 hidden 的 `xnm/xqm` 不可信。客户端算法：

1. 候选学期：
   ```
   (page.xnm, page.xqm)
   (page.xnm, "3")
   (page.xnm, "12")
   (page.xnm, "16")
   (page.xnm + 1, "3")
   ```
2. 逐个用 `zs=1` 请求，读 `rqazcList[0].rq` 作为第 1 周周一。
3. 判断 `today ∈ [monday, monday + 20 周)`，命中即为当前学期。
4. 当前周 = `weeks_between(monday, today) + 1`，客户端夹在 `1..30`。

已知限制：`cxZc` 显示本学期共 **25 周**，而代码只判断 20 周；学期末（第 21 周以后）可能识别失败。后续应改为用 `cxZc` 的周数。

### 6.4 调课识别（重点）

官方数据里没有“这是调课”的独立字段。真实表示方式是：

- 常规记录：`zcd=2-3周,5周,8-10周(双),11-19周`
- 单周覆盖：`zcd=第10周`，同一 `jxb_id`，可改星期/节次/教室

正确算法：

```text
1. 拉整学期（不带 zs），得到全部条目
2. regular = { jxb_id → 第一条常规条目 }
3. 对每条 zcd 以 "第" 开头的记录：
     r = regular[jxb_id]
     timeChanged = xqj != r.xqj || jcs != r.jcs
     roomChanged = cdmc 非空 && r.cdmc 非空 && cdmc != r.cdmc
     adjusted = timeChanged || roomChanged
     note = 时间/教室/时间+教室
```

实测案例（只保留判定所需的周次/节次，课程名省略）：

| 单周记录 | 常规安排 | 结论 | 标记 |
|---|---|---|---|
| 第 4 周，周三 1-2 节，原教室 | 周三 1-2 节，原教室 | 空周的补课，不算改时间 | 不标 |
| 第 10 周，周日 7-8 节 | 周三 1-2 节 | 换了星期/节次 | 时间调整 |
| 第 10 周，周三 3-4 节，户外 | 周三 3-4 节，原教室 | 只换教室 | 教室调整 |
| 第 14 周，周三 3-4 节，另一教室 | 周三 3-4 节，原教室 | 只换教室 | 教室调整 |

**错误做法**：用 `jxbsftkbj == "1"` 给该教学班的所有课打「调」角标。它只表示这个班历史上被调过，会把第 16 周的正常课也标错。

当前实现：

- Android：`TimetableRepository.annotateAdjustments()`，因为按周请求拿不到常规条目，会额外查 2/8/12/16 周建立档案。
- 桌面：`annotate_adjustments()`，逻辑相同。
- **推荐优化**：直接请求整学期（不带 `zs`），在同一个响应内完成对比，去掉参考周请求。

### 6.5 提醒

两端都把课程展开成具体 occurrence（日期 + 起止时间），再按相对分钟数提醒。

- 默认提前 **45** / **23** 分钟，设置里可改。
- Android：`ReminderScheduler` 用 `AlarmManager.setExactAndAllowWhileIdle`（无权限时降级），提前 7 天排程；`BootReceiver` 开机重排；`ReminderReceiver` 发通知并刷新“下一节课”倒计时。
- 桌面：`check_reminders()` 每 30 秒轮询，补发已错过但仍在窗口内的提醒，状态写入 `config.reminder_fired`。
- 倒计时只在第一个提醒窗口内显示，避免全天挂着一个“下一节课”。

---

## 7. 客户端 CodeMap

### 7.1 Android（`app/src/main/java/dev/ohmyfustar/app/`）

| 文件 | 作用 | 关键符号 |
|---|---|---|
| `data/Models.kt` | 数据模型 + 周次/节次常量 | `Course`、`Timetable`、`parseWeeks`、`PERIOD_TIMES` |
| `data/TimetableRepository.kt` | 网络、会话、学期探测、调课标注 | `load`、`loadOnce`、`query`、`detectByDate`、`annotateAdjustments` |
| `data/CookiePersistence.kt` | Cookie 持久化 | `load` / `save` |
| `data/AppPrefs.kt` | 加密偏好（`ohmyfustar_secure.xml`），迁移旧明文 | `get` |
| `ui/TimetableViewModel.kt` | UI 状态、刷新、导入 token、缓存 | `UiState`、`importToken`、`loadWeek` |
| `ui/AppRoot.kt` | Compose UI：周视图、今日、设置、扫码 | `WeekGrid`、`TodayList`、调课角标（`course.adjusted`） |
| `reminder/ReminderScheduler.kt` | 闹钟排程、补发、通知 | `reschedule`、`buildOccurrences` |
| `reminder/ReminderReceiver.kt` | 闹钟触发 | 发通知 + `NextClassNotifier.update` |
| `reminder/NextClassNotifier.kt` | 常驻“下一节课”倒计时 | `update`（带窗口门控） |
| `reminder/BootReceiver.kt` | 开机重排 | `BOOT_COMPLETED` |
| `widget/TimetableWidget.kt` | 桌面小组件 | — |

### 7.2 桌面端（`desktop/`）

| 文件 | 作用 | 关键符号 |
|---|---|---|
| `src-tauri/src/main.rs` | 后端：配置、会话、请求、解析、提醒、托盘、自启 | `load_impl`、`query`、`detect_semester`、`parse_weeks`、`parse_period_range`、`annotate_adjustments`、`check_reminders`、`setup_tray` |
| `ui/app.js` | 前端：状态、渲染、键盘快捷键 | `parseWeeks`、`parseData`、`renderWeek`、`renderToday` |
| `ui/index.html` | 布局 | — |
| `ui/style.css` | 样式，含 `.adjust-badge` | — |
| `src-tauri/tauri.conf.json` | 窗口 / 打包配置 | — |

配置路径：`~/.config/dev.ohmyfustar.desktop/config.json`
（`oauth_url`、`cache_json`、`cache_week`、提醒偏移、`reminder_fired`、`autostart`）。

### 7.3 工具脚本（`tools/`）

| 脚本 | 用途 |
|---|---|
| `fetch_kb.py` | 换票 + 拉单周课表 + 导出 JSON / ICS |
| `token_probe.py` | 定时探测工作台 token 是否还能换票 |
| `make_qr.py` | 把 OAuth URL 生成二维码，供 Android 扫码 |
| `capture.py` | mitmproxy addon，保存请求/响应到 `work/capture/` |
| `frida-dump.js` | hook WebView / OkHttp，定位 H5 与接口 |
| `recon.py` | APK 静态侦察（manifest、dex 统计、关键词） |
| `build_app.sh` | 构建 debug APK 到 `out/ohmyfustar-debug.apk` |

### 7.4 数据流

```
oauth_url / JSESSIONID
        │
        ├─ 单周请求 (zs=N) ──→ 课表 + 7 天日期 ──→ UI / 缓存
        │
        └─ 整学期请求 (无 zs) ─→ 全量条目 ──→ 调课对比
                                      │
                                      └─ 展开 week × weekday ─→ 提醒 occurrence
```

---

## 8. 调试手册

### 8.1 最小 Python 请求

```python
import os
import requests

OAUTH_URL = os.environ["OAUTH_URL"]  # 见 3.1
s = requests.Session()
s.headers["User-Agent"] = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "Chrome/120 Mobile Safari/537.36"
)
s.get(OAUTH_URL, timeout=20)

r = s.post(
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html",
    data={"xnm": "2026", "xqm": "3", "kblx": "1", "doType": "app", "zs": "10"},
    timeout=20,
)
print(r.status_code, r.headers.get("content-type"))
data = r.json()
print(len(data["kbList"]), data["rqazcList"][0]["rq"])
```

### 8.2 整学期 vs 单周

```python
full = s.post(
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html",
    data={"xnm": "2026", "xqm": "3", "kblx": "1", "doType": "app"},
    timeout=20,
).json()

one_offs = [c for c in full["kbList"] if c["zcd"].startswith("第")]
print(one_offs)   # 所有单周/调课记录
```

判断是否真的改了时间/教室：

```python
regular = {}
for c in full["kbList"]:
    if not c["zcd"].startswith("第"):
        regular.setdefault(c["jxb_id"], c)

for c in full["kbList"]:
    if not c["zcd"].startswith("第"):
        continue
    r = regular.get(c["jxb_id"])
    if not r:
        print("无常规档案", c["kcmc"], c["zcd"])
        continue
    moved = (c["xqj"] != r["xqj"] or c["jcs"] != r["jcs"])
    room = c["cdmc"].strip() and r["cdmc"].strip() and c["cdmc"].strip() != r["cdmc"].strip()
    print(c["kcmc"], c["zcd"], "时间" if moved else "", "教室" if room else "")
```

### 8.3 定位 H5 源码

见 2.5。常见文件路径：

```
/jwglxt/js/comp/jwglxt/pkgl/app/cxTimetables.js
/jwglxt/js/comp/jwglxt/pkgl/app/cxTimetable.min.js
/jwglxt/js/comp/jwglxt/app/picker.js
/jwglxt/js/comp/jwglxt/app/select.js
```

### 8.4 构建与测试

```bash
# Android
tools/build_app.sh
adb install -r out/ohmyfustar-debug.apk

# 桌面
cd desktop/src-tauri && cargo build
cargo test          # 含调课判定单测

# Python
python3 tools/fetch_kb.py --week 16
```

---

## 9. 已知问题与后续优化

| 问题 | 影响 | 建议 |
|---|---|---|
| 学期按 20 周判断，实际 25 周 | 学期末自动识别可能失败 | 用 `cxZc` 返回的周数 |
| 调课标注要额外查 2/8/12/16 周 | 每次加载多 1..4 个请求 | 改为整学期一次请求（不带 `zs`） |
| 节次时间硬编码 | 作息调整后提醒时间会错 | 启动时拉 `skxxMobile_cxRsdjc`，失败再回退常量 |
| `jxbsftkbj` 语义容易误用 | 会给所有课打「调」标 | 只用 `第N周` + `jxb_id` 对比 |
| 工作台 token 过期 | 需要重新扫码/打开课表 | 保留 token 探测与提示 |
| `jwglxt` 仅校园网/VPN 可达 | 校外首次刷新失败 | 文档提示先连 VPN |
| H5 的 `?ver=29953597` 会变 | 按固定文件名抓取可能 404 | 从页面 `src`/`href` 动态解析 |
| 单周记录 `cdmc` 为空 | 误判为“教室变化” | 已加非空判断 |
| 页面 hidden `xnm/xqm` 指向下一学期 | 直接使用会查错学期 | 保持按日期探测 |

---

## 10. 术语表

| 术语 | 含义 |
|---|---|
| `xnm` | 学年，`2026` = 2026-2027 |
| `xqm` | 学期，`3`/`12`/`16` = 第 1/2/3 学期 |
| `zs` | 周次，1 起；省略表示整学期 |
| `kblx` | 课表类型：1 学生 / 2 班级 |
| `zcd` | 周次表达式 |
| `jc` / `jcs` | 节次展示文本 / 节次数字 |
| `jxb_id` | 教学班 ID，调课对比的连接键 |
| `jxbsftkbj` | 教学班是否调课班级（历史标记，不是本周） |
| `oldjc` / `oldzc` | 节次 / 周次位掩码 |
| occurrence | 展开后的单次课程（日期 + 起止时间） |

---

## 附：相关文件

```
notes/01-recon.md              APK 静态侦察
notes/02-timetable-api.md      接口逆向记录（早期版本）
notes/domains.json             LEGO 域名映射
tools/fetch_kb.py              拉取 / 导出
tools/token_probe.py           token 寿命探针
tools/make_qr.py               token 二维码
tools/capture.py               mitmproxy 抓包
tools/frida-dump.js            运行时 hook
app/.../data/TimetableRepository.kt
desktop/src-tauri/src/main.rs
```