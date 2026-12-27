import { rcp } from '@kit.RemoteCommunicationKit';
import { util } from '@kit.ArkTS';
import { AccountResult, AccountTransport } from './AccountModel';

export const accountOrigin: string = 'https://qlm.zoumh.com';

interface MailProblem {
  error?: string;
}


// 仅允许访问固定的官方接口，使用一次性会话，避免把验证码或令牌带到重定向地址。
export class AccountService implements AccountTransport {
  private active: rcp.Session[] = [];

  async send(route: string, body: string, token: string): Promise<AccountResult> {
    const authenticated = ['me', 'computers', 'computers/resolve', 'logout'].includes(route);
    if (!authenticated && !['email/request', 'email/login'].includes(route)) throw new Error('未知账号操作');
    if (authenticated ? !/^[A-Za-z0-9_-]{43}$/.test(token) : token !== '') throw new Error('凭据类型不匹配');
    if (route === 'computers/resolve' && !body) throw new Error('未选择电脑');
    const headers: rcp.RequestHeaders = { 'Accept': 'application/json', 'X-Qlm-Request': '1' };
    if (authenticated) headers['Authorization'] = 'Bearer ' + token;
    if (body.length) headers['Content-Type'] = 'application/json';
    const url = accountOrigin + '/api/v1/client/' + route;
    const request = body.length ? new rcp.Request(url, 'POST', headers, body) : new rcp.Request(url, 'GET', headers);
    const session = rcp.createSession({ requestConfiguration: {
      transfer: { autoRedirect: false, timeout: { connectMs: 5000, transferMs: route === 'email/request' ? 23000 : 10000 } }
    } });
    this.active.push(session);
    try {
      const response = await session.fetch(request);
      const retry = Number(response.headers['retry-after'] ?? response.headers['Retry-After'] ?? '0');
      const type = String(response.headers['content-type'] ?? response.headers['Content-Type'] ?? '').split(';')[0];
      if (response.statusCode !== 200 || route === 'logout') {
        let issue: string = '';
        if (route === 'email/request' && (response.statusCode === 400 || response.statusCode === 503) &&
          type.trim().toLowerCase() === 'application/json' && response.body && response.body.byteLength <= 2048) {
          try {
            const text = util.TextDecoder.create('utf-8', { fatal: true }).decodeWithStream(new Uint8Array(response.body));
            const detail = JSON.parse(text) as MailProblem;
            if (detail.error === 'qq_only' || detail.error === 'mail_failed') issue = detail.error;
          } catch { /* 解析错误时只使用状态码，不向界面转发响应内容。 */ }
        }
        return { status: response.statusCode, retryAfter: retry, payload: '', mailIssue: issue };
      }
      if (type.trim().toLowerCase() !== 'application/json' || !response.body ||
        response.body.byteLength > (route === 'computers' ? 16384 : 8192)) throw new Error('账号响应格式不正确');
      const data = util.TextDecoder.create('utf-8', { fatal: true }).decodeWithStream(new Uint8Array(response.body));
      return { status: response.statusCode, retryAfter: retry, payload: data };
    } finally {
      if (this.active.includes(session)) {
        this.active = this.active.filter((item: rcp.Session) => item !== session);
        session.close();
      }
    }
  }

  stop(): void {
    for (const session of this.active) {
      try { session.cancel(); } catch { /* 会话可能已经结束。 */ }
      try { session.close(); } catch { /* 不保留任何已停止的会话。 */ }
    }
    this.active = [];
  }
}
