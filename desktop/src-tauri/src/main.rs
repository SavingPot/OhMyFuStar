use std::collections::{BTreeSet, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use chrono::{Datelike, Days, Local, NaiveDate, NaiveDateTime, NaiveTime};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Emitter, Manager, WindowEvent};
use tauri_plugin_notification::NotificationExt;

const ENDPOINT: &str = "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html";
const PAGE_URL: &str =
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html";
const UA: &str =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36";

/// Expiry errors are retried once with a fresh session before being surfaced,
/// so a stale cookie or flaky redirect does not look like a dead token.
const TOKEN_EXPIRED: &str = "token 已失效，请在设置里更新换票 URL";
const SESSION_EXPIRED: &str = "会话再次失效";

fn is_expired(msg: &str) -> bool {
    msg == TOKEN_EXPIRED || msg == SESSION_EXPIRED
}

const PERIOD_START: [&str; 12] = [
    "08:20", "09:15", "10:20", "11:15", "14:00", "14:55",
    "15:50", "16:45", "18:30", "19:25", "20:20", "21:15",
];

/// Where to look for work/oauth37.txt and captured traffic.
/// Override with OHMYFUSTAR_DIR when the project lives elsewhere.
fn repo_dir() -> PathBuf {
    std::env::var("OHMYFUSTAR_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("/mnt/projects/Tools/Mix/Campus/OhMyFuStar"))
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
    reminder_enabled: bool,
    reminder_first: i64,
    reminder_second: i64,
    reminder_fired: Vec<String>,
    autostart: bool,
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
            reminder_enabled: true,
            reminder_first: 45,
            reminder_second: 23,
            reminder_fired: Vec::new(),
            autostart: true,
        }
    }
}

struct Inner {
    client: reqwest::blocking::Client,
    config: Mutex<Config>,
    config_path: PathBuf,
    session_ready: Mutex<bool>,
    page_html: Mutex<String>,
    tray_available: Mutex<bool>,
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
    reminder_enabled: bool,
    reminder_first: i64,
    reminder_second: i64,
    autostart: bool,
    tray_available: bool,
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

struct Occurrence {
    name: String,
    room: String,
    start: NaiveDateTime,
    key: String,
}

fn parse_weeks(zcd: &str) -> BTreeSet<i64> {
    let cleaned = zcd
        .replace('周', "")
        .replace('第', "")
        .replace(['(', ')', '（', '）'], "");
    let mut out = BTreeSet::new();
    for raw in cleaned.split([',', '，', '、']) {
        let mut token = raw.trim();
        if token.is_empty() {
            continue;
        }
        let mut parity: Option<bool> = None;
        if let Some(rest) = token.strip_suffix('单') {
            parity = Some(true);
            token = rest.trim();
        } else if let Some(rest) = token.strip_suffix('双') {
            parity = Some(false);
            token = rest.trim();
        }
        if let Some((a, b)) = token.split_once('-') {
            if let (Ok(a), Ok(b)) = (a.trim().parse::<i64>(), b.trim().parse::<i64>()) {
                for week in a..=b {
                    if parity == Some(true) && week % 2 == 0 {
                        continue;
                    }
                    if parity == Some(false) && week % 2 == 1 {
                        continue;
                    }
                    out.insert(week);
                }
            }
        } else if let Ok(week) = token.parse::<i64>() {
            out.insert(week);
        }
    }
    out
}

fn parse_start_period(jcs: &str) -> Option<i64> {
    let prefix: String = jcs
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '-')
        .collect();
    match prefix.split_once('-') {
        Some((a, _)) => a.parse().ok(),
        None => prefix.parse().ok(),
    }
}

fn json_i64(value: &Value) -> Option<i64> {
    value
        .as_i64()
        .or_else(|| value.as_str().and_then(|text| text.trim().parse().ok()))
}

fn build_occurrences(cfg: &Config, today: NaiveDate) -> Vec<Occurrence> {
    let Ok(json) = serde_json::from_str::<Value>(&cfg.cache_json) else {
        return Vec::new();
    };
    let Ok(week1) = NaiveDate::parse_from_str(&cfg.cache_week1, "%Y-%m-%d") else {
        return Vec::new();
    };
    let Some(list) = json.get("kbList").and_then(|v| v.as_array()) else {
        return Vec::new();
    };

    let mut result = Vec::new();
    for offset in 0..7i64 {
        let date = today + chrono::Duration::days(offset);
        let week = date.signed_duration_since(week1).num_days() / 7 + 1;
        if !(1..=30).contains(&week) {
            continue;
        }
        let weekday = date.weekday().number_from_monday() as i64;
        for course in list {
            if course.get("xqj").and_then(json_i64) != Some(weekday) {
                continue;
            }
            let zcd = course.get("zcd").and_then(|v| v.as_str()).unwrap_or("");
            if !parse_weeks(zcd).contains(&week) {
                continue;
            }
            let jcs = course.get("jcs").and_then(|v| v.as_str()).unwrap_or("");
            let Some(start_period) = parse_start_period(jcs) else {
                continue;
            };
            let Some(hhmm) = PERIOD_START.get((start_period - 1) as usize) else {
                continue;
            };
            let Ok(time) =
                NaiveTime::parse_from_str(&format!("{}:00", hhmm), "%H:%M:%S")
            else {
                continue;
            };
            let name = course
                .get("kcmc")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let room = course
                .get("cdmc")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            result.push(Occurrence {
                key: format!("{}|{}|{}", date, name, start_period),
                start: NaiveDateTime::new(date, time),
                name,
                room,
            });
        }
    }
    result
}

fn reminder_body(occurrence: &Occurrence) -> String {
    if occurrence.room.is_empty() {
        occurrence.name.clone()
    } else {
        format!("{} · {}", occurrence.name, occurrence.room)
    }
}

fn send_notification(app: &tauri::AppHandle, title: &str, body: &str) {
    match app.notification().builder().title(title).body(body).show() {
        Ok(()) => eprintln!("[notify] {title} · {body}"),
        Err(err) => eprintln!("[notify] failed: {err}"),
    }
}

fn check_reminders(app: &tauri::AppHandle) {
    let state = app.state::<AppState>();
    let cfg = state.inner.config.lock().unwrap().clone();
    if !cfg.reminder_enabled {
        return;
    }

    let today = Local::now().date_naive();
    let now = Local::now().naive_local();

    let mut slots = vec![cfg.reminder_first, cfg.reminder_second];
    slots.retain(|value| (1..=180).contains(value));
    slots.sort_unstable_by(|a, b| b.cmp(a));
    slots.dedup();
    if slots.is_empty() {
        return;
    }

    let today_text = today.to_string();
    let mut fired: HashSet<String> = cfg.reminder_fired.iter().cloned().collect();
    fired.retain(|key| key.get(0..10).map_or(false, |date| date >= today_text.as_str()));

    let occurrences = build_occurrences(&cfg, today);
    let future: Vec<&Occurrence> = occurrences.iter().filter(|o| o.start > now).collect();

    for occurrence in &future {
        let remaining = (occurrence.start - now).num_minutes();
        if remaining <= 0 {
            continue;
        }
        let missed: Vec<i64> = slots
            .iter()
            .copied()
            .filter(|slot| remaining <= *slot)
            .collect();
        if missed.is_empty() {
            continue;
        }
        let catch_key = format!("{}|catchup", occurrence.key);
        if fired.contains(&catch_key) {
            continue;
        }
        send_notification(
            app,
            &format!("还有 {} 分钟上课", remaining),
            &reminder_body(occurrence),
        );
        fired.insert(catch_key);
        for slot in missed {
            fired.insert(format!("{}|{}", occurrence.key, slot));
        }
    }

    for occurrence in &future {
        for slot in &slots {
            let trigger = occurrence.start - chrono::Duration::minutes(*slot);
            if now < trigger || now >= occurrence.start {
                continue;
            }
            let key = format!("{}|{}", occurrence.key, slot);
            if fired.contains(&key) {
                continue;
            }
            send_notification(
                app,
                &format!("{} 分钟后上课", slot),
                &reminder_body(occurrence),
            );
            fired.insert(key);
        }
    }

    let inner = &state.inner;
    let mut cfg = inner.config.lock().unwrap();
    let mut fired_vec: Vec<String> = fired.into_iter().collect();
    fired_vec.sort();
    if cfg.reminder_fired != fired_vec {
        cfg.reminder_fired = fired_vec;
        let _ = save_config(inner, &cfg);
    }
}

fn start_reminder_loop(app: tauri::AppHandle) {
    std::thread::spawn(move || {
        eprintln!("[reminder] loop started");
        loop {
            check_reminders(&app);
            std::thread::sleep(Duration::from_secs(30));
        }
    });
}

fn autostart_path() -> Option<PathBuf> {
    std::env::var_os("HOME")
        .map(|home| PathBuf::from(home).join(".config/autostart/ohmyfustar.desktop"))
}

fn set_autostart(enabled: bool) -> Result<(), String> {
    let path = autostart_path().ok_or("无法确定 HOME")?;
    if enabled {
        let exe = std::env::current_exe().map_err(|e| e.to_string())?;
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let content = format!(
            "[Desktop Entry]\nType=Application\nName=OhMyFuStar\nComment=课前提醒\nExec={} --hidden\nTerminal=false\nX-GNOME-Autostart-enabled=true\n",
            exe.display()
        );
        fs::write(&path, content).map_err(|e| e.to_string())
    } else {
        if path.exists() {
            fs::remove_file(&path).map_err(|e| e.to_string())?;
        }
        Ok(())
    }
}

fn show_main(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn setup_tray(app: &tauri::AppHandle) -> Result<(), String> {
    let show = MenuItem::with_id(app, "show", "显示窗口", true, None::<&str>)
        .map_err(|e| e.to_string())?;
    let today = MenuItem::with_id(app, "today", "今日课程", true, None::<&str>)
        .map_err(|e| e.to_string())?;
    let quit = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)
        .map_err(|e| e.to_string())?;
    let menu = Menu::with_items(app, &[&show, &today, &quit]).map_err(|e| e.to_string())?;
    let icon = app
        .default_window_icon()
        .cloned()
        .ok_or("缺少窗口图标")?;

    TrayIconBuilder::new()
        .icon(icon)
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "show" => show_main(app),
            "today" => {
                show_main(app);
                let _ = app.emit("open-tab", "today");
            }
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main(tray.app_handle());
            }
        })
        .build(app)
        .map_err(|e| e.to_string())?;
    Ok(())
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
        return Err(TOKEN_EXPIRED.to_string());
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
                QueryError::Expired => SESSION_EXPIRED.to_string(),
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
        let (_, json) = match query_with_retry(inner, oauth_url, &candidate, 1) {
            Ok(result) => result,
            Err(msg) if is_expired(&msg) => return Err(msg),
            Err(_) => continue,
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

fn parse_period_range(jcs: &str) -> Option<(i64, i64)> {
    let digits: String = jcs
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '-')
        .collect();
    match digits.split_once('-') {
        Some((a, b)) => Some((a.parse().ok()?, b.parse().ok()?)),
        None => {
            let value = digits.parse().ok()?;
            Some((value, value))
        }
    }
}

fn regular_profile(course: &Value) -> Option<(String, i64, i64, i64, String)> {
    let id = course.get("jxb_id").and_then(|v| v.as_str())?.to_string();
    let zcd = course.get("zcd").and_then(|v| v.as_str()).unwrap_or("").trim();
    if id.is_empty() || zcd.starts_with('第') {
        return None;
    }
    let (start, end) = parse_period_range(
        course.get("jcs").and_then(|v| v.as_str()).unwrap_or(""),
    )?;
    let weekday = course.get("xqj").and_then(json_i64)?;
    let room = course
        .get("cdmc")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    Some((id, weekday, start, end, room))
}

fn adjustment_state(
    course: &Value,
    periods: (i64, i64),
    regular: &(i64, i64, i64, String),
) -> (bool, String) {
    let (weekday, rs, re, room) = regular;
    let (start, end) = periods;
    let time_changed = course.get("xqj").and_then(json_i64) != Some(*weekday)
        || start != *rs
        || end != *re;
    let this_room = course
        .get("cdmc")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    let room_changed = !this_room.is_empty() && !room.is_empty() && this_room != room;
    let note = if time_changed && room_changed {
        "时间、教室调整"
    } else if time_changed {
        "时间调整"
    } else if room_changed {
        "教室调整"
    } else {
        ""
    };
    (time_changed || room_changed, note.to_string())
}

fn annotate_adjustments(
    inner: &Inner,
    oauth_url: &str,
    semester: &(String, String),
    week: u32,
    raw: &str,
) -> String {
    let Ok(mut root) = serde_json::from_str::<Value>(raw) else {
        return raw.to_string();
    };
    let Some(list) = root.get("kbList").and_then(|v| v.as_array()).cloned() else {
        return raw.to_string();
    };

    let mut profiles: HashMap<String, (i64, i64, i64, String)> = HashMap::new();
    for course in &list {
        if let Some((id, weekday, start, end, room)) = regular_profile(course) {
            profiles.entry(id).or_insert((weekday, start, end, room));
        }
    }

    let mut unknown: HashSet<String> = HashSet::new();
    for course in &list {
        let id = course.get("jxb_id").and_then(|v| v.as_str()).unwrap_or("");
        let zcd = course.get("zcd").and_then(|v| v.as_str()).unwrap_or("").trim();
        if zcd.starts_with('第') && !id.is_empty() && !profiles.contains_key(id) {
            unknown.insert(id.to_string());
        }
    }

    if !unknown.is_empty() {
        for reference in [2u32, 8, 12, 16] {
            if reference == week {
                continue;
            }
            if unknown.iter().all(|id| profiles.contains_key(id)) {
                break;
            }
            if let Ok((_, value)) = query_with_retry(inner, oauth_url, semester, reference) {
                if let Some(array) = value.get("kbList").and_then(|v| v.as_array()) {
                    for course in array {
                        if let Some((id, weekday, start, end, room)) = regular_profile(course) {
                            profiles.entry(id).or_insert((weekday, start, end, room));
                        }
                    }
                }
            }
        }
    }

    if let Some(array) = root.get_mut("kbList").and_then(|v| v.as_array_mut()) {
        for course in array {
            let zcd = course
                .get("zcd")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let mut adjusted = false;
            let mut note = String::new();
            if zcd.starts_with('第') {
                let id = course.get("jxb_id").and_then(|v| v.as_str()).unwrap_or("");
                let periods = parse_period_range(
                    course.get("jcs").and_then(|v| v.as_str()).unwrap_or(""),
                );
                if let (Some(periods), Some(regular)) = (periods, profiles.get(id)) {
                    (adjusted, note) = adjustment_state(course, periods, regular);
                }
            }
            course["adjusted"] = serde_json::json!(adjusted);
            course["adjustNote"] = serde_json::json!(note);
        }
    }

    root.to_string()
}

fn load_impl(inner: &Arc<Inner>, forced_week: Option<u32>) -> Result<LoadPayload, String> {
    match load_once(inner, forced_week) {
        Err(msg) if is_expired(&msg) => {
            // The token may just have failed transiently (stale cookie, flaky
            // redirect). Rebuild the session and try once more before telling
            // the user to re-import the token.
            eprintln!("token unusable ({msg}), retrying from scratch");
            *inner.session_ready.lock().unwrap() = false;
            *inner.page_html.lock().unwrap() = String::new();
            load_once(inner, forced_week)
        }
        other => other,
    }
}

fn load_once(inner: &Arc<Inner>, forced_week: Option<u32>) -> Result<LoadPayload, String> {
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
    let annotated = annotate_adjustments(inner, &cfg.oauth_url, &semester, week, &raw);
    let xs = json.get("xsxx").cloned().unwrap_or(Value::Null);
    let year = xs.get("XNMC").and_then(|v| v.as_str()).unwrap_or("");
    let term = xs.get("XQMMC").and_then(|v| v.as_str()).unwrap_or("");
    let detected = format!("{} 第{}学期", year, term);

    cfg.cache_sem_xnm = semester.0.clone();
    cfg.cache_sem_xqm = semester.1.clone();
    cfg.cache_week1 = week1.to_string();
    cfg.cache_json = annotated.clone();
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
        raw_json: annotated,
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
        reminder_enabled: cfg.reminder_enabled,
        reminder_first: cfg.reminder_first,
        reminder_second: cfg.reminder_second,
        autostart: cfg.autostart,
        tray_available: *state.inner.tray_available.lock().unwrap(),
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
fn save_reminder_settings(
    state: tauri::State<AppState>,
    enabled: bool,
    first: i64,
    second: i64,
    autostart: bool,
) -> Result<(), String> {
    let inner = &state.inner;
    {
        let mut cfg = inner.config.lock().unwrap();
        cfg.reminder_enabled = enabled;
        cfg.reminder_first = first.clamp(1, 180);
        cfg.reminder_second = second.clamp(1, 180);
        cfg.autostart = autostart;
        save_config(inner, &cfg)?;
    }
    set_autostart(autostart)?;
    Ok(())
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
        tray_available: Mutex::new(false),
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
        .plugin(tauri_plugin_notification::init())
        .on_page_load(|_webview, payload| {
            eprintln!("[page] {} {:?}", payload.url(), payload.event());
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let state = window.app_handle().state::<AppState>();
                let tray_available = *state.inner.tray_available.lock().unwrap();
                if tray_available {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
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
                    tray_available: Mutex::new(false),
                }),
            });

            let tray_ok = match setup_tray(app.handle()) {
                Ok(()) => true,
                Err(err) => {
                    eprintln!("[tray] {err}");
                    false
                }
            };
            {
                let state = app.state::<AppState>();
                *state.inner.tray_available.lock().unwrap() = tray_ok;
                let autostart = state.inner.config.lock().unwrap().autostart;
                if let Err(err) = set_autostart(autostart) {
                    eprintln!("[autostart] {err}");
                }
            }
            // Boot-time launch (`--hidden`) folds straight into the tray; if the
            // tray could not be created, show the window so the app is reachable.
            let start_hidden = std::env::args().skip(1).any(|arg| arg == "--hidden");
            if start_hidden && tray_ok {
                eprintln!("[startup] launched hidden to tray");
            } else {
                show_main(app.handle());
            }
            start_reminder_loop(app.handle().clone());
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_state,
            load_timetable,
            save_settings,
            save_reminder_settings,
            import_from_repo,
            token_qr,
            log_from_js
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn regular() -> (i64, i64, i64, String) {
        (3, 1, 2, "散打馆".to_string())
    }

    #[test]
    fn detects_moved_slot_from_string_weekday() {
        let course = json!({"xqj": "7", "jcs": "7-8节", "cdmc": "散打馆"});
        let periods = parse_period_range("7-8节").unwrap();
        let (adjusted, note) = adjustment_state(&course, periods, &regular());
        assert!(adjusted);
        assert_eq!(note, "时间调整");
    }

    #[test]
    fn detects_changed_room() {
        let course = json!({"xqj": "3", "jcs": "1-2节", "cdmc": "户外"});
        let periods = parse_period_range("1-2节").unwrap();
        let (adjusted, note) = adjustment_state(&course, periods, &regular());
        assert!(adjusted);
        assert_eq!(note, "教室调整");
    }

    #[test]
    fn ignores_unchanged_slot_and_room() {
        let course = json!({"xqj": "3", "jcs": "1-2节", "cdmc": "散打馆"});
        let periods = parse_period_range("1-2节").unwrap();
        let (adjusted, note) = adjustment_state(&course, periods, &regular());
        assert!(!adjusted);
        assert_eq!(note, "");
    }
}
