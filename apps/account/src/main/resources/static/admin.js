const $ = (id) => document.getElementById(id);
const state = { page: 0, size: 20, total: 0, email: "", view: "overview", selected: null };
const labels = {
  admin_disabled: "管理员停用了账号",
  admin_active: "管理员启用了账号",
  admin_revoke_sessions: "管理员结束了全部会话",
  admin_rename: "管理员修改了昵称",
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
  const options = { credentials: "same-origin", cache: "no-store", headers: {} };
  if (body !== undefined) {
    options.method = "POST";
    options.headers["Content-Type"] = "application/json";
    options.headers["X-Qlm-Request"] = "1";
    options.body = JSON.stringify(body);
  }
  const response = await fetch("/api/v1/admin" + path, options);
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data.message || ("请求失败 " + response.status));
    error.status = response.status;
    throw error;
  }
  return data;
}

function showGate(title, copy, login) {
  $("shell").hidden = true;
  $("gate").hidden = false;
  $("gate-title").textContent = title;
  $("gate-copy").textContent = copy;
  $("gate-login").hidden = !login;
}

function showApp() {
  $("gate").hidden = true;
  $("shell").hidden = false;
}

function setView(view) {
  state.view = view;
  $("view-overview").hidden = view !== "overview";
  $("view-users").hidden = view !== "users";
  document.querySelectorAll(".rail button").forEach((button) => {
    if (button.dataset.view === view) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  });
}

function statCards(rows) {
  return rows.map(([label, value]) => `<div class="stat"><b>${esc(value)}</b><span>${esc(label)}</span></div>`).join("");
}

async function loadStats() {
  const stats = await api("/stats");
  $("account-stats").innerHTML = statCards([
    ["总用户", stats.users],
    ["今日新增", stats.usersToday],
    ["近 7 天新增", stats.usersWeek],
    ["已停用", stats.disabled],
  ]);
  $("device-stats").innerHTML = statCards([
    ["登录设备", stats.devices],
    ["个人电脑", stats.computers],
    ["活跃会话", stats.sessions],
  ]);
}

function userQuery() {
  const query = new URLSearchParams({
    q: $("q").value.trim(),
    status: $("status").value,
    page: String(state.page),
    size: String(state.size),
  });
  return "/users?" + query.toString();
}

async function loadUsers() {
  const data = await api(userQuery());
  state.total = data.total;
  $("rows").innerHTML = data.users.map((user) => `<tr>
    <td><b>${esc(user.nickname)}</b><br><small>${esc(user.publicId)}</small></td>
    <td>${esc(user.email || "—")}</td>
    <td><span class="badge ${user.status === "active" ? "" : "off"}">${user.status === "active" ? "正常" : "已停用"}</span></td>
    <td>${esc(user.devices)} / ${esc(user.computers)} / ${esc(user.sessions)}</td>
    <td>${esc(fmt(user.createdAt))}</td>
    <td><div class="ops"><button class="btn" type="button" data-detail="${esc(user.id)}">详情</button></div></td>
  </tr>`).join("") || `<tr><td class="empty" colspan="6">没有符合条件的用户</td></tr>`;
  $("pageinfo").textContent = `共 ${data.total} 人 · 第 ${state.page + 1} 页`;
  $("prev").disabled = state.page === 0;
  $("next").disabled = (state.page + 1) * state.size >= data.total;
}

async function refresh() {
  showBanner("");
  await loadStats();
  if (state.view === "users") await loadUsers();
}

function closeDetail() {
  state.selected = null;
  $("detail").hidden = true;
  $("mask").hidden = true;
}

function listBlock(title, items, render) {
  return `<h3>${esc(title)}</h3><ul>${items.length ? items.map(render).join("") : "<li>无</li>"}</ul>`;
}

async function openDetail(id) {
  const user = await api("/users/" + encodeURIComponent(id));
  state.selected = user;
  const self = user.identities.some((item) => item.provider === "email" && item.subject === state.email);
  $("detail").hidden = false;
  $("mask").hidden = false;
  $("detail").innerHTML = `<header>
      <div>
        <h2 id="detail-title">${esc(user.nickname)}</h2>
        <p class="meta">${esc(user.publicId)} · ${user.status === "active" ? "正常" : "已停用"} · 注册于 ${esc(fmt(user.createdAt))}</p>
      </div>
      <button class="btn" type="button" data-close aria-label="关闭详情"><svg class="icon" aria-hidden="true"><use href="#i-x"/></svg></button>
    </header>
    <form class="rename" id="rename-form">
      <input id="nickname" name="nickname" maxlength="96" value="${esc(user.nickname)}" aria-label="昵称">
      <button class="btn" type="submit">保存昵称</button>
    </form>
    ${listBlock("登录身份", user.identities, (item) => `<li>${esc(item.provider)}：${esc(item.subject)}<br><small>${esc(fmt(item.linkedAt))}</small></li>`)}
    ${listBlock("登录设备", user.devices, (item) => `<li>${esc(item.label)} · ${esc(item.platform)}<br><small>最近 ${esc(fmt(item.seenAt))}</small></li>`)}
    ${listBlock("个人电脑", user.computers, (item) => `<li>${esc(item.label)} · ${esc(item.platform)}<br><small>加入 ${esc(fmt(item.createdAt))}</small></li>`)}
    ${listBlock("最近活动", user.events, (item) => `<li>${esc(labels[item.type] || item.type)}<br><small>${esc(fmt(item.at))}</small></li>`)}
    <div class="drawer-actions">
      <button class="btn" type="button" data-act="status">${user.status === "active" ? "停用账号" : "启用账号"}</button>
      <button class="btn" type="button" data-act="revoke">结束全部会话</button>
      <button class="btn danger" type="button" data-act="delete" ${self ? "disabled" : ""}>删除账号</button>
    </div>`;
}

function confirmAction(title, copy, danger) {
  const dialog = $("confirm");
  $("confirm-title").textContent = title;
  $("confirm-copy").textContent = copy;
  $("confirm-go").classList.toggle("danger", Boolean(danger));
  $("confirm-go").classList.toggle("primary", !danger);
  dialog.returnValue = "cancel";
  dialog.showModal();
  return new Promise((resolve) => {
    dialog.addEventListener("close", () => resolve(dialog.returnValue === "ok"), { once: true });
  });
}

async function runUserAction(kind) {
  const user = state.selected;
  if (!user) return;
  if (kind === "status") {
    const next = user.status === "active" ? "disabled" : "active";
    const ok = await confirmAction(next === "disabled" ? "停用账号" : "启用账号",
      next === "disabled" ? "停用后，该用户现有会话立即失效，并且不能再登录。" : "启用后，该用户可以重新登录。",
      next === "disabled");
    if (!ok) return;
    await api(`/users/${user.id}/status`, { status: next });
  } else if (kind === "revoke") {
    const ok = await confirmAction("结束全部会话", "该用户的网页和客户端登录会立即失效，账号本身保留。", true);
    if (!ok) return;
    await api(`/users/${user.id}/revoke-sessions`, {});
  } else if (kind === "delete") {
    const ok = await confirmAction("删除账号", `将删除「${user.nickname}」的账号、设备和电脑记录，且不能恢复。`, true);
    if (!ok) return;
    await api(`/users/${user.id}/delete`, {});
    closeDetail();
  }
  await refresh();
  if (state.selected && kind !== "delete") await openDetail(user.id);
  showBanner("操作已完成", true);
}

document.querySelectorAll(".rail button").forEach((button) => {
  button.addEventListener("click", async () => {
    setView(button.dataset.view);
    try {
      if (state.view === "users") await loadUsers();
    } catch (error) {
      showBanner(error.message);
    }
  });
});

$("refresh").addEventListener("click", () => refresh().catch((error) => showBanner(error.message)));
$("filters").addEventListener("submit", (event) => {
  event.preventDefault();
  state.page = 0;
  loadUsers().catch((error) => showBanner(error.message));
});
$("status").addEventListener("change", () => {
  state.page = 0;
  loadUsers().catch((error) => showBanner(error.message));
});
$("prev").addEventListener("click", () => {
  if (state.page > 0) {
    state.page -= 1;
    loadUsers().catch((error) => showBanner(error.message));
  }
});
$("next").addEventListener("click", () => {
  state.page += 1;
  loadUsers().catch((error) => showBanner(error.message));
});
$("rows").addEventListener("click", (event) => {
  const button = event.target.closest("[data-detail]");
  if (button) openDetail(button.dataset.detail).catch((error) => showBanner(error.message));
});
$("mask").addEventListener("click", closeDetail);
$("detail").addEventListener("click", (event) => {
  if (event.target.closest("[data-close]")) closeDetail();
  const action = event.target.closest("[data-act]");
  if (action) runUserAction(action.dataset.act).catch((error) => showBanner(error.message));
});
$("detail").addEventListener("submit", async (event) => {
  if (event.target.id !== "rename-form") return;
  event.preventDefault();
  try {
    await api(`/users/${state.selected.id}/rename`, { nickname: $("nickname").value });
    await refresh();
    await openDetail(state.selected.id);
    showBanner("昵称已更新", true);
  } catch (error) {
    showBanner(error.message);
  }
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !$("detail").hidden && !$("confirm").open) closeDetail();
});

(async () => {
  try {
    const me = await api("/me");
    state.email = me.email || "";
    $("who").hidden = false;
    $("who").textContent = state.email;
    showApp();
    await refresh();
  } catch (error) {
    if (error.status === 401) showGate("请先登录", "管理端沿用账号中心的登录状态。用管理员邮箱登录后，再回到本页。", true);
    else if (error.status === 403) showGate("当前账号不是管理员", "请换用已加入管理名单的邮箱登录。普通账号可以继续使用账号中心。", true);
    else showGate("管理端暂时无法打开", error.message, true);
  }
})();
