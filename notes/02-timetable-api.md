# 课表接口逆向记录

抓包日期：2026-12-16，账号本人。文中 token / 学号一律省略。

> 2026-12-17 更新：后续发现 `zs` 会决定返回哪一周的课程、单周调课记录写作 `zcd=第N周`，并据此实现了调课标注。完整的接口、字段和算法见 [CODE_MAP.md](../CODE_MAP.md)；本文保留最初的抓包链路记录。

## 1. 完整链路

```
福star 首页「个人课表查询」
  └─ GET  https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew
          ?token=<工作台 token>&sno=<学号>&userId=<uid>&orgId=2001
          &appId=37&state=2222
          &redirectUri=https://jwglxt.fjnu.edu.cn/jwglxt/auth/auth_cxKbxs.html
  └─ 302 -> jwglxt 认证页，写入 JSESSIONID
  └─ GET  https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
  └─ POST https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html
          xnm=2026&xqm=3&kblx=1&doType=app&zs=16
```

`appId=37` 就是教务系统（课表）这个微应用。工作台的 `getOauthCodeNew` 负责把 App 登录态换成教务系统的单点票据，之后全靠 `JSESSIONID`。

## 2. 数据接口

`POST /jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html`

| 参数 | 含义 |
|---|---|
| `xnm` | 学年，`2026` = 2026-2027 |
| `xqm` | 学期：`3`=第1学期，`12`=第2学期，`16`=第3学期 |
| `kblx` | 课表类型，`1`=学生课表 |
| `doType` | 固定 `app` |
| `zs` | 当前周次；**同时决定返回哪一周的课程**。省略时返回整学期全部条目（详见 [CODE_MAP.md](../CODE_MAP.md)） |

响应 JSON：

- `xsxx`：学号 `XH`、姓名 `XM`、班级 `BJMC`、专业 `ZYMC`、学年 `XNMC`、学期 `XQMMC`
- `kbList[]`：课程条目，关键字段
  - `kcmc` 课程名，`xqj` 星期（1-7），`jc` / `jcs` 节次，`zcd` 周次
  - `cdmc` 教室，`xm` 教师，`jxbmc` 教学班，`kch` 课程号
- `rqazcList[]`：当前周 7 天的日期，用来反推第 1 周周一

节次时间来自另一个接口 `POST /jwglxt/jzgl/skxxMobile_cxRsdjc.html`，2026 年作息：

```
1 08:20-09:05   2 09:15-10:00   3 10:20-11:05   4 11:15-12:00
5 14:00-14:45   6 14:55-15:40   7 15:50-16:35   8 16:45-17:30
9 18:30-19:15  10 19:25-20:10  11 20:20-21:05  12 21:15-22:00
```

## 3. 自动续期（已实现）

App 的「不用续期」其实是在工作台 token 层静默换票。脚本现在复刻了这一步：

```
work/logcat.txt / work/capture/*.meta.json 里最新的 appId=37 getOauthCodeNew URL
  └─ GET 该 URL（带工作台 token）
     └─ 302 org.app -> 302 jwglxt/auth -> 302 auth_wapLogin -> 200 课表页
        └─ 拿到新的 JSESSIONID
           └─ POST cxXsgrkb 查课表
```

实测：token 复用多次都有效，20 分钟后仍能换到新会话。工作台 token 过期时，跟随重定向会落到登录页，脚本会提示重新打开一次课表。

认证优先级：

1. `--jsessionid`（手动指定）
2. `--oauth-url` 或自动从 `work/logcat.txt` / `work/capture/` 找 appId=37 的 URL
3. 最新抓包里的 `JSESSIONID`（兜底）

## 4. 复现脚本

```bash
# 首次或 token 过期后：手机上打开一次「个人课表查询」
# 之后直接跑（自动续期，不再需要手机）
python3 tools/fetch_kb.py --week 16
```

输出：

- `out/timetable-<xnm>-<xqm>.json`：原始响应
- `out/timetable-<xnm>-<xqm>.ics`：每周重复展开成单次事件，可直接导入日历

## 5. token 寿命探针

`tools/token_probe.py` 每小时用存下的 `getOauthCodeNew` URL 换一次票，按最终落点判断 token 是否还有效，追加到 `work/token-probe.log`：

```
2026-12-16T14:27:38+08:00  ok      200   2758ms  jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html
```

- `ok`：换票成功，落到课表页
- `expired`：落到登录页，工作台 token 失效
- `error` / `unknown`：网络或异常情况

单次运行（cron 友好，退出码 0/2/1）：

```bash
python3 tools/token_probe.py
python3 tools/token_probe.py --loop --interval 3600   # 常驻模式
```

已注册 systemd 用户定时器（每小时一次）：

```bash
systemctl --user list-timers ohmyfustar-probe.timer
journalctl --user -u ohmyfustar-probe.service -n 5
systemctl --user disable --now ohmyfustar-probe.timer   # 停止
```

测寿命期间尽量**不要打开福star 的课表**，也不要在其他设备重登，否则 token 可能被续命，测出来会偏长。观察 24 小时后看第一条 `expired` 的时间即可。

## 6. 限制与风险

- 工作台 token 过期后需要重新在 App 里打开一次课表；`JSESSIONID` 失效则无需人工介入。
- `jwglxt.fjnu.edu.cn` 解析到校园网内网地址，校外需先连学校 VPN。
- 课表页隐藏字段 `xnm_hide` / `xqm_hide` 指向的是页面默认学期（常常是下学期），不能直接当当前学期用；App 改成按「第 1 周周一 + 20 周」的日期区间判断。
- 学期参数要跟当前学年匹配，跨学期后改 `--xnm/--xqm`。
- 抓包与输出含姓名、学号、token，`work/`、`out/` 均已 gitignore，不要外发。
- 仅用于本人账号的数据导出；不要做成多账号爬虫或对外服务。