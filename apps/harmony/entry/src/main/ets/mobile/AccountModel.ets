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
  password?: string;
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
  challenge?: string;
}

interface RecoveryAddress {
  email: string;
}

interface RecoveryDelivery {
  challenge: string;
  retryAfter: number;
  expiresIn: number;
}

interface RecoverySubmit {
  email: string;
  challenge: string;
  code: string;
  newPassword: string;
}

interface RecoveryResult {
  reset: boolean;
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
  avatar?: string;
  avatarRevision?: string;
  passwordSet?: boolean;
}

interface ProfileChange {
  nickname: string;
  deviceLabel: string;
  expectedNickname: string;
  expectedDeviceLabel: string;
  avatar?: string;
  expectedAvatarRevision?: string;
}

interface PasswordChange {
  currentPassword: string;
  newPassword: string;
  code: string;
}

interface PasswordReceipt {
  retryAfter: number;
  expiresIn?: number;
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

export interface LoginSession {
  id: string;
  label: string;
  platform: string;
  current: boolean;
  seenAt: number;
}

interface SessionList {
  serverTime: number;
  sessions: LoginSession[];
}

interface RevokeSession {
  id: string;
  expectedLabel: string;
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
  deviceLabel: string = '';
  avatar: string = '';
  passwordSet: boolean = false;
  passwordResend: number = 0;
  passwordRemaining: number = 0;
  waitingForLoginCode: boolean = false;
  usingCode: boolean = false;
  recovering: boolean = false;
  resetRetry: number = 0;
  editor: string = '';
  profileConflict: boolean = false;
  draftName: string = '';
  draftDevice: string = '';
  draftAvatar: string = '';
  password: string = '';
  newPassword: string = '';
  confirmation: string = '';
  saved: string = '';
  userId: string = '';
  devices: AccountComputer[] = [];
  sessions: LoginSession[] = [];
  pendingSession: LoginSession | undefined = undefined;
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

function validAvatar(value: string): boolean {
  return typeof value === 'string' && (value === '' || /^avatar-[1-6]$/.test(value) ||
    (value.length <= 16000 && value.length % 4 === 0 && /^\/9j\/[A-Za-z0-9+/]+={0,2}$/.test(value)));
}

function validPassword(value: string): boolean {
  const length = Array.from(value).length;
  return length >= 8 && length <= 64 && value.trim().length > 0 && !/[\p{Cc}\p{Cs}]/u.test(value);
}

function parseProfile(payload: string): Profile {
  const user = JSON.parse(payload) as Profile;
  if (typeof user.userId !== 'string' || !/^[A-HJ-NP-Z2-9]{10}$/.test(user.userId) ||
    !displayable(user.nickname) || (user.deviceLabel !== undefined && !displayable(user.deviceLabel)) ||
    (user.passwordSet !== undefined && typeof user.passwordSet !== 'boolean') ||
    (user.avatarRevision !== undefined && (typeof user.avatarRevision !== 'string' || !/^[0-9a-f]{64}$/.test(user.avatarRevision))) ||
    (user.avatar !== undefined && !validAvatar(user.avatar))) throw new Error('账号资料无效');
  return user;
}

function seconds(value: number, max: number): boolean {
  return Number.isInteger(value) && value > 0 && value <= max;
}

function validToken(value: string): boolean {
  return typeof value === 'string' && /^[a-zA-Z0-9_-]{43}$/.test(value);
}

export function sessionPlatform(platform: string): string {
  switch (platform) {
    case 'windows': return 'Windows';
    case 'macos': return 'macOS';
    case 'linux': return 'Linux';
    case 'ios': return 'iOS';
    case 'android': return 'Android';
    case 'harmony': return 'HarmonyOS';
    default: return '';
  }
}

// 只接受当前会话唯一且位于首行的客户端列表，不使用网页会话或设备登记目录代替。
export function accountSessions(body: string, currentId: string = ''): LoginSession[] {
  const list = JSON.parse(body) as SessionList;
  if (!Number.isSafeInteger(list.serverTime) || list.serverTime <= 0 || list.serverTime > 253402300799999 ||
    !Array.isArray(list.sessions) || list.sessions.length < 1 || list.sessions.length > 30 ||
    (currentId && list.sessions[0].id !== currentId)) throw new Error('登录设备列表无效');
  const seen = new Set<string>();
  for (const row of list.sessions) {
    if (typeof row.id !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(row.id) ||
      row.current !== (seen.size === 0) || seen.has(row.id) || !displayable(row.label) || !sessionPlatform(row.platform) ||
      !Number.isSafeInteger(row.seenAt) || row.seenAt <= 0 || row.seenAt > list.serverTime) {
      throw new Error('登录设备信息无效');
    }
    seen.add(row.id);
  }
  return list.sessions;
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
    const platform = sessionPlatform(row.platform);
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
  private resetRetryAt: number = 0;
  private loginResendAt: number = 0;
  private passwordResendAt: number = 0;
  private passwordCodeUntil: number = 0;
  private refreshAt: number = 0;
  private avatarRevision: string = '';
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
      this.resetRetryAt = this.view.resetRetry = 0;
      this.installation = '';
      this.service.stop();
      try { this.saveInstallation(''); } catch { /* 吊销后仍以已清空的内存状态为准。 */ }
    }
    if (!active && this.view.loading === 'resolving') {
      this.sequence++;
      this.view.loading = '';
    }
    const resumeSessions = !this.foreground && active && showing && this.view.editor === 'sessions';
    if (!active && this.foreground && this.view.editor === 'sessions') {
      this.sequence++;
      this.view.pendingSession = undefined;
      this.view.sessions = [];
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
    if (resumeSessions) this.refreshSessions();
  }

  destroy(): void {
    this.consent = this.foreground = this.visible = false;
    this.consentEpoch++;
    this.clear();
    this.service.stop();
  }

  // 草稿仅存于当前账号页。切换账号或关闭时清除密码、验证码和未保存的资料。
  private resetDraft(): void {
    this.view.editor = '';
    this.view.pendingSession = undefined;
    this.view.sessions = [];
    this.view.profileConflict = false;
    this.view.saved = '';
    this.view.recovering = false;
    this.view.draftName = this.view.draftDevice = this.view.draftAvatar = '';
    this.view.password = this.view.newPassword = this.view.confirmation = '';
    this.view.code = '';
    this.view.usingCode = false;
    this.view.message = '';
  }

  useCode(enabled: boolean, recover: boolean = false): void {
    if (this.view.loading) return;
    this.view.usingCode = enabled;
    this.view.recovering = enabled && recover && !this.view.userId;
    if (!this.view.userId) this.view.newPassword = this.view.confirmation = '';
    this.view.password = this.view.code = '';
    this.view.agreed = false;
    this.view.message = '';
    this.tick();
  }

  edit(editor: string): void {
    if (!editor && this.view.loading === 'loadingSessions') {
      this.sequence++;
      this.view.loading = '';
    }
    if (!this.usable() || !this.token || this.clock() >= this.expires) return;
    this.resetDraft();
    this.view.editor = editor;
    if (editor === 'profile') {
      this.view.draftName = this.view.nickname;
      this.view.draftDevice = this.view.deviceLabel;
      this.view.draftAvatar = this.view.avatar;
    }
    this.view.usingCode = editor === 'password' && !this.view.passwordSet;
    this.tick();
    if (editor === 'sessions') this.refreshSessions();
  }

  private resetForm(): void {
    this.resetDraft();
    this.receipts.clear();
    this.view.email = '';
    this.view.code = '';
    this.view.agreed = false;
    this.view.resend = this.view.remaining = 0;
  }

  private clear(message: string = ''): void {
    this.sequence++;
    this.token = '';
    this.avatarRevision = '';
    this.expires = this.refreshAt = 0;
    this.resetForm();
    this.view.nickname = this.view.userId = this.view.avatar = this.view.deviceLabel = '';
    this.view.passwordSet = false;
    this.view.waitingForLoginCode = false;
    this.view.passwordResend = this.passwordResendAt = this.loginResendAt = 0;
    this.view.passwordRemaining = this.passwordCodeUntil = 0;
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
    this.view.resetRetry = Math.max(0, Math.ceil((this.resetRetryAt - now) / 1000));
    if (!this.view.limited && (!this.view.recovering || !this.view.resetRetry) &&
      this.view.message === '请求过于频繁，请稍后再试。') this.view.message = '';
    this.view.waitingForLoginCode = this.loginResendAt > now;
    const resendAt = Math.max(this.retryAt, this.loginResendAt, this.passwordResendAt);
    this.view.passwordResend = Math.max(0, Math.ceil((resendAt - now) / 1000));
    this.view.passwordRemaining = Math.max(0, Math.ceil((this.passwordCodeUntil - now) / 1000));
    const ticket = this.receipts.get(accountMailbox(this.view.email));
    this.view.resend = Math.max(0, Math.ceil((Math.max(this.retryAt, ticket?.retry ?? 0) - now) / 1000));
    // 相同地址共用发送间隔，登录协议和重置凭据只在各自的用途下有效。
    const matching = ticket && (this.view.recovering ? !!ticket.challenge : !!ticket.agreement);
    this.view.remaining = ticket && matching ? Math.max(0, Math.ceil((ticket.expires - now) / 1000)) : 0;
    if (matching && ticket && ticket.expires <= now && !this.view.loading) {
      this.view.code = '';
      if (this.view.usingCode) this.view.message = '请为这个邮箱重新获取验证码';
    }
    this.receipts.forEach((value: Ticket, key: string) => {
      if (value.expires > now) return;
      if (value.retry <= now) this.receipts.delete(key);
      else { value.challenge = undefined; value.agreement = ''; }
    });
    if (this.token && !this.view.editor && this.usable() && this.retryAt <= now && this.refreshAt <= now) this.refresh();
  }

  editEmail(value: string): void {
    if (this.view.loading || value === this.view.email) return;
    if (this.view.recovering && accountMailbox(value) !== accountMailbox(this.view.email)) {
      this.view.newPassword = this.view.confirmation = '';
    }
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
    if (this.view.loading === 'sending' || this.view.loading === 'sendingPasswordCode') {
      if (response.status === 400 && response.mailIssue === 'qq_only') {
        this.view.message = '此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。';
        return;
      }
      if (response.status === 503 && response.mailIssue === 'mail_failed') {
        const now = this.clock();
        if (seconds(response.retryAfter, 3600)) {
          // 本地址暂缓重新发送，空协议和到期时间确保它不能用于登录。
          if (this.view.loading === 'sendingPasswordCode') this.passwordResendAt = now + response.retryAfter * 1000;
          else this.receipts.set(this.view.email, { agreement: '', retry: now + response.retryAfter * 1000, expires: now });
        }
        this.view.message = '验证码邮件投递失败，请稍后重新获取。';
        return;
      }
      if ([408, 502, 504, 524].includes(response.status)) {
        this.view.message = '无法确认验证码是否发出，请稍后重试。';
        return;
      }
    }
    // 发信与验证是两个限流窗口，收到重置限流时只禁止再次提交新密码。
    if (this.view.loading === 'resettingPassword') {
      if (response.status === 429) {
        this.resetRetryAt = this.clock() + (seconds(response.retryAfter, 3600) ? response.retryAfter : 60) * 1000;
      }
    } else if (seconds(response.retryAfter, 3600) || response.status === 429) {
      this.retryAt = this.clock() + (seconds(response.retryAfter, 3600) ? response.retryAfter : 60) * 1000;
    }
    if ((this.view.editor || this.view.recovering || this.view.loading === 'passwordLogin') && [404, 405].includes(response.status)) {
      this.view.message = '当前服务暂不支持此操作。';
      return;
    }
    if (this.view.recovering && response.status !== 429) {
      if (response.status === 400) {
        switch (response.mailIssue) {
          case 'qq_only': this.view.message = '此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。'; break;
          case 'invalid_email': this.view.message = '请输入有效的邮箱地址或 QQ 号。'; break;
          case 'invalid_password': this.view.message = '密码需为 8 至 64 个字符。'; break;
          default:
            if (this.view.loading === 'resettingPassword') {
              this.view.code = '';
              this.view.message = '请核对邮箱和验证码，过期后请重新获取。';
            } else this.view.message = '请核对邮箱地址和当前服务支持的邮箱类型。';
            break;
        }
      } else if (this.view.loading === 'resettingPassword') {
        this.finishRecovery('未能确认重置结果，请先尝试用新密码登录。');
      } else this.view.message = '无法确认验证码是否发出，请稍后重试。';
      return;
    }
    if (response.status === 400 && this.view.loading === 'passwordLogin') {
      this.view.message = '账号或密码错误';
      return;
    }
    if (this.view.editor && ![401, 403, 429].includes(response.status)) {
      if (this.view.editor === 'profile' &&
        (response.status === 409 || response.mailIssue === 'profile_changed' || this.view.profileConflict)) {
        this.view.profileConflict = true;
        this.view.message = '资料已变化，请刷新后重试。';
        this.refreshAt = 0;
        return;
      }
      switch (response.mailIssue) {
        case 'invalid_avatar': this.view.message = '无法读取图片，请重新选择。'; break;
        case 'invalid_credentials': this.view.message = '当前密码不正确。'; break;
        case 'invalid_code': this.view.message = '请核对邮箱和验证码，过期后请重新获取。'; break;
        case 'invalid_password': this.view.message = '密码需为 8 至 64 个字符。'; break;
        case 'email_required': this.view.message = '请先在网页绑定邮箱。'; break;
        case 'profile_changed': this.view.message = '资料已变化，请返回并刷新。'; this.refreshAt = 0; break;
        default: this.view.message = '保存失败，请重试'; break;
      }
      return;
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
      const recovery = this.view.recovering;
      const address: RecoveryAddress = { email: email };
      const res = recovery ? await this.service.send('password/recovery/request', JSON.stringify(address), '') :
        await this.service.send('email/request', JSON.stringify(this.mailData(email)), '');
      if (step !== this.sequence) return;
      if (res.status !== 200) { this.fail(res); return; }
      if (recovery) {
        const reset = JSON.parse(res.payload) as RecoveryDelivery;
        if (!seconds(reset.retryAfter, 3600) || reset.expiresIn !== 300 || !validToken(reset.challenge)) {
          throw new Error('重置邮件回执无效');
        }
        this.receipts.set(email, { agreement: '', challenge: reset.challenge,
          retry: this.clock() + reset.retryAfter * 1000, expires: started + reset.expiresIn * 1000 });
        return;
      }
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
    return parseProfile(res.payload);
  }

  private applyProfile(profile: Profile): void {
    this.view.userId = profile.userId;
    this.view.nickname = profile.nickname;
    this.view.deviceLabel = profile.deviceLabel ?? 'HarmonyOS';
    this.view.avatar = profile.avatar ?? '';
    this.avatarRevision = profile.avatarRevision ?? '';
    this.view.passwordSet = profile.passwordSet === true;
  }

  async signIn(password?: string): Promise<void> {
    this.tick();
    if (!this.usable() || this.token || this.view.limited || this.view.recovering) return;
    const email = accountMailbox(this.view.email);
    if (!email) { this.view.message = '请输入有效的邮箱地址或 QQ 号。'; return; }
    const ticket = this.receipts.get(email);
    if (password !== undefined) {
      if (!validPassword(password)) { this.view.message = '密码需为 8 至 64 个字符。'; return; }
    } else {
      if (!ticket || !ticket.agreement || !this.view.remaining) { this.view.message = '请为这个邮箱重新获取验证码'; return; }
      if (!/^[0-9]{6}$/.test(this.view.code)) { this.view.message = '请输入 6 位验证码'; return; }
      if (!this.view.agreed) { this.view.message = '请先阅读并同意协议'; return; }
    }
    const step = this.begin(password === undefined ? 'verifying' : 'passwordLogin');
    const epoch = this.consentEpoch;
    const started = this.clock();
    let cleanup = '';
    try {
      const data = this.mailData(email);
      data.label = 'HarmonyOS';
      if (password !== undefined) data.password = password;
      else if (ticket) {
        data.code = this.view.code;
        data.agreement = ticket.agreement;
      }
      const route = password === undefined ? 'email/login' : 'password/login';
      const res = await this.service.send(route, JSON.stringify(data), '');
      if (res.status !== 200) { if (step === this.sequence) this.fail(res); return; }
      const grant = JSON.parse(res.payload) as Grant;
      if (validToken(grant.token)) cleanup = grant.token;
      if (step !== this.sequence) return;
      if (ticket) {
        ticket.agreement = '';
        ticket.expires = 0;
      }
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
      this.applyProfile(profile);
      // 邮箱登录后只继承剩余发信间隔，不把登录验证码带到改密页。
      this.loginResendAt = ticket?.retry ?? 0;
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

  private finishRecovery(notice: string): void {
    this.receipts.forEach((ticket: Ticket) => {
      if (ticket.challenge) { ticket.challenge = undefined; ticket.expires = 0; }
    });
    this.view.code = this.view.password = this.view.newPassword = this.view.confirmation = '';
    this.view.agreed = this.view.recovering = this.view.usingCode = false;
    this.view.message = notice;
  }

  // 重置不创建登录会话，回执不确定时清除草稿并提示核对，禁止重放写操作。
  async resetPassword(): Promise<void> {
    this.tick();
    const view = this.view;
    if (!this.usable() || this.token || view.resetRetry || !view.recovering) return;
    const email = accountMailbox(view.email);
    if (!email) { view.message = '请输入有效的邮箱地址或 QQ 号。'; return; }
    const ticket = this.receipts.get(email);
    if (!ticket?.challenge || !view.remaining) { view.message = '请为这个邮箱重新获取验证码'; return; }
    if (!/^[0-9]{6}$/.test(view.code)) { view.message = '请输入 6 位验证码'; return; }
    if (!validPassword(view.newPassword)) { view.message = '密码需为 8 至 64 个字符。'; return; }
    if (view.newPassword !== view.confirmation) { view.message = '两次输入的密码不一致'; return; }
    view.email = email;
    const body: RecoverySubmit = { email: email, challenge: ticket.challenge, code: view.code, newPassword: view.newPassword };
    const step = this.begin('resettingPassword');
    try {
      const response = await this.service.send('password/recovery/reset', JSON.stringify(body), '');
      if (step !== this.sequence) return;
      if (response.status !== 200) { this.fail(response); return; }
      const result = JSON.parse(response.payload) as RecoveryResult;
      if (result.reset !== true) throw new Error('重置回执无效');
      this.finishRecovery('密码已重置，请使用新密码登录。');
    } catch {
      if (step === this.sequence) this.finishRecovery('未能确认重置结果，请先尝试用新密码登录。');
    } finally { this.finish(step); }
  }

  async saveProfile(): Promise<void> {
    const view = this.view;
    if (view.editor !== 'profile' || view.profileConflict) return;
    const change: ProfileChange = {
      nickname: view.draftName.trim(), deviceLabel: view.draftDevice.trim(),
      expectedNickname: view.nickname, expectedDeviceLabel: view.deviceLabel
    };
    if (!displayable(change.nickname) || !displayable(change.deviceLabel)) {
      view.message = '昵称和设备名称需为 1 至 24 个字符。';
      return;
    }
    if (!validAvatar(view.draftAvatar)) { view.message = '无法读取图片，请重新选择。'; return; }
    if (view.draftAvatar !== view.avatar) {
      change.avatar = view.draftAvatar;
      if (this.avatarRevision) change.expectedAvatarRevision = this.avatarRevision;
    }
    await this.submit('profile', JSON.stringify(change));
  }

  // 冲突时只刷新账号资料。服务端已改动的字段采用新值，其余草稿留给用户核对。
  async reloadProfile(): Promise<void> {
    const view = this.view;
    if (view.editor !== 'profile' || !view.profileConflict || !this.usable() || !this.token ||
      this.clock() < this.retryAt || this.clock() >= this.expires) return;
    const step = this.begin('reloadingProfile');
    try {
      const profile = await this.identity(this.token, step);
      if (!profile || step !== this.sequence || !this.foreground || this.clock() >= this.expires) return;
      if (profile.userId !== view.userId) { this.clear('登录状态已失效，请重新连接。'); return; }
      const label = profile.deviceLabel ?? 'HarmonyOS';
      const image = profile.avatar ?? '';
      if (profile.nickname !== view.nickname) view.draftName = profile.nickname;
      if (label !== view.deviceLabel) view.draftDevice = label;
      if (image !== view.avatar || (profile.avatarRevision ?? '') !== this.avatarRevision) view.draftAvatar = image;
      this.applyProfile(profile);
      view.profileConflict = false;
      view.message = '其他设备已更新资料，请核对后再保存。';
    } catch {
      if (step === this.sequence) view.message = '资料已变化，请刷新后重试。';
    } finally { this.finish(step); }
  }

  async requestPasswordCode(): Promise<void> {
    if (this.view.editor !== 'password' || !this.view.usingCode || !this.usable() ||
      this.clock() < Math.max(this.retryAt, this.loginResendAt, this.passwordResendAt)) return;
    this.view.code = '';
    this.view.passwordRemaining = this.passwordCodeUntil = 0;
    await this.submit('password/request', '{}');
  }

  async changePassword(): Promise<void> {
    const view = this.view;
    if (view.editor !== 'password') return;
    if (!validPassword(view.newPassword)) { view.message = '密码需为 8 至 64 个字符。'; return; }
    if (view.newPassword !== view.confirmation) { view.message = '两次输入的密码不一致'; return; }
    const byCode = !view.passwordSet || view.usingCode;
    if (byCode && !/^[0-9]{6}$/.test(view.code)) { view.message = '请输入 6 位验证码'; return; }
    if (!byCode && !validPassword(view.password)) { view.message = '当前密码不正确。'; return; }
    const fields: PasswordChange = {
      currentPassword: byCode ? '' : view.password, newPassword: view.newPassword, code: byCode ? view.code : ''
    };
    await this.submit('password/change', JSON.stringify(fields));
  }

  // 编辑时暂停自动刷新，只有同一有效会话才能接收本次保存的结果。
  private async submit(route: string, body: string): Promise<void> {
    if (!this.usable() || !this.token || this.clock() < this.retryAt || this.clock() >= this.expires) return;
    const sending = route === 'password/request';
    const started = this.clock();
    const step = this.begin(sending ? 'sendingPasswordCode' : 'saving');
    try {
      const res = await this.service.send(route, body, this.token);
      if (step !== this.sequence || !this.foreground || this.clock() >= this.expires) return;
      if (res.status !== 200) { this.fail(res); return; }
      if (sending) {
        const receipt = JSON.parse(res.payload) as PasswordReceipt;
        if (!seconds(receipt.retryAfter, 3600)) throw new Error('邮件回执无效');
        this.passwordResendAt = this.clock() + receipt.retryAfter * 1000;
        if (receipt.expiresIn !== undefined && seconds(receipt.expiresIn, 300)) {
          this.passwordCodeUntil = started + receipt.expiresIn * 1000;
        }
        return;
      }
      const profile = parseProfile(res.payload);
      if (profile.userId !== this.view.userId) { this.clear('登录状态已失效，请重新连接。'); return; }
      this.applyProfile(profile);
      const editor = this.view.editor;
      if (editor === 'password') this.passwordCodeUntil = 0;
      this.resetDraft();
      this.view.saved = editor;
      this.refreshAt = this.view.checked ? this.clock() + 15000 : 0;
    } catch {
      if (step === this.sequence) this.view.message = sending ? '无法确认验证码是否发出，请稍后重试。' : '保存失败，请重试';
    } finally { this.finish(step); }
  }

  private sessionReady(): boolean {
    return this.view.editor === 'sessions' && this.usable() && !!this.token &&
      this.clock() < this.expires && this.clock() >= this.retryAt;
  }

  private listedSession(item: LoginSession): boolean {
    return !item.current && this.view.sessions.some((row: LoginSession) => !row.current &&
      row.id === item.id && row.label === item.label && row.seenAt === item.seenAt && row.platform === item.platform);
  }

  selectSession(item?: LoginSession): void {
    this.view.pendingSession = item && this.sessionReady() && this.listedSession(item) ? item : undefined;
  }

  async confirmSessionExit(): Promise<void> {
    const item = this.view.pendingSession;
    this.view.pendingSession = undefined;
    if (item && this.listedSession(item)) await this.requestSessions(item);
  }

  async refreshSessions(): Promise<void> {
    if (this.view.editor === 'sessions' && this.clock() < this.retryAt) {
      this.view.message = '请求过于频繁，请稍后再试。';
      return;
    }
    await this.requestSessions();
  }

  private sessionRejected(response: AccountResult): boolean {
    if (![401, 403, 404, 405, 429].includes(response.status)) return false;
    this.view.sessions = [];
    this.fail(response);
    return true;
  }

  // 退出操作只发送一次。冲突、网络中断或回执不完整时，只补读最新列表供用户核对。
  private async requestSessions(item?: LoginSession): Promise<void> {
    if (!this.sessionReady()) return;
    const view = this.view;
    const owner = view.userId;
    const token = this.token;
    const currentId = view.sessions[0]?.id ?? '';
    const step = this.begin(item ? 'revokingSession' : 'loadingSessions');
    const current = (): boolean => step === this.sequence && view.userId === owner && this.token === token &&
      this.visible && this.foreground && this.consent && view.editor === 'sessions' && this.clock() < this.expires;
    view.pendingSession = undefined;
    let notice = '';
    try {
      if (item) {
        const body: RevokeSession = { id: item.id, expectedLabel: item.label };
        notice = '未能确认退出结果，请核对设备列表。';
        try {
          const response = await this.service.send('sessions/revoke', JSON.stringify(body), token);
          if (!current() || this.sessionRejected(response)) return;
          if (response.status === 200) {
            const rows = accountSessions(response.payload, currentId);
            if (!rows.some((row: LoginSession) => row.id === item.id)) {
              view.sessions = rows;
              view.message = '已退出该设备上的账号。';
              return;
            }
          } else if (response.status === 409) notice = '设备状态已变化，请核对最新列表。';
        } catch { /* 未收到可验证的回执，仍需确认当前会话再读取。 */ }
        if (!current()) return;
        view.loading = 'loadingSessions';
      }
      const response = await this.service.send('sessions', '', token);
      if (!current() || this.sessionRejected(response)) return;
      if (response.status !== 200) throw new Error('无法读取登录设备');
      view.sessions = accountSessions(response.payload, currentId);
      view.message = notice;
    } catch {
      if (!current()) return;
      view.sessions = [];
      view.message = '无法获取登录设备，请刷新重试。';
    } finally { this.finish(step); }
  }

  // 当前鸿蒙移动版允许查看电脑在线状态，账号目录的识别码不会发往自建信令服务器。
  async refresh(): Promise<void> {
    if (this.view.editor || !this.usable() || !this.token || this.clock() < this.retryAt || this.clock() >= this.expires) return;
    const step = this.begin('refreshing');
    this.refreshAt = this.clock() + 20000;
    try {
      const profile = await this.identity(this.token, step);
      if (!profile || step !== this.sequence || !this.foreground || this.clock() >= this.expires) return;
      if (profile.userId !== this.view.userId) { this.clear('登录状态已失效，请重新连接。'); return; }
      this.applyProfile(profile);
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
