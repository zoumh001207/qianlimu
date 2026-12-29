// 以可用窗口宽度（vp）计算，与手机端的同名卡片保持一致。
export const workspaceMaximumWidth: number = 1200;
export const workspaceWideWidth: number = 760;

export const workspaceInset: number = 18;

export function workspaceCoverHeight(width: number): number {
  return Math.min(205, Math.max(115, width * 0.34));
}

export enum WorkspaceSection {
  Devices,
  Transfer,
  History,
  Profile
}

// 只合并数字及其分组空格，粘贴地址或超长数字时保留原文供用户修正。
export function workspaceDeviceId(value: string): string {
  if (!/^[0-9０-９ \t\n\r　]*$/.test(value)) return value;
  let digits = '';
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i);
    if (code >= 48 && code <= 57) digits += value.charAt(i);
    else if (code >= 0xFF10 && code <= 0xFF19) digits += String(code - 0xFF10);
  }
  return digits.length <= 9 ? digits : value;
}

export function workspaceFormattedId(value: string): string {
  return /^[0-9]{1,9}$/.test(value) ? value.replace(/(.{3})(?=.)/g, '$1 ') : value;
}

// 搜索只读名称、设备码和分组等展示字段。连接框继续使用上面的严格设备码规则。
function workspaceSearchText(value: string): string {
  return value.normalize('NFKC').toLowerCase().replace(/[\u2010-\u2014]/g, '-').replace(/\s+/g, ' ').trim();
}

export function workspaceMatches(query: string, id: string, name: string, alias: string, groups: string[],
  platform: string = ''): boolean {
  const normalized = workspaceSearchText(query);
  if (normalized.length === 0) return true;
  const fields: string[] = [name, alias, id, platform === 'unknown' ? '' : platform].concat(groups);
  // 每个字段单独比对，避免设备名结尾和分组开头拼成一个不存在的词。
  const labels = fields.map((value: string) => workspaceSearchText(value).replace(/ /g, ''));
  const terms = normalized.split(' ');
  for (let i = 0; i < terms.length; ++i) {
    let token = terms[i];
    if (/^[0-9-]+$/.test(token)) {
      // 相邻的设备码片段必须连续命中，不允许把 123 789 当作两次独立查找。
      while (i + 1 < terms.length && /^[0-9-]+$/.test(terms[i + 1])) token += terms[++i];
      const code = token.replace(/-/g, '');
      if (code.length > 0 && id.includes(code)) continue;
    }
    if (!labels.some((label: string) => label.includes(token))) return false;
  }
  return true;
}

// 清空整份历史只在未搜索、未筛选的记录页开放，确认时再次核对。
export function workspaceCanClearHistory(section: WorkspaceSection, searching: boolean, query: string,
  tab: number, group: string | undefined): boolean {
  return section === WorkspaceSection.History && !searching && !query && tab === 0 && group === undefined;
}

export const workspaceSessionHeader: number = 73;
export const workspaceSessionTools: number = 84;

// 画面按原比例铺满宽度后，给触控区和底部工具栏至少保留 200 vp。
export function workspacePortraitFits(width: number, height: number, videoHeight: number): boolean {
  return width >= 280 && height > width && videoHeight > 1 &&
    height - workspaceSessionHeader - videoHeight >= 200;
}

export function workspaceElapsed(start: number, now: number): string {
  const seconds = Math.max(0, Math.floor((now - start) / 1000));
  const hours = Math.floor(seconds / 3600).toString().padStart(2, '0');
  const minutes = (Math.floor(seconds / 60) % 60).toString().padStart(2, '0');
  return hours + ':' + minutes + ':' + (seconds % 60).toString().padStart(2, '0');
}

export interface WorkspacePoint { x: number; y: number; }

// 笔迹仅保留在当前视图，限制每笔的点数及历史条数，避免长会话持续占用内存。
export class WorkspaceInk {
  strokes: WorkspacePoint[][] = [];
  pointer: number = -1;

  begin(id: number, x: number, y: number): boolean {
    if (this.pointer >= 0 || id < 0) return false;
    this.pointer = id;
    if (this.strokes.length >= 128) this.strokes.shift();
    this.strokes.push([{ x: x, y: y }]);
    return true;
  }

  append(id: number, x: number, y: number): boolean {
    if (this.pointer < 0 || this.pointer !== id) return false;
    const stroke = this.strokes[this.strokes.length - 1];
    if (stroke.length >= 2048) return false;
    stroke.push({ x: x, y: y });
    return true;
  }

  end(): void { this.pointer = -1; }
  undo(): void { this.end(); this.strokes.pop(); }
  clear(): void { this.end(); this.strokes = []; }
}
