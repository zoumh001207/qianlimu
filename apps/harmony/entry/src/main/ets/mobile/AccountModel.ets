// 账号状态仅在进程中共享，不与远控口令、信令或最近连接记录混用。
export interface AccountTransport {
  send(route: string, body: string, token: string): Promise<AccountResult>;
  stop(): void;
}

export interface AccountResult {
  status: number;
  retryAfter: number;
  payload: string;
  mailIssue?: string;
}

interface EmailRequest {
  email: string;
  installation: string;
  platform: string;
  label?: string;
  code?: string;
  agreement?: string;
}

interface Delivery {
  expiresIn: number;
  retryAfter: number;
  agreement: string;
}

interface Ticket {
  expires: number;
  retry: number;
  agreement: string;
}

interface Grant {
  status: string;
  token: string;
  expiresIn: number;
  confirmWithin: number;
}

interface Profile {
  nickname: string;
  userId: string;
  deviceLabel?: string;
}

interface Computer {
  id: string;
  label: string;
  state: string;
  validUntil: number;
  platform: string;
  self: boolean;
}

interface Directory {
  computers: Computer[];
  serverTime: number;
}

interface ComputerSelection {
  id: string;
}

interface AccountTarget {
  peer: string;
}

export interface AccountComputer {
  id: string;
  label: string;
  platform: string;
  state: string;
  deadline: number;
}

@Observed
export class AccountView {
  nickname: string = '';
  userId: string = '';
  devices: AccountComputer[] = [];
  checked: boolean = false;
  email: string = '';
  code: string = '';
  agreed: boolean = false;
  resend: number = 0;
  remaining: number = 0;
  limited: boolean = false;
  message: string = '';
  loading: string = '';
}

function normalize(value: string): string {
  let result = '';
  for (let i = 0; i < value.length; i++) {
    const c = value.charCodeAt(i);
    result += c >= 0xff10 && c <= 0xff19 ? String.fromCharCode(c - 0xff10 + 48) : value.charAt(i);
  }
  return result;
}

export function accountMailbox(raw: string): string {
  if (raw.length > 512) return '';
  const ascii = normalize(raw);
  if (/[^\x20-\x7e]/.test(ascii)) return '';
  let value = ascii.trim().toLowerCase();
  if (/^[0-9]{5,12}$/.test(value)) value += '@qq.com';
  if (value.length > 254 || value.indexOf('@') > 64 || /\.(?:test|invalid|example|localhost)$/.test(value)) return '';
  return /^[a-z0-9_+%-]+(?:\.[a-z0-9_+%-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(value) ? value : '';
}

function displayable(value: string): boolean {
  return typeof value === 'string' && value.trim().length > 0 && Array.from(value).length <= 24 &&
    !/[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u.test(value);
}

function seconds(value: number, max: number): boolean {
  return Number.isInteger(value) && value > 0 && value <= max;
}

function validToken(value: string): boolean {
  return typeof value === 'string' && /^[a-zA-Z0-9_-]{43}$/.test(value);
}

export function accountDirectory(body: string, started: number): AccountComputer[] {
  const listing = JSON.parse(body) as Directory;
  if (!Number.isSafeInteger(listing.serverTime) || listing.serverTime <= 0 ||
    listing.serverTime > 253402300799999 || !Array.isArray(listing.computers) || listing.computers.length > 30) {
    throw new Error('目录响应无效');
  }
  const result: AccountComputer[] = [];
  const seen = new Set<string>();
  for (const row of listing.computers) {
    if (typeof row.id !== 'string' || !/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(row.id) ||
      seen.has(row.id) || row.self !== false || !displayable(row.label) || !Number.isSafeInteger(row.validUntil) ||
      !['macos', 'windows', 'linux'].includes(row.platform) ||
      !['online', 'offline', 'paused', 'unverified', 'connecting', 'lan'].includes(row.state)) {
      throw new Error('电脑资料无效');
    }
    seen.add(row.id);
    const lifetime = row.validUntil - listing.serverTime;
    const platform = row.platform === 'macos' ? 'macOS' : row.platform === 'windows' ? 'Windows' : 'Linux';
    result.push({ id: row.id, label: row.label, platform: platform, state: row.state,
      deadline: started + (lifetime > 0 && lifetime <= 65000 ? lifetime : 0) });
  }
  return result;
}

export function accountStatus(item: AccountComputer, now: number): string {
  if (now >= item.deadline) return '离线';
  switch (item.state) {
    case 'online': return '在线';
    case 'paused': return '已暂停协助';
    case 'unverified': return '等待刷新';
    case 'connecting': return '正在连接';
    case 'lan': return '未启用设备码';
    default: return '离线';
  }
}

export class MobileAccount {
  view: AccountView = new AccountView();
  private service: AccountTransport;
  private clock: () => number;
  private readInstallation: () => string;
  private saveInstallation: (id: string) => void;
  private installation: string = '';
  private receipts: Map<string, Ticket> = new Map<string, Ticket>();
  private token: string = '';
  private expires: number = 0;
  private retryAt: number = 0;
  private refreshAt: number = 0;
  private sequence: number = 0;
  private consentEpoch: number = 0;
  private consent: boolean = false;
  private foreground: boolean = false;
  private visible: boolean = false;

  constructor(service: AccountTransport, clock: () => number, read: () => string, save: (id: string) => void) {
    this.service = service;
    this.clock = clock;
    this.readInstallation = read;
    this.saveInstallation = save;
  }

  update(allowed: boolean, active: boolean, showing: boolean): void {
    if (this.consent && !allowed) {
      this.consentEpoch++;
      this.clear();
      this.retryAt = 0;
      this.installation = '';
      this.service.stop();
      try { this.saveInstallation(''); } catch { /* 吊销后仍以已清空的内存状态为准。 */ }
    }
    if (!active && this.view.loading === 'resolving') {
      this.sequence++;
      this.view.loading = '';
    }
    if (this.visible && !showing) {
      this.sequence++;
      this.resetForm();
      this.view.devices = [];
      this.view.checked = false;
      this.view.loading = '';
      this.view.message = '';
    }
    if ((!this.visible && showing) || (!this.foreground && active)) this.refreshAt = 0;
    this.consent = allowed;
    this.foreground = active;
    this.visible = showing;
    this.tick();
  }

  destroy(): void {
    this.consent = this.foreground = this.visible = false;
    this.consentEpoch++;
    this.clear();
    this.service.stop();
  }

  private resetForm(): void {
    this.receipts.clear();
    this.view.email = '';
    this.view.code = '';
    this.view.agreed = false;
    this.view.resend = this.view.remaining = 0;
  }

  private clear(message: string = ''): void {
    this.sequence++;
    this.token = '';
    this.expires = this.refreshAt = 0;
    this.resetForm();
    this.view.nickname = this.view.userId = '';
    this.view.devices = [];
    this.view.checked = false;
    this.view.loading = '';
    this.view.message = this.visible ? message : '';
  }

  private usable(): boolean {
    return this.consent && this.foreground && this.visible && !this.view.loading;
  }

  tick(): void {
    const now = this.clock();
    if (this.token && this.expires <= now) {
      this.clear('登录状态已失效，请重新连接。');
      return;
    }
    if (!this.visible) return;
    this.view.limited = now < this.retryAt;
    if (!this.view.limited && this.view.message === '请求过于频繁，请稍后再试。') this.view.message = '';
    const ticket = this.receipts.get(accountMailbox(this.view.email));
    this.view.resend = Math.max(0, Math.ceil((Math.max(this.retryAt, ticket?.retry ?? 0) - now) / 1000));
    this.view.remaining = Math.max(0, Math.ceil(((ticket?.expires ?? 0) - now) / 1000));
    if (ticket && ticket.agreement && ticket.expires <= now && !this.view.loading) {
      ticket.agreement = '';
      this.view.code = '';
      this.view.message = '请为这个邮箱重新获取验证码';
    }
    this.receipts.forEach((value: Ticket, key: string) => {
      if (value.expires <= now && value.retry <= now) this.receipts.delete(key);
    });
    if (this.token && this.usable() && this.retryAt <= now && this.refreshAt <= now) this.refresh();
  }

  editEmail(value: string): void {
    if (this.view.loading || value === this.view.email) return;
    this.view.email = normalize(value);
    this.view.code = '';
    this.view.agreed = false;
    this.view.message = '';
    this.tick();
  }

  editCode(raw: string): string {
    const value = normalize(raw.trim()).replace(/^([0-9]{3})[ -]([0-9]{3})$/, '$1$2');
    if (!this.view.loading) {
      if (/^[0-9]{0,6}$/.test(value)) {
        this.view.code = value;
        if (this.view.message === '请输入 6 位验证码') this.view.message = '';
      } else this.view.message = '请输入 6 位验证码';
    }
    return this.view.code;
  }

  agree(value: boolean): void {
    if (this.view.loading) return;
    this.view.agreed = value;
    if (value && this.view.message === '请先阅读并同意协议') this.view.message = '';
  }

  private fail(response: AccountResult): void {
    if (this.view.loading === 'sending') {
      if (response.status === 400 && response.mailIssue === 'qq_only') {
        this.view.message = '此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。';
        return;
      }
      if (response.status === 503 && response.mailIssue === 'mail_failed') {
        const now = this.clock();
        if (seconds(response.retryAfter, 3600)) {
          // 本地址暂缓重新发送，空协议和到期时间确保它不能用于登录。
          this.receipts.set(this.view.email, { agreement: '', retry: now + response.retryAfter * 1000, expires: now });
        }
        this.view.message = '验证码邮件投递失败，请稍后重新获取。';
        return;
      }
      if ([408, 502, 504, 524].includes(response.status)) {
        this.view.message = '无法确认验证码是否发出，请稍后重试。';
        return;
      }
    }
    if (seconds(response.retryAfter, 3600) || response.status === 429) {
      this.retryAt = this.clock() + (seconds(response.retryAfter, 3600) ? response.retryAfter : 60) * 1000;
    }
    if (response.status === 401 || response.status === 403) this.clear('登录状态已失效，请重新连接。');
    else if (response.status === 400) this.view.message = this.view.loading === 'sending' ?
      '请核对邮箱地址和当前服务支持的邮箱类型。' : '请核对邮箱和验证码，过期后请重新获取。';
    else if (response.status === 409) this.view.message = '设备数量已达上限。请先在账号中心移除不用的设备。';
    else if (response.status === 429) this.view.message = '请求过于频繁，请稍后再试。';
    else this.view.message = this.token ? '未能同步电脑，稍后将自动重试。' : '无法连接账号服务，请检查网络后重试。';
  }

  private begin(action: string): number {
    this.view.message = '';
    this.view.loading = action;
    return ++this.sequence;
  }

  private finish(step: number): void {
    if (step !== this.sequence) return;
    this.view.loading = '';
    this.tick();
  }

  private mailData(email: string): EmailRequest {
    if (!this.installation) this.installation = this.readInstallation();
    if (!/^[a-zA-Z0-9_-]{20,80}$/.test(this.installation)) throw new Error('本机安装标识无效');
    return { email: email, platform: 'harmony', installation: this.installation };
  }

  async sendCode(): Promise<void> {
    this.tick();
    if (!this.usable() || this.token || this.view.resend) return;
    const email = accountMailbox(this.view.email);
    if (!email) { this.view.message = '请输入有效的邮箱地址或 QQ 号。'; return; }
    this.view.email = email;
    this.receipts.delete(email);
    this.view.code = '';
    this.view.agreed = false;
    const started = this.clock();
    const step = this.begin('sending');
    try {
      const res = await this.service.send('email/request', JSON.stringify(this.mailData(email)), '');
      if (step !== this.sequence) return;
      if (res.status !== 200) { this.fail(res); return; }
      const delivery = JSON.parse(res.payload) as Delivery;
      if (!seconds(delivery.retryAfter, 3600) || !seconds(delivery.expiresIn, 300) ||
        typeof delivery.agreement !== 'string' || !/^[a-zA-Z0-9._-]{1,24}$/.test(delivery.agreement)) {
        throw new Error('邮件回执无效');
      }
      this.receipts.set(email, { agreement: delivery.agreement, retry: this.clock() + delivery.retryAfter * 1000,
        expires: started + delivery.expiresIn * 1000 });
    } catch {
      if (step === this.sequence) this.view.message = '无法确认验证码是否发出，请稍后重试。';
    } finally { this.finish(step); }
  }

  private async identity(token: string, step: number): Promise<Profile | undefined> {
    const res = await this.service.send('me', '', token);
    if (step !== this.sequence) return undefined;
    if (res.status !== 200) { this.fail(res); return undefined; }
    const profile = JSON.parse(res.payload) as Profile;
    if (typeof profile.userId !== 'string' || !/^[A-HJ-NP-Z2-9]{10}$/.test(profile.userId) ||
      !displayable(profile.nickname) || (profile.deviceLabel !== undefined && !displayable(profile.deviceLabel))) {
      throw new Error('账号资料无效');
    }
    return profile;
  }

  async signIn(): Promise<void> {
    this.tick();
    if (!this.usable() || this.token || this.view.limited) return;
    const email = accountMailbox(this.view.email);
    if (!email) { this.view.message = '请输入有效的邮箱地址或 QQ 号。'; return; }
    const ticket = this.receipts.get(email);
    if (!ticket || !ticket.agreement || !this.view.remaining) { this.view.message = '请为这个邮箱重新获取验证码'; return; }
    if (!/^[0-9]{6}$/.test(this.view.code)) { this.view.message = '请输入 6 位验证码'; return; }
    if (!this.view.agreed) { this.view.message = '请先阅读并同意协议'; return; }
    const step = this.begin('verifying');
    const epoch = this.consentEpoch;
    const started = this.clock();
    let cleanup = '';
    try {
      const data = this.mailData(email);
      data.label = 'HarmonyOS';
      data.code = this.view.code;
      data.agreement = ticket.agreement;
      const res = await this.service.send('email/login', JSON.stringify(data), '');
      if (res.status !== 200) { if (step === this.sequence) this.fail(res); return; }
      const grant = JSON.parse(res.payload) as Grant;
      if (validToken(grant.token)) cleanup = grant.token;
      if (step !== this.sequence) return;
      ticket.agreement = '';
      ticket.expires = 0;
      if (!cleanup || grant.status !== 'accepted' || !seconds(grant.expiresIn, 604800) ||
        !seconds(grant.confirmWithin, Math.min(120, grant.expiresIn))) throw new Error('会话回执无效');
      const deadline = started + grant.confirmWithin * 1000;
      if (!this.foreground || this.clock() >= deadline) { this.clear('登录状态已失效，请重新连接。'); return; }
      const profile = await this.identity(cleanup, step);
      if (!profile || step !== this.sequence) return;
      if (this.clock() >= deadline) { this.clear('登录状态已失效，请重新连接。'); return; }
      this.saveInstallation(this.installation);
      this.token = cleanup;
      cleanup = '';
      this.expires = started + grant.expiresIn * 1000;
      this.view.userId = profile.userId;
      this.view.nickname = profile.nickname;
      this.resetForm();
      this.refreshAt = 0;
    } catch {
      if (step === this.sequence) this.view.message = '无法连接账号服务，请检查网络后重试。';
    } finally {
      if (cleanup && epoch === this.consentEpoch) this.logoutRemote(cleanup);
      if (step === this.sequence) this.view.code = '';
      this.finish(step);
    }
  }

  // 当前鸿蒙移动版允许查看电脑在线状态，账号目录的识别码不会发往自建信令服务器。
  async refresh(): Promise<void> {
    if (!this.usable() || !this.token || this.clock() < this.retryAt || this.clock() >= this.expires) return;
    const step = this.begin('refreshing');
    this.refreshAt = this.clock() + 20000;
    try {
      const profile = await this.identity(this.token, step);
      if (!profile || step !== this.sequence || !this.foreground || this.clock() >= this.expires) return;
      if (profile.userId !== this.view.userId) { this.clear('登录状态已失效，请重新连接。'); return; }
      this.view.nickname = profile.nickname;
      const started = this.clock();
      const res = await this.service.send('computers', '', this.token);
      if (step !== this.sequence || !this.foreground || this.clock() >= this.expires) return;
      if (res.status !== 200) { this.fail(res); return; }
      this.view.devices = accountDirectory(res.payload, started);
      this.view.checked = true;
    } catch {
      if (step === this.sequence) this.view.message = '未能同步电脑，稍后将自动重试。';
    } finally {
      if (step === this.sequence && this.view.message) { this.view.devices = []; this.view.checked = false; }
      this.finish(step);
    }
  }

  // 仅允许选择本次账号列表中的在线电脑，已失效的目录快照不能发起请求。
  canSelect(item: AccountComputer): boolean {
    const now = this.clock();
    return !!this.token && this.consent && this.foreground && this.visible && now < this.expires &&
      now >= this.retryAt && this.view.checked && item.state === 'online' && now < item.deadline &&
      this.view.devices.some((current: AccountComputer) => current.id === item.id && current.state === 'online' &&
        current.deadline === item.deadline && current.label === item.label && current.platform === item.platform);
  }

  async resolve(item: AccountComputer): Promise<string> {
    if (!this.usable() || !this.canSelect(item)) return '';
    const step = this.begin('resolving');
    try {
      const selection: ComputerSelection = { id: item.id };
      const res = await this.service.send('computers/resolve', JSON.stringify(selection), this.token);
      if (step !== this.sequence || !this.foreground) return '';
      if ([400, 403, 404, 409].includes(res.status) || !this.canSelect(item)) {
        this.view.message = "无法确认电脑在线，请刷新后重试。";
        return '';
      }
      if (res.status !== 200) { this.fail(res); return ''; }
      const target = JSON.parse(res.payload) as AccountTarget;
      if (!target || typeof target.peer !== 'string' || !/^[1-9][0-9]{8}$/.test(target.peer)) {
        this.view.message = "无法确认电脑在线，请刷新后重试。";
        return '';
      }
      return target.peer;
    } catch {
      if (step === this.sequence) this.view.message = '未能同步电脑，稍后将自动重试。';
      return '';
    } finally {
      this.finish(step);
    }
  }

  signOut(): void {
    const old = this.token;
    this.clear();
    if (old) this.logoutRemote(old);
  }

  private async logoutRemote(token: string): Promise<void> {
    if (!this.consent) return;
    const step = this.sequence;
    try {
      const response = await this.service.send('logout', '{}', token);
      if (response.status === 200 || response.status === 401) return;
    } catch { /* 本机已完成退出，提醒用户在网页检查剩余会话。 */ }
    if (this.visible && step === this.sequence && !this.token && !this.view.message) {
      this.view.message = '本机已退出。请在账号中心检查并撤销剩余会话。';
    }
  }
}
