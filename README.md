# OhMyFuStar

从福star（福建师范大学，`com.systoon.fushida`）中提取个人课表功能的研究项目。

当前阶段：**静态侦察已完成**。结论是课表不在 APK 内，需要走动态抓取/运行时分析，详见 [notes/01-recon.md](notes/01-recon.md)。

## 目录

| 路径 | 用途 |
|---|---|
| `work/fustar.apk` | 样本软链（指向 `~/Downloads/fustar.apk`，不入库） |
| `work/` | 解包中间产物、抓包结果（不入库） |
| `sources/` | jadx 反编译输出（不入库） |
| `tools/recon.py` | 静态侦察：manifest、dex 统计、关键词扫描 |
| `tools/frida-dump.js` | 运行时侦察：WebView URL、JS bridge、OkHttp 请求 |
| `tools/capture.py` | mitmproxy addon：抓取并保存 fjnu/systoon 相关流量 |
| `notes/` | 侦察报告、domains 映射、manifest |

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

## 下一步

1. 动态抓包，定位课表微应用的 H5 URL 和登录态传递方式。
2. 若被证书固定拦住，先上 frida unpinning；若课表接口有 native 签名，再考虑引入 REA 分析 `libRiskStub.so`。
3. 摸清数据来源后，再决定产出形态（脚本 / 独立网页 / 小程序）。

仅用于提取本人账号的课表数据，不要做成公共爬虫。