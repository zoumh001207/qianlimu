const $ = (id) => document.getElementById(id);
const state = { page: 0, size: 20, query: "", status: "", email: "", selected: null };
// 会话改变后作废旧请求，避免上一位管理员的数据回填到新页面。
let identityRevision = 0;
const obsolete = Symbol("旧的管理会话");
const labels = {
  admin_disabled: "管理员停用了账号",
  admin_active: "管理员启用了账号",
  admin_revoke_sessions: "管理员结束了全部会话",
  admin_rename: "管理员修改了昵称",
  avatar: "更换头像",
  change_password: "更新账号密码",
};

const esc = (value) => String(value ?? "").replace(/[&<>"']/g, (ch) => (
  { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[ch]
));
const fmt = (value) => value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";

function showBanner(text, ok) {
  const banner = $("msg");
  banner.hidden = !text;
  banner.textContent = text || "";
  banner.classList.toggle("ok", Boolean(ok));
}

async function api(path, body) {
  const revision = identityRevision;
  const controller = new AbortController();
  const options = { credentials: "same-origin", redirect: "error", cache: "no-store", headers: {}, signal: controller.signal };
  if (body !== undefined) {
    options.method = "POST";
    options.headers["Content-Type"] = "application/json";
    options.headers["X-Qlm-Request"] = "1";
    options.body = JSON.stringify(body);
  }
  const timeout = setTimeout(() => controller.abort(), 20000);
  try {
    const response = await fetch("/api/v1/admin" + path, options);
    const data = await response.json().catch(() => null);
    if (revision !== identityRevision) throw obsolete;
    if (!response.ok) {
      const error = new Error(data?.message || ("请求失败 " + response.status));
      error.status = response.status;
      throw error;
    }
    if (!data) throw new Error("暂时无法读取数据，请刷新重试");
    return data;
  } catch (error) {
    if (revision !== identityRevision) throw obsolete;
    if (error.status) throw error;
    if (body !== undefined) throw new Error("未能确认操作结果，请刷新核对后再操作。");
    if (controller.signal.aborted) throw new Error("请求超时，请稍后重试");
    if (error instanceof TypeError) throw new Error("无法连接账号服务，请检查网络后重试");
    throw error;
  } finally {
    clearTimeout(timeout);
  }
}

function showGate(title, copy, login) {
  ++identityRevision;
  ++listRequest;
  ++detailRequest;
  $("confirm").close("cancel");
  $("detail").close();
  state.email = state.query = state.status = "";
  state.selected = null;
  state.page = 0;
  $("q").value = $("status").value = "";
  for (const id of ["who", "account-stats", "device-stats", "rows", "result-count", "pageinfo",
                    "msg", "detail", "confirm-copy", "updated"]) $(id).replaceChildren();
  $("rows").removeAttribute("aria-busy");
  $("refresh").disabled = $("refresh-users").disabled = false;
  $("who").hidden = true;
  $("shell").hidden = true;
  $("gate").hidden = false;
  $("gate-title").textContent = title;
  $("gate-copy").textContent = copy;
  $("gate-login").hidden = !login;
  $("retry").hidden = login;
}

function report(error) {
  if (error === obsolete) return;
  if (error.status === 401) {
    $("gate-login").href = "/account/#admin";
    $("gate-login").textContent = "登录管理端";
    showGate("登录千里目管理端", "使用管理员邮箱登录，验证通过后自动返回此处。", true);
  } else if (error.status === 403) {
    $("gate-login").href = "/account/";
    $("gate-login").textContent = "前往账号中心";
    showGate("当前账号没有管理权限", "请在账号中心退出当前账号，再用管理员邮箱登录。", true);
  } else if ($("detail").open) {
    detailMessage(error.message);
  } else if ($("shell").hidden) {
    showGate("暂时无法加载管理端", error.message, false);
  } else {
    showBanner(error.message);
  }
}

function setView(view) {
  showBanner("");
  $("view-overview").hidden = view !== "overview";
  $("view-users").hidden = view !== "users";
  document.querySelectorAll(".rail button").forEach((button) => {
    if (button.dataset.view === view) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  });
  if (view === "users") loadUsers();
  else loadStats();
}

const number = (value) => Number(value).toLocaleString("zh-CN");
const icon = (name) => `<svg class="icon" aria-hidden="true"><use href="#i-${name}"/></svg>`;
function stat(label, value, symbol) {
  return `<div class="stat">${symbol ? icon(symbol) : ""}<div><span>${label}</span><b>${number(value)}</b></div></div>`;
}

async function loadStats() {
  if ($("refresh").disabled) return;
  const revision = identityRevision;
  $("refresh").disabled = true;
  $("updated").textContent = "正在读取账号数据…";
  try {
    const stats = await api("/stats");
    const active = Math.max(0, stats.users - stats.disabled);
    $("account-stats").innerHTML = `<div class="distribution">
      <span>用户总数</span><b>${number(stats.users)}</b>
      <meter aria-label="正常账号占比" min="0" max="${Math.max(stats.users, 1)}" value="${active}"></meter>
      <div class="counts">
        <button type="button" data-filter="active">正常 <strong>${number(active)}</strong>${icon("arrow")}</button>
        <button type="button" data-filter="disabled">已停用 <strong>${number(stats.disabled)}</strong>${icon("arrow")}</button>
      </div>
    </div>
    <div class="growth">
      ${stat("近 24 小时新增", stats.usersToday)}
      ${stat("近 7 天新增", stats.usersWeek)}
    </div>`;
    $("device-stats").innerHTML = stat("登录设备", stats.devices, "devices")
      + stat("个人电脑", stats.computers, "desktop") + stat("有效会话", stats.sessions, "activity");
    $("updated").textContent = "更新于 " + fmt(Date.now());
  } catch (error) {
    if (error === obsolete) return;
    $("updated").textContent = "未能更新，请重试";
    report(error);
  } finally {
    if (revision === identityRevision) $("refresh").disabled = false;
  }
}

function userRow(user) {
  const active = user.status === "active";
  return `<tr>
    <td class="identity"><b>${esc(user.nickname)}</b><small>${esc(user.publicId)}</small></td>
    <td class="email">${esc(user.email || "—")}</td>
    <td class="status"><span class="badge ${active ? "" : "off"}">${active ? "正常" : "已停用"}</span></td>
    <td class="usage"><span>设备 / 电脑 / 会话</span>${esc(user.devices)} / ${esc(user.computers)} / ${esc(user.sessions)}</td>
    <td class="date"><span>注册时间</span>${esc(fmt(user.createdAt))}</td>
    <td class="ops"><button class="btn" type="button" data-detail="${esc(user.id)}" aria-label="查看 ${esc(user.nickname)} 的详情">详情</button></td>
  </tr>`;
}

function restoreListFocus(id) {
  if (document.activeElement !== document.body || $("shell").hidden) return;
  const opener = [...$("rows").querySelectorAll("[data-detail]")].find(button => button.dataset.detail === id);
  (opener || $("q")).focus({ preventScroll: true });
}

// 连续切换筛选条件时，仅将最后一次查询渲染到列表。
let listRequest = 0;
async function loadUsers(page = state.page) {
  const request = ++listRequest;
  const focusedId = document.activeElement?.dataset.detail;
  const query = new URLSearchParams({
    q: state.query, status: state.status, page: String(page), size: String(state.size),
  });
  $("result-count").textContent = "正在查询…";
  $("prev").disabled = $("next").disabled = $("refresh-users").disabled = true;
  $("rows").setAttribute("aria-busy", "true");
  try {
    const data = await api("/users?" + query.toString());
    if (request !== listRequest) return;
    const last = Math.max(0, Math.ceil(data.total / state.size) - 1);
    if (page > last) return loadUsers(last);
    state.page = page;
    $("rows").innerHTML = data.users.map(userRow).join("") ||
      `<tr><td class="empty" colspan="6">${state.query || state.status
        ? '未找到匹配的用户。<button type="button" class="text-action" data-clear>清除筛选</button>'
        : "暂无用户"}</td></tr>`;
    $("result-count").textContent = `共 ${number(data.total)} 位用户`;
    $("pageinfo").textContent = `第 ${page + 1} / ${last + 1} 页`;
    $("prev").disabled = page === 0;
    $("next").disabled = page >= last;
    if (focusedId) restoreListFocus(focusedId);
  } catch (error) {
    if (request !== listRequest) return;
    $("rows").replaceChildren();
    $("pageinfo").textContent = "";
    $("result-count").textContent = "未能获取用户列表，请刷新重试";
    report(error);
  } finally {
    if (request === listRequest) {
      $("refresh-users").disabled = false;
      $("rows").removeAttribute("aria-busy");
    }
  }
}

const detail = $("detail");
let detailRequest = 0;
let saving = false;
function detailMessage(message, ok = false) {
  const target = $("detail-message");
  if (!target) return;
  target.textContent = message;
  target.hidden = !message;
  target.classList.toggle("ok", ok);
  if (message) target.scrollIntoView({ block: "nearest" });
}

function listBlock(title, items, render) {
  return `<details ${items.length && items.length <= 3 ? "open" : ""}>
    <summary>${title}<span>${items.length}</span></summary>
    <ul>${items.length ? items.map(render).join("") : "<li>暂无记录</li>"}</ul></details>`;
}

function renderDetail(user) {
  state.selected = user;
  const self = user.identities.some((item) => item.provider === "email" && item.subject.toLowerCase() === state.email.toLowerCase());
  const active = user.status === "active";
  detail.innerHTML = `<header>
      <div>
        <h2 id="detail-title">${esc(user.nickname)}</h2>
        <p class="meta">${esc(user.publicId)} · ${active ? "正常" : "已停用"}</p>
        <p class="meta">注册于 ${esc(fmt(user.createdAt))}</p>
      </div>
      <button class="btn" type="button" autofocus data-close aria-label="关闭详情">${icon("x")}</button>
    </header>
    <p class="banner" id="detail-message" role="status" hidden></p>
    <form id="rename-form">
      <label for="nickname">昵称</label>
      <div class="rename">
        <input id="nickname" name="nickname" required maxlength="96" value="${esc(user.nickname)}">
        <button class="btn primary" type="submit">保存昵称</button>
      </div>
    </form>
    ${listBlock("登录身份", user.identities, (item) => `<li>${esc(item.provider === "email" ? "邮箱" : item.provider)}　${esc(item.subject)}<small>绑定于 ${esc(fmt(item.linkedAt))}</small></li>`)}
    ${listBlock("登录设备", user.devices, (item) => `<li>${esc(item.label)} · ${esc(item.platform)}<small>上次使用 ${esc(fmt(item.seenAt))}</small></li>`)}
    ${listBlock("个人电脑", user.computers, (item) => `<li>${esc(item.label)} · ${esc(item.platform)}<small>加入于 ${esc(fmt(item.createdAt))}</small></li>`)}
    ${listBlock("最近活动", user.events, (item) => `<li>${esc(labels[item.type] || item.type)}<small>${esc(fmt(item.at))}</small></li>`)}
    <section class="risk">
      <h3>账号操作</h3>
      <p>${self ? "当前为本人账号，不能停用或删除。结束会话会退出当前管理端。" : "操作确认后立即生效。删除账号无法恢复。"}</p>
      <div class="drawer-actions">
        <button class="btn" type="button" data-act="status" ${self && active ? "disabled" : ""}>${active ? "停用账号" : "启用账号"}</button>
        <button class="btn" type="button" data-act="revoke">结束全部会话</button>
        <button class="btn danger" type="button" data-act="delete" ${self ? "disabled" : ""}>删除账号</button>
      </div>
    </section>`;
}

async function openDetail(id) {
  const request = ++detailRequest;
  state.selected = null;
  showBanner("");
  detail.innerHTML = `<header><h2 id="detail-title">正在加载用户详情…</h2>
    <button class="btn" type="button" data-close aria-label="关闭详情">${icon("x")}</button></header>
    <p class="banner" id="detail-message" role="status" hidden></p>`;
  detail.showModal();
  detail.scrollTop = 0;
  try {
    const user = await api("/users/" + encodeURIComponent(id));
    if (request !== detailRequest || !detail.open) return;
    renderDetail(user);
    detail.querySelector("[data-close]").focus({ preventScroll: true });
  } catch (error) {
    if (request === detailRequest && detail.open) report(error);
  }
}

function confirmAction(title, copy, danger) {
  const dialog = $("confirm");
  $("confirm-title").textContent = title;
  $("confirm-copy").textContent = copy;
  $("confirm-go").textContent = title;
  $("confirm-go").classList.toggle("danger", danger);
  $("confirm-go").classList.toggle("primary", !danger);
  dialog.returnValue = "cancel";
  dialog.showModal();
  return new Promise((resolve) => {
    dialog.addEventListener("close", () => resolve(dialog.returnValue === "ok"), { once: true });
  });
}

async function runUserAction(kind) {
  const user = state.selected;
  if (!user || saving || $("confirm").open) return;
  const next = user.status === "active" ? "disabled" : "active";
  const actions = {
    status: next === "disabled"
      ? ["停用账号", "该用户的全部会话会立即失效，且无法再登录。", true]
      : ["启用账号", "该用户将可以重新登录。", false],
    revoke: ["结束全部会话", "该用户的网页和客户端登录会立即失效，账号会保留。", true],
    delete: ["删除账号", "账号、设备和电脑记录将被删除，且无法恢复。", true],
  };
  let body = {};
  if (kind === "rename") {
    body = { nickname: $("nickname").value.trim() };
    if (!body.nickname) {
      detailMessage("请输入昵称");
      $("nickname").focus();
      return;
    }
  } else {
    const [title, copy, danger] = actions[kind];
    if (!await confirmAction(title, `「${user.nickname}」（${user.publicId}）\n${copy}`, danger)) return;
    if (kind === "status") body = { status: next };
  }

  if (user !== state.selected || !detail.open || $("shell").hidden) return;
  const revision = identityRevision;
  saving = true;
  const path = "/users/" + encodeURIComponent(user.id);
  const controls = [...detail.querySelectorAll("button:enabled, input:enabled")];
  controls.forEach(control => { control.disabled = true; });
  detailMessage("正在提交…", true);
  let submitted = false;
  try {
    await api(path + "/" + (kind === "revoke" ? "revoke-sessions" : kind), body);
    submitted = true;
    if (kind === "delete") {
      detail.close();
      showBanner("账号已删除", true);
    } else {
      renderDetail(await api(path));
      detailMessage(kind === "rename" ? "昵称已更新" : "操作已完成", true);
      detail.querySelector("[data-close]").focus({ preventScroll: true });
    }
  } catch (error) {
    if (error === obsolete) return;
    if (submitted) error.message = "操作已生效，详情刷新失败。请关闭后重新打开。";
    report(error);
  } finally {
    saving = false;
    controls.forEach(control => { control.disabled = submitted && !control.hasAttribute("data-close"); });
    if (submitted && revision === identityRevision && !$("shell").hidden) await loadUsers();
  }
}

function search(keepPage = false) {
  showBanner("");
  const query = $("q").value.trim();
  const status = $("status").value;
  if (!keepPage || query !== state.query || status !== state.status) state.page = 0;
  state.query = query;
  state.status = status;
  loadUsers();
}

document.querySelectorAll(".rail button").forEach((button) => {
  button.addEventListener("click", () => setView(button.dataset.view));
});
$("view-overview").addEventListener("click", (event) => {
  const button = event.target.closest("[data-filter]");
  if (!button) return;
  state.query = $("q").value = "";
  state.status = $("status").value = button.dataset.filter;
  state.page = 0;
  setView("users");
  $("q").focus();
});
$("refresh").addEventListener("click", () => { showBanner(""); loadStats(); });
$("refresh-users").addEventListener("click", () => search(true));
$("filters").addEventListener("submit", (event) => {
  event.preventDefault();
  search();
});
$("filters").addEventListener("reset", (event) => {
  event.preventDefault();
  $("q").value = $("status").value = "";
  search();
  $("q").focus();
});
$("status").addEventListener("change", () => search());
$("prev").addEventListener("click", () => loadUsers(state.page - 1));
$("next").addEventListener("click", () => loadUsers(state.page + 1));
$("rows").addEventListener("click", (event) => {
  if (event.target.closest("[data-clear]")) {
    $("filters").reset();
    return;
  }
  const button = event.target.closest("[data-detail]");
  if (button && !$("rows").hasAttribute("aria-busy")) openDetail(button.dataset.detail);
});
detail.addEventListener("cancel", event => { if (saving) event.preventDefault(); });
detail.addEventListener("close", () => {
  ++detailRequest;
  const id = state.selected?.id;
  state.selected = null;
  restoreListFocus(id);
});
detail.addEventListener("click", (event) => {
  if (saving) return;
  if (event.target.closest("[data-close]") || (event.target === detail && event.clientX < detail.getBoundingClientRect().left)) {
    detail.close();
  }
  const action = event.target.closest("[data-act]");
  if (action) runUserAction(action.dataset.act);
});
detail.addEventListener("submit", (event) => {
  event.preventDefault();
  runUserAction("rename");
});

async function init() {
  $("retry").disabled = true;
  try {
    const me = await api("/me");
    state.email = me.email || "";
    $("who").hidden = false;
    $("who").textContent = state.email;
    $("gate").hidden = true;
    $("shell").hidden = false;
    setView("overview");
  } catch (error) {
    report(error);
  } finally {
    $("retry").disabled = false;
  }
}
// 账号中心只广播状态变化。返回历史缓存或切换账号时，重新向服务端核实权限。
function recheckIdentity() {
  showGate("正在核对管理权限", "账号登录状态已变化，请稍候。", false);
  init();
}
try {
  const channel = new BroadcastChannel("qianlimu-account-session");
  channel.onmessage = (event) => {
    if (event.data === "changed") recheckIdentity();
  };
} catch {
  // 禁用跨标签页通信时仍由服务端校验每一次管理请求。
}
window.addEventListener("pageshow", (event) => { if (event.persisted) recheckIdentity(); });
$("retry").addEventListener("click", init);
init();
