use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use chrono::{Days, Local, NaiveDate};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tauri::Manager;

const ENDPOINT: &str = "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html";
const PAGE_URL: &str =
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html";
const UA: &str =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36";

/// Where to look for work/oauth37.txt and captured traffic.
/// Override with OHMYFUSTAR_DIR when the project lives elsewhere.
fn repo_dir() -> PathBuf {
    std::env::var("OHMYFUSTAR_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("/mnt/projects/Tools/Android/OhMyFuStar"))
}

#[derive(Serialize, Deserialize, Clone)]
#[serde(default)]
struct Config {
    oauth_url: String,
    xnm: String,
    xqm: String,
    cache_json: String,
    cache_week: u32,
    cache_week1: String,
    cache_sem_xnm: String,
    cache_sem_xqm: String,
    cache_detected: String,
    cache_time: u64,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            oauth_url: String::new(),
            xnm: String::new(),
            xqm: String::new(),
            cache_json: String::new(),
            cache_week: 1,
            cache_week1: String::new(),
            cache_sem_xnm: String::new(),
            cache_sem_xqm: String::new(),
            cache_detected: String::new(),
            cache_time: 0,
        }
    }
}

struct Inner {
    client: reqwest::blocking::Client,
    config: Mutex<Config>,
    config_path: PathBuf,
    session_ready: Mutex<bool>,
    page_html: Mutex<String>,
}

#[derive(Clone)]
struct AppState {
    inner: Arc<Inner>,
}

#[derive(Serialize)]
struct StatePayload {
    oauth_set: bool,
    xnm: String,
    xqm: String,
    detected: String,
    cache_json: String,
    cache_week: u32,
    cache_time: u64,
}

#[derive(Serialize)]
struct LoadPayload {
    week: u32,
    semester: String,
    raw_json: String,
}

enum QueryError {
    Expired,
    Other(String),
}

fn save_config(inner: &Inner, cfg: &Config) -> Result<(), String> {
    let text = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    fs::write(&inner.config_path, text).map_err(|e| e.to_string())
}

fn discover_oauth(dir: &Path) -> Option<String> {
    let direct = dir.join("work/oauth37.txt");
    if let Ok(text) = fs::read_to_string(&direct) {
        let url = text.trim().to_string();
        if url.contains("appId=37") {
            return Some(url);
        }
    }

    let log = dir.join("work/logcat.txt");
    if let Ok(text) = fs::read_to_string(&log) {
        let needle =
            "https://org.app.fjnu.edu.cn/workbench/member/app/getOauthCodeNew?";
        let mut last: Option<String> = None;
        for (idx, _) in text.match_indices(needle) {
            let rest = &text[idx..];
            let end = rest
                .find(|c: char| c.is_whitespace() || matches!(c, '"' | '\'' | '<' | '>'))
                .unwrap_or(rest.len());
            let candidate = &rest[..end];
            if candidate.contains("appId=37") {
                last = Some(candidate.to_string());
            }
        }
        if last.is_some() {
            return last;
        }
    }

    let capture = dir.join("work/capture");
    if let Ok(entries) = fs::read_dir(capture) {
        let mut best: Option<(SystemTime, String)> = None;
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|e| e.to_str()) != Some("json") {
                continue;
            }
            let Ok(text) = fs::read_to_string(&path) else {
                continue;
            };
            let Ok(value) = serde_json::from_str::<Value>(&text) else {
                continue;
            };
            let Some(url) = value.get("url").and_then(|v| v.as_str()) else {
                continue;
            };
            if !url.contains("getOauthCodeNew") || !url.contains("appId=37") {
                continue;
            }
            let modified = entry
                .metadata()
                .and_then(|m| m.modified())
                .unwrap_or(SystemTime::UNIX_EPOCH);
            if best.as_ref().map_or(true, |(t, _)| modified > *t) {
                best = Some((modified, url.to_string()));
            }
        }
        if let Some((_, url)) = best {
            return Some(url);
        }
    }

    None
}

fn open_session(inner: &Inner, oauth_url: &str) -> Result<String, String> {
    let response = inner
        .client
        .get(oauth_url)
        .header(reqwest::header::USER_AGENT, UA)
        .send()
        .map_err(|e| format!("网络错误: {e}"))?;
    let final_url = response.url().to_string();
    if !final_url.contains("xskbcxMobile_cxTimeTableIndex") {
        return Err("token 已失效，请在设置里更新换票 URL".to_string());
    }
    let html = response.text().map_err(|e| e.to_string())?;
    *inner.session_ready.lock().unwrap() = true;
    *inner.page_html.lock().unwrap() = html.clone();
    Ok(html)
}

fn ensure_session(inner: &Inner, oauth_url: &str) -> Result<(), String> {
    if !*inner.session_ready.lock().unwrap() {
        open_session(inner, oauth_url)?;
    }
    Ok(())
}

fn query(
    inner: &Inner,
    semester: &(String, String),
    week: u32,
) -> Result<(String, Value), QueryError> {
    let form = [
        ("xnm", semester.0.as_str()),
        ("xqm", semester.1.as_str()),
        ("kblx", "1"),
        ("doType", "app"),
        ("zs", &week.to_string()),
    ];
    let response = inner
        .client
        .post(ENDPOINT)
        .header(reqwest::header::USER_AGENT, UA)
        .header(reqwest::header::REFERER, PAGE_URL)
        .form(&form)
        .send()
        .map_err(|e| QueryError::Other(format!("网络错误: {e}")))?;
    let status = response.status();
    let text = response
        .text()
        .map_err(|e| QueryError::Other(e.to_string()))?;
    if !status.is_success() {
        return Err(QueryError::Other(format!("HTTP {}", status.as_u16())));
    }
    if text.trim_start().starts_with('<') {
        return Err(QueryError::Expired);
    }
    let value: Value =
        serde_json::from_str(&text).map_err(|e| QueryError::Other(e.to_string()))?;
    if value.get("xsxx").map(|v| v.is_null()).unwrap_or(true) {
        return Err(QueryError::Expired);
    }
    Ok((text, value))
}

fn query_with_retry(
    inner: &Inner,
    oauth_url: &str,
    semester: &(String, String),
    week: u32,
) -> Result<(String, Value), String> {
    ensure_session(inner, oauth_url)?;
    match query(inner, semester, week) {
        Ok(result) => Ok(result),
        Err(QueryError::Expired) => {
            *inner.session_ready.lock().unwrap() = false;
            open_session(inner, oauth_url)?;
            query(inner, semester, week).map_err(|e| match e {
                QueryError::Expired => "会话再次失效".to_string(),
                QueryError::Other(msg) => msg,
            })
        }
        Err(QueryError::Other(msg)) => Err(msg),
    }
}

fn hidden_value(html: &str, id: &str) -> Option<String> {
    let needle = format!("id=\"{}\"", id);
    let idx = html.find(&needle)?;
    let segment = &html[idx..(idx + 300).min(html.len())];
    let v = segment.find("value=\"")?;
    let start = v + 7;
    let end = segment[start..].find('"')? + start;
    Some(segment[start..end].to_string())
}

fn parse_semester(html: &str) -> (String, String) {
    (
        hidden_value(html, "xnm_hide").unwrap_or_default(),
        hidden_value(html, "xqm_hide").unwrap_or_default(),
    )
}

fn first_date(value: &Value) -> Option<NaiveDate> {
    let raw = value
        .get("rqazcList")?
        .get(0)?
        .get("rq")?
        .as_str()?;
    NaiveDate::parse_from_str(raw, "%Y-%m-%d").ok()
}

fn detect_semester(
    inner: &Inner,
    oauth_url: &str,
    page: &(String, String),
    today: NaiveDate,
) -> Result<((String, String), NaiveDate), String> {
    let mut candidates: Vec<(String, String)> = vec![page.clone()];
    for q in ["3", "12", "16"] {
        candidates.push((page.0.clone(), q.to_string()));
    }
    if let Ok(year) = page.0.parse::<i32>() {
        candidates.push(((year + 1).to_string(), "3".to_string()));
    }
    candidates.dedup();

    for candidate in candidates {
        let Ok((_, json)) = query_with_retry(inner, oauth_url, &candidate, 1) else {
            continue;
        };
        let Some(monday) = first_date(&json) else {
            continue;
        };
        let end = monday.checked_add_days(Days::new(140)).unwrap_or(monday);
        if today >= monday && today < end {
            return Ok((candidate, monday));
        }
    }
    Err("无法识别当前学期，请在设置里填写 xnm/xqm".to_string())
}

fn load_impl(inner: &Arc<Inner>, forced_week: Option<u32>) -> Result<LoadPayload, String> {
    let mut cfg = inner.config.lock().unwrap().clone();
    if cfg.oauth_url.is_empty() {
        if let Some(url) = discover_oauth(&repo_dir()) {
            cfg.oauth_url = url;
            *inner.config.lock().unwrap() = cfg.clone();
            save_config(inner, &cfg)?;
        } else {
            return Err("还没有 token，请在设置里粘贴换票 URL".to_string());
        }
    }

    let today = Local::now().date_naive();
    let override_set = !cfg.xnm.is_empty() && !cfg.xqm.is_empty();

    let cached = if !override_set && !cfg.cache_week1.is_empty() {
        NaiveDate::parse_from_str(&cfg.cache_week1, "%Y-%m-%d")
            .ok()
            .map(|monday| (monday, (cfg.cache_sem_xnm.clone(), cfg.cache_sem_xqm.clone())))
            .filter(|(monday, _)| {
                let end = monday.checked_add_days(Days::new(140)).unwrap_or(*monday);
                today >= *monday && today < end
            })
    } else {
        None
    };

    if cached.is_none() || !*inner.session_ready.lock().unwrap() {
        open_session(inner, &cfg.oauth_url)?;
    }

    let (semester, week1) = if let Some((monday, sem)) = cached {
        (sem, monday)
    } else if override_set {
        let (_, json) = query_with_retry(inner, &cfg.oauth_url, &(cfg.xnm.clone(), cfg.xqm.clone()), 1)?;
        let monday = first_date(&json).ok_or("无法读取第 1 周日期")?;
        ((cfg.xnm.clone(), cfg.xqm.clone()), monday)
    } else {
        let page = {
            let html = inner.page_html.lock().unwrap().clone();
            if html.is_empty() {
                open_session(inner, &cfg.oauth_url)?;
                inner.page_html.lock().unwrap().clone()
            } else {
                html
            }
        };
        detect_semester(inner, &cfg.oauth_url, &parse_semester(&page), today)?
    };

    let days = today.signed_duration_since(week1).num_days();
    let computed_week = (days / 7 + 1).clamp(1, 30) as u32;
    let week = forced_week.unwrap_or(computed_week);

    let (raw, json) = query_with_retry(inner, &cfg.oauth_url, &semester, week)?;
    let xs = json.get("xsxx").cloned().unwrap_or(Value::Null);
    let year = xs.get("XNMC").and_then(|v| v.as_str()).unwrap_or("");
    let term = xs.get("XQMMC").and_then(|v| v.as_str()).unwrap_or("");
    let detected = format!("{} 第{}学期", year, term);

    cfg.cache_sem_xnm = semester.0.clone();
    cfg.cache_sem_xqm = semester.1.clone();
    cfg.cache_week1 = week1.to_string();
    cfg.cache_json = raw.clone();
    cfg.cache_week = week;
    cfg.cache_detected = detected.clone();
    cfg.cache_time = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    *inner.config.lock().unwrap() = cfg.clone();
    save_config(inner, &cfg)?;

    Ok(LoadPayload {
        week,
        semester: detected,
        raw_json: raw,
    })
}

#[tauri::command]
fn get_state(state: tauri::State<AppState>) -> StatePayload {
    let cfg = state.inner.config.lock().unwrap().clone();
    StatePayload {
        oauth_set: !cfg.oauth_url.is_empty(),
        xnm: cfg.xnm,
        xqm: cfg.xqm,
        detected: cfg.cache_detected,
        cache_json: cfg.cache_json,
        cache_week: cfg.cache_week,
        cache_time: cfg.cache_time,
    }
}

#[tauri::command]
async fn load_timetable(
    state: tauri::State<'_, AppState>,
    week: Option<u32>,
) -> Result<LoadPayload, String> {
    let inner = state.inner.clone();
    tauri::async_runtime::spawn_blocking(move || load_impl(&inner, week))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
fn save_settings(
    state: tauri::State<AppState>,
    oauth_url: String,
    xnm: String,
    xqm: String,
) -> Result<(), String> {
    let inner = &state.inner;
    let mut cfg = inner.config.lock().unwrap();
    cfg.oauth_url = oauth_url.trim().to_string();
    cfg.xnm = xnm.trim().to_string();
    cfg.xqm = xqm.trim().to_string();
    save_config(inner, &cfg)
}

#[tauri::command]
fn import_from_repo(state: tauri::State<AppState>) -> Result<String, String> {
    let url = discover_oauth(&repo_dir())
        .ok_or_else(|| "项目里没找到换票 URL，先运行抓包或打开一次课表".to_string())?;
    let inner = &state.inner;
    let mut cfg = inner.config.lock().unwrap();
    cfg.oauth_url = url.clone();
    save_config(inner, &cfg)?;
    Ok(url)
}

#[derive(Serialize)]
struct TokenPayload {
    url: String,
    svg: String,
}

#[tauri::command]
fn token_qr(state: tauri::State<AppState>) -> Result<TokenPayload, String> {
    let url = {
        let cfg = state.inner.config.lock().unwrap();
        cfg.oauth_url.clone()
    };
    if url.is_empty() {
        return Err("还没有 token".to_string());
    }
    let code = qrcode::QrCode::new(url.as_bytes()).map_err(|e| e.to_string())?;
    let svg = code
        .render::<qrcode::render::svg::Color>()
        .min_dimensions(240, 240)
        .quiet_zone(true)
        .build();
    Ok(TokenPayload { url, svg })
}

#[tauri::command]
fn log_from_js(msg: String) {
    eprintln!("[js] {msg}");
}

fn headless() {
    if std::env::args().any(|arg| arg == "--qr") {
        let path = std::env::var("HOME")
            .map(|h| PathBuf::from(h).join(".config/dev.ohmyfustar.desktop/config.json"))
            .unwrap();
        let cfg: Config = fs::read_to_string(&path)
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default();
        if cfg.oauth_url.is_empty() {
            eprintln!("error: no token in {path:?}");
            std::process::exit(1);
        }
        let code = qrcode::QrCode::new(cfg.oauth_url.as_bytes()).expect("qr");
        let svg = code
            .render::<qrcode::render::svg::Color>()
            .min_dimensions(240, 240)
            .quiet_zone(true)
            .build();
        println!("qr ok url_len={} svg_len={}", cfg.oauth_url.len(), svg.len());
        return;
    }

    let path = std::env::temp_dir().join("ohmyfustar-headless.json");
    let cfg: Config = fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default();
    let jar = reqwest::cookie::Jar::default();
    let client = reqwest::blocking::Client::builder()
        .cookie_provider(Arc::new(jar))
        .timeout(Duration::from_secs(25))
        .build()
        .expect("client");
    let inner = Arc::new(Inner {
        client,
        config: Mutex::new(cfg),
        config_path: path,
        session_ready: Mutex::new(false),
        page_html: Mutex::new(String::new()),
    });
    match load_impl(&inner, None) {
        Ok(payload) => println!(
            "ok week={} semester={} bytes={}",
            payload.week,
            payload.semester,
            payload.raw_json.len()
        ),
        Err(err) => {
            eprintln!("error: {err}");
            std::process::exit(1);
        }
    }
}

fn main() {
    if std::env::args()
        .skip(1)
        .any(|arg| arg == "--headless" || arg == "--qr")
    {
        headless();
        return;
    }
    tauri::Builder::default()
        .on_page_load(|_webview, payload| {
            eprintln!("[page] {} {:?}", payload.url(), payload.event());
        })
        .setup(|app| {
            let dir = app.path().app_config_dir().map_err(|e| e.to_string())?;
            fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
            let config_path = dir.join("config.json");
            let cfg: Config = fs::read_to_string(&config_path)
                .ok()
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default();

            let jar = reqwest::cookie::Jar::default();
            let client = reqwest::blocking::Client::builder()
                .cookie_provider(Arc::new(jar))
                .timeout(Duration::from_secs(25))
                .build()
                .map_err(|e| e.to_string())?;

            app.manage(AppState {
                inner: Arc::new(Inner {
                    client,
                    config: Mutex::new(cfg),
                    config_path,
                    session_ready: Mutex::new(false),
                    page_html: Mutex::new(String::new()),
                }),
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_state,
            load_timetable,
            save_settings,
            import_from_repo,
            token_qr,
            log_from_js
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}