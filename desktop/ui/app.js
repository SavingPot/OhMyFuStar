const invoke = window.__TAURI__?.core?.invoke;

if (typeof invoke !== "function") {
  document.body.innerHTML =
    '<pre style="padding:20px;color:#b00020">Tauri API 不可用：window.__TAURI__ 未注入</pre>';
  throw new Error("Tauri API unavailable");
}

window.addEventListener("error", (event) => {
  try {
    invoke("log_from_js", { msg: `error: ${event.message} @${event.filename}:${event.lineno}` });
  } catch (_) {}
});

try {
  invoke("log_from_js", { msg: "boot: tauri api present" });
} catch (_) {}

const CELL = 68;
const GAP = 5;
const WEEKDAYS = ["", "周一", "周二", "周三", "周四", "周五", "周六", "周日"];
const COLORS = ["#d7e3ff", "#ffdbcb", "#d9e7cb", "#f6d9ee", "#ffefc2", "#cee9e4"];
const COLORS_DARK = ["#2e3b57", "#4a332a", "#33422c", "#46303f", "#4a4125", "#243f3b"];
const darkMedia = window.matchMedia("(prefers-color-scheme: dark)");
const PERIOD_TIMES = [
  ["08:20", "09:05"],
  ["09:15", "10:00"],
  ["10:20", "11:05"],
  ["11:15", "12:00"],
  ["14:00", "14:45"],
  ["14:55", "15:40"],
  ["15:50", "16:35"],
  ["16:45", "17:30"],
  ["18:30", "19:15"],
  ["19:25", "20:10"],
  ["20:20", "21:05"],
  ["21:15", "22:00"],
];

const state = {
  data: null,
  week: 1,
  currentWeek: 1,
  selectedDay: weekdayToday(),
  tab: "week",
  settings: null,
};
const $ = (id) => document.getElementById(id);

function parseWeeks(zcd) {
  const out = new Set();
  const cleaned = String(zcd || "")
    .replace(/周/g, "")
    .replace(/第/g, "")
    .replace(/[()（）]/g, "");
  for (const raw of cleaned.split(/[,，、]/)) {
    const token = raw.trim();
    if (!token) continue;
    let m = token.match(/^(\d+)-(\d+)([单双])?$/);
    if (m) {
      const a = +m[1];
      const b = +m[2];
      const parity = m[3];
      for (let w = a; w <= b; w++) {
        if (parity === "单" && w % 2 === 0) continue;
        if (parity === "双" && w % 2 === 1) continue;
        out.add(w);
      }
      continue;
    }
    m = token.match(/^(\d+)([单双])?$/);
    if (m) out.add(+m[1]);
  }
  return [...out].sort((a, b) => a - b);
}

function parseData(raw) {
  const d = JSON.parse(raw);
  const xs = d.xsxx || {};
  const dates = (d.rqazcList || []).map((x) => x.rq);
  const courses = (d.kbList || [])
    .map((c) => {
      const text = c.jcs || "";
      const m = text.match(/(\d+)\s*-\s*(\d+)/);
      const start = m ? +m[1] : parseInt(text, 10);
      const end = m ? +m[2] : start;
      if (!start) return null;
      return {
        name: c.kcmc || "",
        weekday: +c.xqj,
        start,
        end,
        weeks: parseWeeks(c.zcd),
        room: c.cdmc || "",
        teacher: c.xm || "",
        adjusted: c.adjusted === true || c.adjusted === "true",
        adjustNote: c.adjustNote || "",
      };
    })
    .filter(Boolean);
  return { year: xs.XNMC || "", term: xs.XQMMC || "", dates, courses };
}

function roomChanged(course) {
  return Boolean(course.adjustNote && course.adjustNote.includes("教室"));
}

function hashColor(name) {
  const palette = darkMedia.matches ? COLORS_DARK : COLORS;
  let h = 0;
  for (const ch of String(name)) h = (h * 31 + ch.codePointAt(0)) | 0;
  return palette[Math.abs(h) % palette.length];
}

// Repaint when the system switches between light and dark.
darkMedia.addEventListener("change", () => {
  if (state.data) render();
});

function isoToday() {
  const d = new Date();
  const p = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function weekdayToday() {
  const d = new Date().getDay();
  return d === 0 ? 7 : d;
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

function render() {
  const d = state.data;
  $("weekNav").classList.toggle("hidden", state.tab !== "week");
  $("jumpBar").classList.toggle("hidden", !d);
  $("weekView").classList.toggle("hidden", state.tab !== "week" || !d);
  $("todayView").classList.toggle("hidden", state.tab !== "today" || !d);
  $("empty").classList.toggle("hidden", !!d);
  if (!d) {
    $("title").textContent = "课表";
    $("semester").textContent = "";
    return;
  }

  $("title").textContent = `第 ${state.week} 周`;
  $("semester").textContent = `${d.year} 第${d.term}学期`;

  const isCurrent = state.week === state.currentWeek;
  const cur = $("current");
  cur.textContent = isCurrent ? `第 ${state.week} 周` : `第 ${state.week} 周 · 回到本周`;
  cur.classList.toggle("plain", isCurrent);

  renderJump();
  renderWeek(d);
  renderToday(d);
}

function maxWeek() {
  let max = Math.max(20, state.currentWeek, state.week);
  for (const c of state.data?.courses || []) {
    for (const w of c.weeks) {
      if (w > max) max = w;
    }
  }
  return max;
}

function renderJump() {
  const sel = $("weekSelect");
  const max = maxWeek();
  if (sel.options.length !== max) {
    sel.innerHTML = Array.from(
      { length: max },
      (_, i) => `<option value="${i + 1}">${i + 1}</option>`,
    ).join("");
  }
  sel.value = String(state.week);
}

function stepDay(delta) {
  const next = state.selectedDay + delta;
  if (next < 1) {
    state.selectedDay = 7;
    if (state.week > 1) load(state.week - 1);
    else render();
  } else if (next > 7) {
    state.selectedDay = 1;
    if (state.week < maxWeek()) load(state.week + 1);
    else render();
  } else {
    state.selectedDay = next;
    render();
  }
}

async function jumpToToday() {
  state.selectedDay = weekdayToday();
  await load(null);
  setTab("today");
}

function isoFromDate(d) {
  const p = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function parseIso(iso) {
  const [y, m, d] = String(iso).split("-").map(Number);
  return new Date(y, m - 1, d);
}

/** Monday of week 1, derived from the loaded week's dates. */
function firstMonday() {
  const dates = state.data?.dates || [];
  if (!dates.length) return null;
  const monday = parseIso(dates[0]);
  monday.setDate(monday.getDate() - (state.week - 1) * 7);
  return monday;
}

function selectedDateIso() {
  return (state.data?.dates || [])[state.selectedDay - 1] || isoToday();
}

function openDatePicker() {
  const monday = firstMonday();
  if (!monday) return;
  const input = $("jumpDate");
  input.value = selectedDateIso();
  input.min = isoFromDate(monday);
  const end = new Date(monday);
  end.setDate(end.getDate() + 30 * 7 - 1);
  input.max = isoFromDate(end);
  $("dateDialog").showModal();
}

function jumpToDate(iso) {
  const monday = firstMonday();
  if (!monday || !iso) return false;
  const target = parseIso(iso);
  const days = Math.round((target - monday) / 86400000);
  const week = Math.floor(days / 7) + 1;
  const day = target.getDay() === 0 ? 7 : target.getDay();
  if (week < 1 || week > 30) {
    showError("日期不在本学期课表范围内");
    return false;
  }
  hideError();
  if (week !== state.week) {
    load(week).then(() => {
      if (state.week === week) {
        state.selectedDay = day;
        setTab("today");
      }
    });
  } else {
    state.selectedDay = day;
    setTab("today");
  }
  return true;
}

function renderWeek(d) {
  const view = $("weekView");
  const today = isoToday();
  view.innerHTML = "";

  const head = document.createElement("div");
  head.className = "week-head";
  head.appendChild(document.createElement("div"));
  d.dates.forEach((date, i) => {
    const div = document.createElement("div");
    div.className = "day-head" + (date === today ? " today" : "");
    div.title = "查看当天";
    div.innerHTML = `<div>${WEEKDAYS[i + 1]}</div><div class="date">${date.slice(5)}</div>`;
    div.addEventListener("click", () => {
      state.selectedDay = i + 1;
      setTab("today");
    });
    head.appendChild(div);
  });
  view.appendChild(head);

  const body = document.createElement("div");
  body.className = "week-body";

  const timeCol = document.createElement("div");
  timeCol.className = "time-col";
  PERIOD_TIMES.forEach(([start, end], idx) => {
    const row = document.createElement("div");
    row.className = "time-row";
    row.innerHTML = `<span class="num">${idx + 1}</span><span class="start">${start}</span><span class="end">${end}</span>`;
    timeCol.appendChild(row);
  });
  body.appendChild(timeCol);

  const days = document.createElement("div");
  days.className = "days";
  for (let day = 1; day <= 7; day++) {
    const col = document.createElement("div");
    col.className = "day-col" + (d.dates[day - 1] === today ? " today" : "");
    d.courses
      .filter((c) => c.weekday === day && c.weeks.includes(state.week))
      .forEach((c) => {
        const span = c.end - c.start + 1;
        const block = document.createElement("div");
        block.className = "course" + (c.adjusted ? " adjusted" : "");
        block.style.top = `${(c.start - 1) * (CELL + GAP)}px`;
        block.style.height = `${span * CELL + (span - 1) * GAP}px`;
        block.style.background = hashColor(c.name);
        const roomClass = roomChanged(c) ? " adjust-room" : "";
        block.innerHTML = `<div class="name">${escapeHtml(c.name)}</div><div class="room${roomClass}">${escapeHtml(c.room)}</div>${c.adjusted ? '<span class="adjust-badge">调课</span>' : ""}`;
        block.title = `${c.name}\n${c.room}${c.teacher ? " · " + c.teacher : ""}${c.adjusted ? "\n调课 · " + c.adjustNote : ""}`;
        col.appendChild(block);
      });
    days.appendChild(col);
  }
  body.appendChild(days);
  view.appendChild(body);
}

function renderToday(d) {
  const view = $("todayView");
  const wd = state.selectedDay;
  const date = d.dates[wd - 1] || "";
  const list = d.courses
    .filter((c) => c.weekday === wd && c.weeks.includes(state.week))
    .sort((a, b) => a.start - b.start);
  view.innerHTML = `
    <div class="day-nav">
      <button class="text-btn" id="dayPrev">‹ 前一天</button>
      <div class="today-meta">${date ? date + " · " : ""}${WEEKDAYS[wd]} · 第 ${state.week} 周</div>
      <button class="text-btn" id="dayNext">后一天 ›</button>
    </div>`;
  if (!list.length) {
    view.innerHTML += `<div class="empty">这一天没有课</div>`;
  } else {
    list.forEach((c) => {
      const start = (PERIOD_TIMES[c.start - 1] || ["", ""])[0];
      const end = (PERIOD_TIMES[c.end - 1] || ["", ""])[1];
      const card = document.createElement("div");
      card.className = "card";
      card.innerHTML = `
        <h3>${escapeHtml(c.name)}</h3>
        <p>${start}–${end} · ${c.start}-${c.end} 节</p>
        ${c.adjusted ? `<p class="adjust">调课 · ${escapeHtml(c.adjustNote)}</p>` : ""}
        <p>${c.room ? `<span class="${roomChanged(c) ? "adjust-room" : ""}">${escapeHtml(c.room)}</span>` : ""}${c.room && c.teacher ? " · " : ""}${c.teacher ? escapeHtml(c.teacher) : ""}</p>
        <p class="dim">周次: ${c.weeks.join(",")}</p>`;
      view.appendChild(card);
    });
  }
  $("dayPrev").addEventListener("click", () => stepDay(-1));
  $("dayNext").addEventListener("click", () => stepDay(1));
}

function setLoading(on) {
  $("loading").classList.toggle("hidden", !on);
}

function showError(msg) {
  $("error").classList.remove("hidden");
  $("errorText").textContent = msg;
}

function hideError() {
  $("error").classList.add("hidden");
}

async function load(week) {
  setLoading(true);
  hideError();
  try {
    const res = await invoke("load_timetable", { week: week ?? null });
    state.data = parseData(res.raw_json);
    state.week = res.week;
    if (week == null) state.currentWeek = res.week;
    render();
  } catch (err) {
    showError(String(err));
  } finally {
    setLoading(false);
  }
}

function setTab(tab) {
  state.tab = tab;
  $("tabWeek").classList.toggle("active", tab === "week");
  $("tabToday").classList.toggle("active", tab === "today");
  render();
}

async function openSettings() {
  const st = await invoke("get_state");
  state.settings = st;
  $("oauthState").textContent = st.oauth_set ? "token: 已导入" : "token: 未导入";
  $("xnm").value = st.xnm || "";
  $("xqm").value = st.xqm || "";
  $("reminderEnabled").checked = st.reminder_enabled;
  $("reminderFirst").value = st.reminder_first;
  $("reminderSecond").value = st.reminder_second;
  $("autostart").checked = st.autostart;
  $("reminderHint").textContent = st.tray_available
    ? "关闭窗口会隐藏到托盘；退出托盘后不再提醒。"
    : "当前环境没有托盘，关闭窗口会直接退出。";
  $("oauthUrl").value = "";
  $("qrPanel").classList.add("hidden");
  $("qrSvg").innerHTML = "";
  $("tokenUrl").value = "";
  $("showQr").textContent = "显示二维码";
  $("settingsDialog").showModal();
}

async function boot() {
  const st = await invoke("get_state");
  state.settings = st;
  if (st.cache_json) {
    try {
      state.data = parseData(st.cache_json);
      state.week = st.cache_week || 1;
      state.currentWeek = st.cache_week || 1;
      render();
    } catch (_) {}
  }
  if (!st.oauth_set) {
    try {
      await invoke("import_from_repo");
      $("oauthState").textContent = "token: 已导入";
      await load(null);
      return;
    } catch (err) {
      showError("还没有 token：" + String(err));
      openSettings();
      return;
    }
  }
  await load(null);
}

$("refresh").addEventListener("click", () => load(null));
$("prev").addEventListener("click", () => load(Math.max(1, state.week - 1)));
$("next").addEventListener("click", () => load(Math.min(30, state.week + 1)));
$("current").addEventListener("click", () => {
  if (state.week !== state.currentWeek) load(null);
});
$("tabWeek").addEventListener("click", () => setTab("week"));
$("tabToday").addEventListener("click", () => {
  state.selectedDay = weekdayToday();
  setTab("today");
});
$("weekSelect").addEventListener("change", (event) => {
  const week = parseInt(event.target.value, 10);
  if (week) load(week);
});
$("pickDate").addEventListener("click", openDatePicker);
$("jumpToday").addEventListener("click", jumpToToday);
$("closeDate").addEventListener("click", () => $("dateDialog").close());
$("goDate").addEventListener("click", () => {
  if (jumpToDate($("jumpDate").value)) $("dateDialog").close();
});
$("jumpDate").addEventListener("keydown", (event) => {
  if (event.key === "Enter" && jumpToDate($("jumpDate").value)) {
    $("dateDialog").close();
  }
});
$("settings").addEventListener("click", openSettings);
$("errorAction").addEventListener("click", openSettings);
$("closeSettings").addEventListener("click", () => $("settingsDialog").close());
$("saveSettings").addEventListener("click", async () => {
  try {
    await invoke("save_settings", {
      oauthUrl: $("oauthUrl").value.trim(),
      xnm: $("xnm").value.trim(),
      xqm: $("xqm").value.trim(),
    });
    await invoke("save_reminder_settings", {
      enabled: $("reminderEnabled").checked,
      first: parseInt($("reminderFirst").value || "45", 10),
      second: parseInt($("reminderSecond").value || "23", 10),
      autostart: $("autostart").checked,
    });
    $("settingsDialog").close();
    $("oauthState").textContent = "token: 已导入";
    await load(null);
  } catch (err) {
    showError(String(err));
  }
});
$("importRepo").addEventListener("click", async () => {
  try {
    const url = await invoke("import_from_repo");
    $("oauthUrl").value = url;
    $("oauthState").textContent = "token: 已导入";
  } catch (err) {
    showError(String(err));
  }
});

document.addEventListener("keydown", (event) => {
  const dialogOpen = $("settingsDialog").open || $("dateDialog").open;
  const tag = (event.target?.tagName || "").toLowerCase();
  const typing = ["input", "textarea", "select"].includes(tag);
  if (dialogOpen || typing || event.ctrlKey || event.metaKey || event.altKey) return;

  if (event.key === "ArrowLeft" || event.key === "h" || event.key === "H") {
    event.preventDefault();
    if (state.data) load(Math.max(1, state.week - 1));
  } else if (event.key === "ArrowRight" || event.key === "l" || event.key === "L") {
    event.preventDefault();
    if (state.data) load(Math.min(30, state.week + 1));
  } else if (event.key === "Tab") {
    event.preventDefault();
    setTab(state.tab === "week" ? "today" : "week");
  } else if (event.key === "t" || event.key === "T") {
    event.preventDefault();
    jumpToToday();
  }
});

$("showQr").addEventListener("click", async () => {
  const panel = $("qrPanel");
  if (!panel.classList.contains("hidden")) {
    panel.classList.add("hidden");
    $("showQr").textContent = "显示二维码";
    return;
  }
  try {
    const token = await invoke("token_qr");
    $("qrSvg").innerHTML = token.svg;
    $("tokenUrl").value = token.url;
    panel.classList.remove("hidden");
    $("showQr").textContent = "隐藏二维码";
  } catch (err) {
    showError(String(err));
  }
});

boot().catch((err) => showError(String(err)));

if (window.__TAURI__?.event?.listen) {
  window.__TAURI__.event.listen("open-tab", (event) => {
    if (event.payload === "today") {
      state.selectedDay = weekdayToday();
      if (state.week !== state.currentWeek) load(null);
      else setTab("today");
    }
  });
}