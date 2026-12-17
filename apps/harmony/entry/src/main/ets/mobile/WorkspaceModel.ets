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

// 仅去掉纯数字设备码的分隔空格，域名和 IPv6 地址交给原连接模块校验。
export function workspaceDeviceId(value: string): string {
  return /^[0-9 ]+$/.test(value) ? value.replace(/ /g, '') : value;
}

export function workspaceFormattedId(value: string): string {
  return /^[0-9]{1,9}$/.test(value) ? value.replace(/(.{3})(?=.)/g, '$1 ') : value;
}

export function workspaceMatches(query: string, id: string, name: string, alias: string, groups: string[]): boolean {
  const needle = query.trim().toLowerCase();
  return needle.length === 0 || id.toLowerCase().includes(workspaceDeviceId(needle)) ||
    name.toLowerCase().includes(needle) || alias.toLowerCase().includes(needle) ||
    groups.some((group: string) => group.toLowerCase().includes(needle));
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
