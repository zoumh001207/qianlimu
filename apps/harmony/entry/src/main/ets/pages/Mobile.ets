import { accountOrigin } from '../mobile/AccountService';
import { AccountComputer, AccountView, accountStatus } from '../mobile/AccountModel';
import { tr, currentLanguage } from '../mobile/Localization';
import { common } from '@kit.AbilityKit';
import { MobileController, MobileState, RemoteDisplay } from '../mobile/MobileController';
import { MobileRemoteView } from '../mobile/MobileRemoteView';
import { MobileTheme, MobileSegment, MobileIcon, MobileIconButton, MobilePrimaryButton } from '../mobile/MobileWidgets';
import { videoFrameRates } from '../mobile/ControllerModels';
import { WorkspaceSection, workspaceInset, workspaceCoverHeight, workspaceFormattedId,
  workspaceDeviceId, workspaceMatches, workspaceMaximumWidth, workspaceWideWidth } from '../mobile/WorkspaceModel';
import { RecentDevice } from '../mobile/MobileStore';
import { AnnouncementItem } from '../mobile/AnnouncementInbox';
import { AnnouncementSpan, announcementSpans } from '../mobile/AnnouncementText';
import { util } from '@kit.ArkTS';
import { ColorMetrics, KeyboardAvoidMode, LengthMetrics, SegmentButtonV2Items, TabSegmentButtonV2 } from '@kit.ArkUI';

interface LicenseDocument { title: string; asset: string; sha256?: string; }
interface LicenseComponent { id: string; name: string; license: string; version: string; sourceURL: string; documents: LicenseDocument[]; }
interface LicenseCatalog { components: LicenseComponent[]; }
interface SourceMetadata { revision: string; miniRTCRevision: string; isModified: boolean; sourceURL: string; buildDocuments: LicenseDocument[]; }
interface SettingsRowOptions { label: string; detail: string; expanded: boolean; action: () => void; }

@Entry
@Component
struct Mobile {
  @State private state: MobileState = new MobileState();
  @State private account: AccountView = new AccountView();
  @State private viewWidth: number = 400;
  @State private viewHeight: number = 720;
  @State private section: WorkspaceSection = WorkspaceSection.Devices;
  @State private searching: boolean = false;
  @State private onlineOnly: boolean = false;
  @State private filterTab: number = 0;
  @State private query: string = '';
  @State private draftTarget: string = '';
  @State private draftViewOnly: boolean = false;
  private homeScroller: Scroller = new Scroller();
  @State private serverExpanded: boolean = false;
  @State private codeEnabled: boolean = false;
  @State private customServer: boolean = false;
  @State private previewToggle: boolean = false;
  @State private privacyText: string = '';
  @State private editingServer: string = '';
  @State private proxyRemoteSession: boolean = false;
  @State private editingProxy: string = '';
  @State private editingPort: string = '';
  @State private showPassword: boolean = false;
  @State private accepted: boolean = false;
  @State private recentId: string = '';
  @State private recentDraft: string = '';
  @State private selectedGroups: string[] = [];
  @State private groupToDelete: string = '';
  private groupDeleteScope: string = '';
  private clearHistoryScope: string = '';
  @State private refreshing: boolean = false;
  @State private licenses: LicenseComponent[] = [];
  @State private component: LicenseComponent | undefined = undefined;
  @State private source: SourceMetadata | undefined = undefined;
  private controller?: MobileController;
  aboutToAppear(): void {
    // Keep the entire password/clipboard sheet above the software keyboard.
    this.getUIContext().setKeyboardAvoidMode(KeyboardAvoidMode.RESIZE);
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    this.controller = new MobileController(context); this.state = this.controller.state;
    this.account = this.controller.account.view;
    try {
      const decoder = util.TextDecoder.create('utf-8');
      this.privacyText = decoder.decodeWithStream(context.resourceManager.getRawFileContentSync('PRIVACY.md'));
      this.licenses = (JSON.parse(decoder.decodeWithStream(context.resourceManager.getRawFileContentSync('ThirdPartyLicenses.json'))) as LicenseCatalog).components;
      this.source = JSON.parse(decoder.decodeWithStream(context.resourceManager.getRawFileContentSync('SourceMetadata.json'))) as SourceMetadata;
    } catch { /* The package verification rejects missing legal resources. */ }
  }
  onBackPress(): boolean {
    if (this.state.modal === 'connecting') { this.controller?.end(''); return true; }
    if (this.state.modal) { if (this.state.modal !== 'consent') this.dismissModal(); return true; }
    if (this.state.ready) { this.controller?.dismissSessionPanel(); return true; }
    if (this.state.page === 'home') {
      if (!this.searching && this.section === WorkspaceSection.Devices) return false;
      this.selectSection(WorkspaceSection.Devices);
      return true;
    }
    this.back(); return true;
  }
  private navigate(page: string): void {
    if (page === 'guide') { this.state.modal = 'workspaceHelp'; return; }
    if (page === 'settings') {
      this.editingProxy = this.state.signalingProxy;
      this.proxyRemoteSession = this.state.proxyRemoteSession;
      this.editingServer = this.state.server; this.editingPort = this.state.port;
      this.codeEnabled = this.state.server.length > 0;
      this.customServer = this.codeEnabled && this.state.server + ':' + this.state.port !== this.controller?.preset();
      this.previewToggle = this.state.previews;
    }
    this.getUIContext().animateTo({ duration: 200, curve: Curve.EaseInOut }, () => this.controller?.navigate(page));
  }
  private back(): void {
    const page = this.state.page;
    if (page === 'settings' && !this.state.profileDevice && this.serverExpanded && !this.saveServer()) return;
    this.navigate(page === 'document' ? this.state.documentBack : page === 'announcement' ? 'announcements' :
      page === 'component' ? 'licenses' : page === 'licenses' || page === 'source' ? 'about' : page === 'privacy' || page === 'about' ? 'settings' : 'home');
    if (this.state.page === 'home' && !this.state.consent) this.state.modal = 'consent';
  }
  private title(): string {
    switch (this.state.page) {
      case 'account': return tr("账号中心");
      case 'settings': return tr("设置"); case 'privacy': return tr("隐私与授权");
      case 'about': return tr("关于 CrossDesk"); case 'licenses': return tr("开源组件"); case 'component': return this.component?.name ?? '';
      case 'source': return tr("源码与构建说明"); case 'announcements': return tr("通知公告"); case 'announcement': return tr("公告详情");
      case 'document': return this.state.documentTitle; default: return '';
    }
  }
  private policyParagraphs(body: string): string[] {
    const text = body.replace(/\r\n/g, '\n');
    const start = text.indexOf('## 中文\n'), end = start < 0 ? -1 : text.indexOf('## English', start);
    const chinese = currentLanguage() === 0 || currentLanguage() === 3;
    const localized = chinese && start >= 0 && end > start ? text.substring(start + '## 中文\n'.length, end) :
      !chinese && end >= 0 ? text.substring(end + '## English'.length) : text;
    return localized.split(/\n\s*\n/).map((paragraph: string) => paragraph.trim()).filter((paragraph: string) => !!paragraph && paragraph !== '---');
  }
  private openAnnouncement(item: AnnouncementItem): void { this.controller?.inbox.markRead(item); this.state.announcement = item; this.navigate('announcement'); }
  private saveServer(): boolean {
    if (this.codeEnabled && this.customServer && !this.editingServer.trim()) {
      this.controller?.toast(tr("请输入有效的服务器地址和端口"));
      return false;
    }
    const preset = this.controller?.preset() ?? '';
    if (this.codeEnabled && !this.customServer && !preset) {
      this.controller?.toast(tr("请先配置可信的连接服务，再启用设备码。"));
      return false;
    }
    const address = !this.codeEnabled ? '' : this.customServer ? this.editingServer : preset.slice(0, preset.lastIndexOf(':'));
    const port = !this.codeEnabled ? '9099' : this.customServer ? this.editingPort : preset.slice(preset.lastIndexOf(':') + 1);
    let saved = false;
    try {
      saved = this.controller?.saveSettings(address, port, this.editingProxy, this.proxyRemoteSession) ?? false;
    } catch { this.controller?.toast(tr("无法保存连接设置，请重试。")); return false; }
    if (saved) {
      this.editingProxy = this.state.signalingProxy;
      this.proxyRemoteSession = this.state.proxyRemoteSession;
      this.serverExpanded = false;
    }
    return saved;
  }
  private dismissModal(): void {
    if (this.state.modal === 'disconnect') {
      if (this.state.disconnectLockRequest !== 0) return;
      this.state.disconnectLockFailed = false;
    }
    if (this.state.modal === 'enableDeviceCode') this.controller?.cancelActivation();
    if (this.state.modal === 'privacyUnlock') this.controller?.dismissPrivacyUnlock();
    if (this.state.modal === 'password') { this.state.password = ''; this.showPassword = false; }
    this.previewToggle = this.state.previews; this.state.modal = '';
  }
  private confirmModal(): void {
    if (this.state.modal === 'enableDeviceCode') { this.controller?.activate(); return; }
    if (this.state.modal === 'setupService') {
      this.navigate('settings'); this.serverExpanded = true; this.codeEnabled = true; this.customServer = true;
      return;
    }
    const modal = this.state.modal; this.state.modal = '';
    if (modal === 'revoke') this.controller?.revoke();
    if (modal === 'previews') { this.controller?.setPreviews(true); this.previewToggle = true; }
    if (modal === 'clearPreviews') this.controller?.clearPreviews();
    if (modal === 'clearHistory') this.controller?.clearHistory(this.clearHistoryScope);
    if (modal === 'delete') this.controller?.deleteRecent(this.recentId);
    if (modal === 'deleteGroup') this.controller?.deleteGroup(this.groupDeleteScope, this.groupToDelete);
    if (modal === 'deleteAnnouncement' && this.state.announcement) { this.controller?.inbox.dismiss(this.state.announcement); this.navigate('announcements'); }
  }
  @Builder
  SectionTitle(label: string) {
    Text(label).fontSize(13).fontColor(MobileTheme.secondary).width('100%').padding({ left: 16, top: 12, bottom: 8 })
  }
  @Builder
  Footer(label: string) {
    Text(label).fontSize(12).lineHeight(18).fontColor(MobileTheme.secondary).width('100%')
      .padding({ left: 16, right: 16, top: 8, bottom: 16 })
  }
  @Builder
  Rule() { Divider().strokeWidth(0.5).color(MobileTheme.line) }
  @Builder
  ValueRow(label: string, value: string) {
    Row({ space: 16 }) {
      Text(label).fontSize(16).fontColor(MobileTheme.ink)
      Text(value).fontSize(15).fontColor(MobileTheme.secondary).layoutWeight(1).textAlign(TextAlign.End).copyOption(CopyOptions.LocalDevice)
    }.constraintSize({ minHeight: 52 }).width('100%').padding({ left: 16, right: 16, top: 14, bottom: 14 })
  }
  @Builder
  Action(label: string, action: () => void, danger: boolean = false) {
    Button(label, { type: ButtonType.Normal, stateEffect: true }).fontSize(16).fontWeight(500)
      .fontColor(danger ? MobileTheme.red : MobileTheme.blue).backgroundColor(Color.White)
      .height(48).width('100%').borderRadius(12).onClick(action)
  }
  @Builder
  SettingRow(label: string, detail: string, action: () => void) {
    this.SettingsRowButton({ label: label, detail: detail, action: action, expanded: false })
  }
  @Builder
  SettingsRowButton($$: SettingsRowOptions) {
    Button({ type: ButtonType.Normal, stateEffect: true }) {
      Row({ space: 8 }) {
        Text($$.label).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1).textAlign(TextAlign.Start)
        if ($$.detail) { Text($$.detail).fontSize(15).fontColor(MobileTheme.secondary).maxLines(1).constraintSize({ maxWidth: '46%' }).textOverflow({ overflow: TextOverflow.Ellipsis }) }
        MobileIcon({ name: 'chevron', iconExtent: 16, color: '#B7B7BD' }).rotate({ angle: $$.expanded ? 90 : 0 })
      }.width('100%').constraintSize({ minHeight: 52 }).padding({ left: 16, right: 12, top: 12, bottom: 12 })
    }.width('100%').padding(0).backgroundColor(Color.White).borderRadius(0).onClick($$.action).accessibilityText(`${$$.label} ${$$.detail}`)
  }
  private selectSection(next: WorkspaceSection): void {
    this.filterTab = 0;
    this.searching = false;
    this.query = '';
    if (next === WorkspaceSection.Profile) this.controller?.selectProfile('');
    this.section = next;
    this.getUIContext().getFocusController().clearFocus();
    this.homeScroller.scrollTo({ xOffset: 0, yOffset: 0 });
  }
  private workspaceTitle(): string {
    switch (this.section) {
      case WorkspaceSection.Transfer: return tr("文件传输");
      case WorkspaceSection.History: return tr("连接记录");
      case WorkspaceSection.Profile: return tr("我的");
      default: return tr("我的设备");
    }
  }
  private openTarget(add: boolean): void {
    this.draftTarget = add ? '' : this.state.remote;
    this.draftViewOnly = this.state.connectViewOnly;
    this.state.modal = add ? 'addDevice' : 'quickOptions';
  }
  private submitTarget(): void {
    if (!this.draftTarget.trim()) return;
    this.state.connectViewOnly = this.draftViewOnly;
    this.state.remote = workspaceDeviceId(this.draftTarget);
    this.dismissModal();
    this.controller?.requestConnection(this.state.remote);
  }
  @Builder
  ConnectionHeading() {
    Button({ type: ButtonType.Normal }) {
      Row({ space: 5 }) {
        Text(tr("快速连接")).fontSize(16).fontWeight(700).fontColor(Color.White).maxLines(2)
        MobileIcon({ name: 'chevron', color: '#C8DDFF', iconExtent: 14 })
      }
    }.padding(0).constraintSize({ minHeight: 48 }).backgroundColor(Color.Transparent)
      .onClick(() => this.openTarget(false))
  }
  @Builder
  ModeChoice(watch: boolean) {
    Button({ type: ButtonType.Normal }) {
      Text(tr(watch ? "仅观看" : "远程控制")).fontSize(13).fontWeight(600).maxLines(2)
        .maxFontSize(13).minFontSize(11).textAlign(TextAlign.Center)
        .fontColor(this.state.connectViewOnly === watch ? '#143767' : '#FFFFFF')
    }.padding({ left: 5, right: 5 }).height(48).layoutWeight(1).borderRadius(9)
      .backgroundColor(this.state.connectViewOnly === watch ? '#FBFDFF' : '#7D071326')
      .accessibilityText(tr(watch ? "仅观看" : "远程控制")).accessibilitySelected(this.state.connectViewOnly === watch)
      .onClick(() => this.state.connectViewOnly = watch)
  }
  @Builder
  ConnectionCard() {
    Column({ space: 8 }) {
      if (this.viewWidth < 365 || (currentLanguage() !== 0 && currentLanguage() !== 3)) {
        this.ConnectionHeading()
        Row({ space: 5 }) {
          this.ModeChoice(false)
          this.ModeChoice(true)
        }.width('100%')
      } else {
        Row({ space: 5 }) {
          this.ConnectionHeading()
          Blank().width(6)
          this.ModeChoice(false)
          this.ModeChoice(true)
        }.width('100%')
      }
      Row() {
        TextInput({ text: workspaceFormattedId(this.state.remote),
          placeholder: tr("输入对方的 9 位设备码") })
          .type(InputType.Normal).enterKeyType(EnterKeyType.Go).fontSize(16).fontWeight(500).fontColor(MobileTheme.ink)
          .placeholderColor(MobileTheme.secondary).height(50).layoutWeight(1)
          .backgroundColor(Color.Transparent).padding({ left: 14, right: 2 })
          .onChange((value: string) => this.state.remote = workspaceDeviceId(value))
          .onSubmit(() => this.controller?.requestConnection(this.state.remote))
        if (this.state.remote) {
          MobileIconButton({ icon: 'close', iconSize: 16, iconExtent: 44, label: tr("清空输入"),
            buttonFill: '#00000000', color: MobileTheme.secondary, action: () => this.state.remote = '' })
        }
        Button(this.state.server || this.state.remote ? tr("连接") : tr("启用设备码"), { type: ButtonType.Normal })
          .fontSize(15).fontWeight(600).fontColor(Color.White)
          .labelStyle({ maxFontSize: 15, minFontSize: 11, maxLines: 2, overflow: TextOverflow.Ellipsis })
          .height(48).padding({ left: 10, right: 10 }).constraintSize({ minWidth: 64, maxWidth: 110 })
          .margin({ right: 2 }).backgroundColor(MobileTheme.blue).borderRadius(10)
          .onClick(() => this.controller?.requestConnection(this.state.remote))
      }.width('100%').height(52).borderRadius(12).backgroundColor(Color.White)
      if (!this.state.server) {
        Text(tr("未启用设备码")).fontSize(13).fontColor('#E2EDFF').margin({ top: 10 })
          .onClick(() => this.controller?.requestActivation())
      } else if (this.state.signal !== 1) {
        Text(this.state.signalText).fontSize(13).fontColor('#E2EDFF').margin({ top: 10 })
          .onClick(() => this.controller?.reconnect())
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
      .padding({ left: 15, right: 15, top: 8, bottom: 16 })
      .linearGradient({ angle: 112, colors: [['#173E9A', 0], ['#2058D2', 1]] })
      .borderRadius(16).clip(true)
  }
  @Builder
  TargetSheet() {
    Scroll() {
      Column({ space: 16 }) {
        Row() {
          Text(this.state.modal === 'addDevice' ? tr("添加设备") : tr("快速连接"))
            .fontSize(20).fontWeight(700).fontColor(MobileTheme.ink).layoutWeight(1)
          MobileIconButton({ icon: 'close', label: tr("取消"), iconExtent: 44, action: () => this.dismissModal() })
        }.width('100%')
        TextInput({ text: workspaceFormattedId(this.draftTarget), placeholder: tr("输入对方的 9 位设备码") })
          .type(InputType.Normal).fontSize(17).height(52).width('100%').fontColor(MobileTheme.ink)
          .padding({ left: 14, right: 14 }).backgroundColor(Color.White).borderRadius(13)
          .border({ width: 1.5, color: MobileTheme.blue }).defaultFocus(true)
          .onChange((value: string) => this.draftTarget = workspaceDeviceId(value)).onSubmit(() => this.submitTarget())
        Row() {
          Text(tr("远程控制")).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
          Text(tr("仅观看")).fontSize(14).fontColor(MobileTheme.secondary).margin({ right: 8 })
          Toggle({ type: ToggleType.Switch, isOn: this.draftViewOnly }).selectedColor(MobileTheme.blue)
            .onChange((value: boolean) => this.draftViewOnly = value).accessibilityText(tr("仅观看"))
        }.width('100%').constraintSize({ minHeight: 44 })
        MobilePrimaryButton({ label: tr("发起连接"), available: this.draftTarget.trim().length > 0,
          action: () => this.submitTarget() })
      }.width('100%').padding(22)
    }.width(Math.min(480, this.viewWidth)).constraintSize({ maxHeight: this.viewHeight * 0.94 })
      .backgroundColor(Color.White).borderRadius(24).clip(true).scrollBar(BarState.Off)
  }
  private recentActions(id: string): void {
    this.recentId = id;
    this.state.modal = 'recentActions';
  }
  private recentTitle(): string {
    const device = this.state.recent.find((d: RecentDevice) => d.id === this.recentId);
    return device?.alias || device?.name || this.recentId;
  }
  private editRecent(groups: boolean): void {
    const device = this.state.recent.find((d: RecentDevice) => d.id === this.recentId);
    if (!device) { this.dismissModal(); return; }
    this.selectedGroups = device.groups.slice();
    this.recentDraft = groups ? '' : this.recentTitle();
    this.state.modal = groups ? 'recentGroups' : 'recentName';
  }
  private saveRecentEdit(): void {
    const draft = this.recentDraft.trim();
    if (this.state.modal === 'recentName') this.controller?.editRecent(this.recentId, draft);
    else this.controller?.editRecent(this.recentId, undefined, draft ? this.selectedGroups.concat(draft) : this.selectedGroups);
    this.dismissModal();
  }
  private isOnline(device: RecentDevice): boolean {
    return this.controller?.presence.online(device.id, this.controller?.now() ?? 0) ?? false;
  }
  private platformTitle(device: RecentDevice): string {
    if (device.platform === 'macos') return 'macOS';
    if (device.platform === 'windows') return 'Windows';
    if (device.platform === 'linux') return 'Linux';
    return tr("远程电脑");
  }
  private statusTitle(device: RecentDevice): string {
    return this.isOnline(device) ? tr("在线") : tr("离线");
  }
  private visibleRecent(): RecentDevice[] {
    const history = this.section === WorkspaceSection.History;
    const filter = this.state.recentFilter;
    if (history) {
      return this.state.recent.filter((d: RecentDevice) => {
        if (d.historyCleared) return false;
        if (filter !== undefined && !(filter ? d.groups.includes(filter) : d.groups.length === 0)) return false;
        if (this.filterTab === 1) return d.platform === 'windows' || d.platform === 'macos' || d.platform === 'linux';
        if (this.filterTab === 2) return ['android', 'ios', 'harmonyos'].includes(d.platform ?? '');
        return true;
      });
    }
    // 首页首台设备用大卡展示，搜索时把它纳入完整结果，分组仅作用于记录页。
    return this.state.recent.slice(this.searching ? 0 : 1).filter((d: RecentDevice) =>
      (!this.onlineOnly || this.isOnline(d)) && workspaceMatches(this.query, d.id, d.name, d.alias, d.groups));
  }
  private hasHistory(): boolean {
    return this.state.recent.some((d: RecentDevice) => !d.historyCleared);
  }
  private visitDate(device: RecentDevice): string {
    if (!device.connectedAt) return workspaceFormattedId(device.id);
    const date = new Date(device.connectedAt);
    const day = date.toDateString() === new Date().toDateString() ? tr("今天") :
      date.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
    return day + ' ' + String(date.getHours()).padStart(2, '0') + ':' + String(date.getMinutes()).padStart(2, '0');
  }
  private visitLength(device: RecentDevice): string {
    const seconds = device.connectedSeconds;
    if (seconds === undefined) return device.connectedAt ? workspaceFormattedId(device.id) : this.platformTitle(device);
    return String(Math.floor(seconds / 3600)).padStart(2, '0') + ':' +
      String(Math.floor(seconds / 60) % 60).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0');
  }
  private groupFilterLabel(): string {
    return this.state.recentFilter === undefined ? tr("全部设备") : this.state.recentFilter || tr("未分组");
  }
  @Builder
  DeleteGroupMenu() {
    Menu() {
      ForEach(this.state.recentGroups, (name: string) => {
        MenuItem({ content: name }).onClick(() => {
          this.groupDeleteScope = this.controller?.scope() ?? '';
          this.groupToDelete = name;
          this.state.modal = 'deleteGroup';
        })
      }, (name: string) => name)
    }
  }
  @Builder
  RecentFilterMenu() {
    Menu() {
      MenuItem({ content: tr("使用帮助") }).onClick(() => this.state.modal = 'workspaceHelp')
      MenuItem({ content: tr("全部设备") }).selectIcon(true).selected(this.state.recentFilter === undefined)
        .onClick(() => this.state.recentFilter = undefined)
      MenuItem({ content: tr("未分组") }).selectIcon(true).selected(this.state.recentFilter === '')
        .onClick(() => this.state.recentFilter = '')
      ForEach(this.state.recentGroups, (name: string) => {
        MenuItem({ content: name }).selectIcon(true).selected(this.state.recentFilter === name)
          .onClick(() => this.state.recentFilter = name)
      }, (name: string) => name)
      if (this.state.recentGroups.length) {
        MenuItem({ content: tr("删除分组"), builder: () => this.DeleteGroupMenu() })
      }
    }
  }
  private toggleGroup(group: string): void {
    if (!group) { this.selectedGroups = []; this.recentDraft = ''; }
    else if (this.selectedGroups.includes(group)) this.selectedGroups = this.selectedGroups.filter((name: string) => name !== group);
    else this.selectedGroups = this.selectedGroups.concat(group);
  }
  @Builder
  WorkspaceFilters(history: boolean) {
    Row({ space: 15 }) {
      ForEach(history ? [tr("全部"), tr("电脑端"), tr("手机端")] : [tr("全部"), tr("传输中"), tr("已完成")],
        (name: string, index: number) => {
          Column() {
            Text(name).fontSize(13).fontWeight(this.filterTab === index ? 700 : 500)
              .fontColor(this.filterTab === index ? MobileTheme.blue : MobileTheme.secondary)
              .height(41).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
            Row() {}.height(3).width(22).borderRadius(2)
              .backgroundColor(this.filterTab === index ? MobileTheme.blue : Color.Transparent)
          }.height(44).constraintSize({ maxWidth: '30%' }).accessibilityGroup(true)
            .accessibilityText(name).accessibilitySelected(this.filterTab === index)
            .onClick(() => { this.filterTab = index; })
        }, (name: string) => name)
    }.layoutWeight(1).height(48)
  }

  private beginWorkspaceTransfer(): void {
    this.selectSection(WorkspaceSection.Devices);
    this.openTarget(false);
    this.draftViewOnly = false;
  }

  // 页签复用当前会话的文件事件，未通过设备验证时只提供选择设备的入口。
  private visibleTransfer(): boolean {
    return !!this.state.transfer && (this.filterTab === 0 || (this.filterTab === 1 ?
      this.state.ready && this.state.transferProgress >= 0 && this.state.transferProgress < 1 :
      this.state.transferProgress >= 1));
  }

  @Builder
  WorkspaceTransfer() {
    Column() {
      Row({ space: 8 }) {
        this.WorkspaceFilters(false)
        Button({ type: ButtonType.Normal }) {
          Row({ space: 7 }) {
            MobileIcon({ name: 'plus', iconExtent: 17, color: '#FFFFFF' })
            Text(tr("新建传输")).fontSize(13).fontWeight(600).fontColor(Color.White)
              .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
          }
        }.height(42).padding({ left: 13, right: 13 }).constraintSize({ maxWidth: '42%' })
          .borderRadius(9).backgroundColor(MobileTheme.blue).onClick(() => this.beginWorkspaceTransfer())
      }.width('100%').height(48)
      if (this.visibleTransfer()) {
        Row({ space: 12 }) {
          Image($r('app.media.transfer_folder')).width(42).height(42).accessibilityLevel('no')
          Text(this.state.transfer).fontSize(14).fontWeight(600).fontColor(MobileTheme.ink)
            .layoutWeight(1).maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
        }.width('100%').padding(15).backgroundColor(Color.White).borderRadius(18).margin({ top: 16 })
      } else {
        Image($r('app.media.transfer_folder')).width(99).height(99).margin({ top: 78, bottom: 14 }).accessibilityLevel('no')
        Text(this.filterTab === 1 ? tr("目前没有传输任务") : this.filterTab === 2 ? tr("还没有已完成的文件") :
          tr("还没有传输记录")).fontSize(17).fontWeight(600).fontColor(MobileTheme.ink).textAlign(TextAlign.Center)
        Text(tr("在本机与远程电脑之间收发文件")).fontSize(13).fontColor(MobileTheme.secondary)
          .margin({ top: 9, bottom: 22 }).textAlign(TextAlign.Center)
        Button({ type: ButtonType.Normal }) {
          Row({ space: 7 }) {
            MobileIcon({ name: 'transfer', iconExtent: 17, color: MobileTheme.blue })
            Text(tr("选择设备传文件")).fontSize(15).fontWeight(600).fontColor(MobileTheme.blue)
          }
        }.height(46).padding({ left: 19, right: 19 }).backgroundColor(Color.White).borderRadius(12)
          .shadow({ radius: 10, color: '#0C203965', offsetY: 4 }).onClick(() => this.beginWorkspaceTransfer())
      }
    }.width('100%').constraintSize({ maxWidth: 680 })
  }

  @Builder
  DeviceArt(device: RecentDevice, large: boolean = false) {
    // 无桌面预览时仅显示设备图标，避免使用与设备无关的壁纸。
    Stack() {
      Image($r('app.media.workspace_placeholder'))
        .width(large ? 48 : 23).height(large ? 48 : 23).objectFit(ImageFit.Contain).accessibilityLevel('no')
      if (this.state.previews && device.preview) {
        Image(`file://${device.preview}`).objectFit(ImageFit.Cover).width('100%').height('100%')
          .accessibilityLevel('no')
      }
    }.width('100%').height('100%').backgroundColor('#F3F7FE')
  }
  @Builder
  DeviceOptions(device: RecentDevice) {
    Button({ type: ButtonType.Normal }) {
      Row({ space: 3.5 }) {
        ForEach([0, 1, 2], () => { Row() {}.width(3).height(3).borderRadius(1.5).backgroundColor(MobileTheme.secondary) })
      }
    }.width(44).height(48).padding(0).backgroundColor(Color.Transparent)
      .accessibilityText(tr("更多操作")).onClick(() => this.recentActions(device.id))
  }
  @Builder
  FeaturedDevice(device: RecentDevice) {
    Column() {
      Stack({ alignContent: Alignment.TopStart }) {
        this.DeviceArt(device, true)
        Row({ space: 6 }) {
          Row() {}.width(6).height(6).borderRadius(3).backgroundColor(this.isOnline(device) ? '#46FFAF' : '#DFE5F1')
          Text(this.statusTitle(device)).fontWeight(600).fontSize(12).fontColor(Color.White)
        }.padding({ left: 10, right: 10 }).height(27.6).borderRadius(14)
          .backgroundColor('#99082242').margin({ left: 13, top: 11 })
      }.height(workspaceCoverHeight(this.viewWidth)).width('100%').backgroundColor('#D6E6FF')
      Row({ space: 11 }) {
        if (device.platform === 'windows' || device.platform === 'macos') {
          Image(device.platform === 'macos' ? $r('app.media.workspace_mac') : $r('app.media.workspace_win'))
            .width(22).height(22).objectFit(ImageFit.Contain).accessibilityText(this.platformTitle(device))
        } else {
          MobileIcon({ name: 'display', iconExtent: 22 })
        }
        Text(device.alias || device.name || device.id).fontSize(15).fontWeight(600).fontColor(MobileTheme.ink)
          .layoutWeight(1).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        if (device.remember) { MobileIcon({ name: 'key', iconExtent: 13, color: MobileTheme.secondary }).accessibilityText(tr("已保存密码")) }
        this.DeviceOptions(device)
      }.padding({ left: 17, right: 9 }).height(59).width('100%')
    }.width('100%').backgroundColor(Color.White).borderRadius(19).clip(true)
      .shadow({ radius: 12, color: '#0C5281C5', offsetY: 4 })
      .onClick(() => this.controller?.requestConnection(device.id))
      .gesture(LongPressGesture().onAction(() => this.recentActions(device.id)))
  }
  @Builder
  HistoryRow(device: RecentDevice) {
    Row({ space: 12 }) {
      Column({ space: 3 }) {
        Stack() { this.DeviceArt(device) }.width(42).height(26).borderRadius(3).clip(true)
          .border({ width: 0.75, color: MobileTheme.ink })
        Row() {}.width(14).height(2).backgroundColor('#A1AFC3').borderRadius(1)
      }
      Column({ space: 4 }) {
        Text(device.alias || device.name || device.id).fontSize(14).fontWeight(600).fontColor(MobileTheme.ink)
          .width('100%').maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        Text(this.visitDate(device)).fontSize(12).fontColor(MobileTheme.secondary)
          .width('100%').maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        Row({ space: 6 }) {
          if (device.connectedSeconds !== undefined) {
            MobileIcon({ name: 'clock', color: MobileTheme.secondary, iconExtent: 15 })
          }
          Text(this.visitLength(device)).fontSize(12).fontColor(MobileTheme.secondary).maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
        }.width('100%')
      }.layoutWeight(1)
      Button(tr("重新连接"), { type: ButtonType.Normal }).fontSize(12).fontWeight(600)
        .height(36).constraintSize({ minWidth: 76, maxWidth: '40%' }).padding({ left: 12, right: 12 })
        .fontColor(MobileTheme.blue).backgroundColor('#ECF2FF').borderRadius(9)
        .onClick(() => this.controller?.requestConnection(device.id))
    }.width('100%').constraintSize({ minHeight: 90 }).padding({ left: 15, right: 14, top: 8, bottom: 8 })
    .onClick(() => this.recentActions(device.id))
  }
  @Builder
  DeviceRow(device: RecentDevice) {
    Row({ space: 14 }) {
      Column({ space: 3 }) {
        Stack() { this.DeviceArt(device) }.width(46).height(29).borderRadius(3).clip(true).border({ width: 1, color: MobileTheme.ink })
        Row() {}.width(14).height(2).borderRadius(1).backgroundColor('#98ADCC')
      }
      Column({ space: 6 }) {
        Text(device.alias || device.name || device.id).fontSize(15).fontWeight(600).fontColor(MobileTheme.ink)
          .width('100%').maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        Row({ space: 6 }) {
          Row() {}.width(6).height(6).borderRadius(3).backgroundColor(this.isOnline(device) ? '#00BC8F' : '#98ADCC')
          Text(this.statusTitle(device)).fontSize(12).fontWeight(600)
            .fontColor(this.isOnline(device) ? MobileTheme.green : MobileTheme.secondary)
          Divider().vertical(true).height(11).color(MobileTheme.line)
          Text(this.platformTitle(device))
            .fontSize(12).fontColor(MobileTheme.secondary).layoutWeight(1).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
          if (device.remember) { MobileIcon({ name: 'key', iconExtent: 13, color: MobileTheme.secondary }).accessibilityText(tr("已保存密码")) }
        }.width('100%')
      }.layoutWeight(1)
      this.DeviceOptions(device)
    }.width('100%').constraintSize({ minHeight: 71 }).padding({ left: 15, right: 9, top: 8, bottom: 8 })
      .onClick(() => this.controller?.requestConnection(device.id))
      .gesture(LongPressGesture().onAction(() => this.recentActions(device.id)))
  }
  @Builder
  Placeholder(heading: string, detail: string) {
    Column({ space: 9 }) {
      Stack() { MobileIcon({ name: 'display', iconExtent: 25, color: MobileTheme.blue }) }
        .width(48).height(48).backgroundColor('#EBF2FF').borderRadius(14)
      Text(heading).fontSize(16).fontWeight(700).fontColor(MobileTheme.ink).textAlign(TextAlign.Center)
      Text(detail).fontSize(14).lineHeight(21).fontColor(MobileTheme.secondary).textAlign(TextAlign.Center)
    }.width('100%').padding({ top: 24, bottom: 24, left: 18, right: 18 }).borderRadius(15).backgroundColor(Color.White)
  }
  @Builder
  Recent() {
    Column() {
      if (this.section === WorkspaceSection.Devices && !this.searching) {
        Row() {
          Text(tr("最近连接")).fontSize(17).fontWeight(700).fontColor(MobileTheme.ink).layoutWeight(1)
          Button({ type: ButtonType.Normal }) {
            Row({ space: 4 }) {
              Text(tr(this.state.recent.length ? "全部设备" : "体验指南")).fontSize(13).fontColor(MobileTheme.secondary)
              MobileIcon({ name: 'chevron', iconExtent: 13, color: MobileTheme.secondary })
            }
          }.height(44).padding(0).backgroundColor(Color.Transparent).onClick(() => {
            if (!this.state.recent.length) { this.state.modal = 'workspaceHelp'; return; }
            this.state.recentFilter = undefined;
            this.selectSection(WorkspaceSection.Devices);
            this.searching = true;
          })
        }.width('100%').height(44).margin({ bottom: 5 })
        if (this.state.recent.length) {
          this.FeaturedDevice(this.state.recent[0])
        } else {
          this.Placeholder(tr("还没有连接记录"), tr("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。"))
        }
      }
      if (this.section === WorkspaceSection.History || this.searching || this.state.recent.length > 1) {
        Row({ space: 7 }) {
          if (this.section === WorkspaceSection.History) {
            this.WorkspaceFilters(true)
            if (this.state.recentFilter !== undefined) {
              Button(this.groupFilterLabel() + ' ›', { type: ButtonType.Normal }).fontSize(13)
                .fontColor(MobileTheme.secondary).constraintSize({ maxWidth: '38%' }).padding(0).height(44)
                .backgroundColor(Color.Transparent).bindMenu(this.RecentFilterMenu())
            } else {
              Button({ type: ButtonType.Normal }) {
                Row({ space: 5 }) {
                  MobileIcon({ name: 'trash', iconExtent: 16, color: MobileTheme.secondary })
                  Text(tr("清空记录")).fontSize(13).fontWeight(600).fontColor(MobileTheme.secondary).maxLines(1)
                }
              }.padding(0).height(44).backgroundColor(Color.Transparent).enabled(this.hasHistory())
                .onClick(() => {
                  this.clearHistoryScope = this.controller?.scope() ?? '';
                  this.state.modal = 'clearHistory';
                })
            }
          } else {
            Text(this.searching ? tr("全部设备") : tr("其他设备")).fontSize(17).fontWeight(700)
              .fontColor(MobileTheme.ink).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
              .constraintSize({ maxWidth: '50%' })
            Text(String(this.visibleRecent().length)).fontSize(13).fontColor(MobileTheme.secondary)
            Blank()
            Button({ type: ButtonType.Normal }) {
              Row({ space: 6 }) {
                Stack() {
                  if (this.onlineOnly) { MobileIcon({ name: 'check', iconExtent: 14, color: '#FFFFFF' }) }
                }.width(14).height(14).borderRadius(4).border({ width: 1, color: this.onlineOnly ? MobileTheme.blue : '#95A9CC' })
                  .backgroundColor(this.onlineOnly ? MobileTheme.blue : Color.White)
                Text(tr("只看在线")).fontSize(12).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
                  .fontColor(this.onlineOnly ? MobileTheme.blue : MobileTheme.secondary)
              }
            }.height(44).padding(0).constraintSize({ maxWidth: '40%' }).backgroundColor(Color.Transparent)
              .accessibilityChecked(this.onlineOnly).onClick(() => this.onlineOnly = !this.onlineOnly)
          }
        }.height(48).width('100%').margin({ top: this.section === WorkspaceSection.Devices && !this.searching ? 5 : 0 })
        if (this.visibleRecent().length) {
          Column() {
            ForEach(this.visibleRecent(), (device: RecentDevice, index: number) => {
              if (index > 0) { Divider().color(MobileTheme.line).strokeWidth(0.5).width('91%') }
              if (this.section === WorkspaceSection.History) { this.HistoryRow(device) }
              else { this.DeviceRow(device) }
            }, (device: RecentDevice, index: number) => `${index}:${JSON.stringify(device)}:${this.isOnline(device)}:${this.state.previews}`)
          }.width('100%').backgroundColor(Color.White).borderRadius(20).clip(true)
        } else if (!this.hasHistory() && this.section === WorkspaceSection.History) {
          this.Placeholder(tr("还没有连接记录"), tr("成功连接后，这里会显示最近的远程设备。"))
        } else {
          Column({ space: 5 }) {
            Text((this.searching && this.query.length > 0) || (this.section === WorkspaceSection.History && this.filterTab !== 0)
              ? tr("没有匹配的设备") : this.section === WorkspaceSection.History ? tr("该分组暂无近期连接") :
              this.onlineOnly ? tr("没有在线设备") : tr("还没有设备"))
              .fontSize(14).fontColor(MobileTheme.secondary).textAlign(TextAlign.Center).padding(8)
            if (this.query || this.onlineOnly || this.filterTab !== 0 || this.state.recentFilter !== undefined) {
              Button(tr("清除筛选"), { type: ButtonType.Normal })
                .height(44).fontSize(14).fontColor(MobileTheme.blue).backgroundColor(Color.Transparent)
                .onClick(() => {
                  this.query = '';
                  this.onlineOnly = false;
                  this.filterTab = 0;
                  this.state.recentFilter = undefined;
                })
            }
          }.width('100%').padding(16).backgroundColor(Color.White).borderRadius(18)
        }
      }
    }.width('100%')
  }
  @Builder
  WorkspaceHeader() {
    Row() {
      if (this.searching) {
        Row() {
          MobileIcon({ name: 'search', color: MobileTheme.secondary, iconExtent: 20 })
          TextInput({ text: this.query, placeholder: tr("搜索设备") })
            .type(InputType.Normal).fontSize(16).layoutWeight(1).height(46)
            .backgroundColor(Color.Transparent).fontColor(MobileTheme.ink).placeholderColor(MobileTheme.secondary)
            .defaultFocus(true).onChange((value: string) => this.query = value)
          if (this.query) {
            MobileIconButton({ icon: 'close', label: tr("清空输入"), action: () => this.query = '' })
          }
        }.padding({ left: 12 }).layoutWeight(1).height(48).backgroundColor(Color.White).borderRadius(14)
        Button(tr("取消"), { type: ButtonType.Normal }).padding({ left: 12, right: 2 })
          .height(48).fontColor(MobileTheme.blue).backgroundColor(Color.Transparent)
          .onClick(() => this.selectSection(WorkspaceSection.Devices))
      } else {
        Text(this.workspaceTitle()).fontSize(25).fontWeight(700).fontColor(MobileTheme.ink).layoutWeight(1)
          .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        if (this.section === WorkspaceSection.Devices) {
          if (this.viewWidth < 370 || (currentLanguage() !== 0 && currentLanguage() !== 3)) {
            MobileIconButton({ icon: 'person', iconExtent: 44, label: tr(this.account.userId ? "账号中心" : "登录账号"),
              color: MobileTheme.blue, buttonFill: '#00000000', action: () => this.navigate('account') })
          } else {
            Button(tr(this.account.userId ? "账号中心" : "登录账号"), { type: ButtonType.Normal })
              .height(48).padding({ left: 7, right: 7 }).fontSize(14).fontWeight(600).fontColor(MobileTheme.blue)
              .backgroundColor(Color.Transparent).onClick(() => this.navigate('account'))
          }
          MobileIconButton({ icon: 'search', iconExtent: 44, label: tr("搜索设备"), buttonFill: '#00000000',
            action: () => { this.selectSection(WorkspaceSection.Devices); this.searching = true; } })
          MobileIconButton({ icon: 'plus', iconExtent: 44, iconSize: 24, label: tr("添加设备"), buttonFill: '#00000000',
            action: () => this.openTarget(true) })
        } else if (this.section === WorkspaceSection.History) {
          MobileIconButton({ icon: 'help', iconExtent: 44, label: tr("分组"), buttonFill: '#00000000' })
            .bindMenu(this.RecentFilterMenu())
        } else {
          MobileIconButton({ icon: 'help', iconExtent: 44, label: tr("使用帮助"), buttonFill: '#00000000',
            action: () => this.state.modal = 'workspaceHelp' })
        }
      }
    }.width('100%').height(72).padding({ left: workspaceInset, right: workspaceInset })
      .constraintSize({ maxWidth: workspaceMaximumWidth })
  }
  @Builder
  ProfileEntry(icon: string, title: string, page: string, badge: string) {
    Button({ type: ButtonType.Normal }) {
      Row({ space: 15 }) {
        MobileIcon({ name: icon, iconExtent: 21, color: MobileTheme.secondary })
        Text(title).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
        if (badge) {
          Text(badge).fontSize(11).fontWeight(600).fontColor(Color.White).textAlign(TextAlign.Center)
            .padding({ left: 5, right: 5 }).constraintSize({ minWidth: 18 }).height(18)
            .backgroundColor(MobileTheme.red).borderRadius(9)
        }
        MobileIcon({ name: 'chevron', iconExtent: 16, color: MobileTheme.secondary })
      }.width('100%')
    }.padding({ left: 15, right: 15 }).height(54).width('100%').backgroundColor(Color.White)
      .onClick(() => this.navigate(page))
  }
  @Builder
  ProfileGroup(title: string) {
    Text(title).fontSize(14).fontWeight(600).fontColor(MobileTheme.secondary).padding({ top: 8 })
      .height(49).width('100%').maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
  }
  @Builder
  ProfilePreference(title: string, detail: string) {
    Column({ space: 5 }) {
      Text(title).fontSize(14).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
      Text(detail).fontSize(12).fontColor(MobileTheme.secondary).width('100%').maxLines(2)
        .textOverflow({ overflow: TextOverflow.Ellipsis })
    }.layoutWeight(1)
  }
  private defaultQualityTitle(value: number): string {
    return value === 0 ? tr("流畅") : value === 1 ? tr("高清") : value === 2 ? tr("超清") : tr("自动");
  }
  @Builder
  WorkspaceQualityMenu() {
    Menu() {
      ForEach([-1, 0, 1, 2], (value: number) => {
        MenuItem({ content: this.defaultQualityTitle(value) }).selected(value === this.state.defaultQuality)
          .onClick(() => this.controller?.setDefaultQuality(value))
      }, (value: number) => String(value))
    }
  }
  @Builder
  WorkspaceProfile() {
    Column() {
      Button({ type: ButtonType.Normal }) {
        Row({ space: 14 }) {
          Stack() { MobileIcon({ name: 'person', color: MobileTheme.blue, iconExtent: 24 }) }
            .width(48).height(48).borderRadius(24).backgroundColor('#EAF1FF')
          Column({ space: 5 }) {
            Text(this.account.nickname || tr("登录账号")).fontSize(18).fontWeight(700)
              .fontColor(MobileTheme.ink).width('100%').maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
            Text(tr(this.account.userId ? "我的电脑" : "邮箱登录")).fontSize(14)
              .fontColor(MobileTheme.secondary).width('100%')
          }.layoutWeight(1)
          MobileIcon({ name: 'chevron', iconExtent: 16, color: MobileTheme.secondary })
        }.width('100%')
      }.width('100%').padding({ left: 15, right: 15 }).constraintSize({ minHeight: 92 })
        .backgroundColor(Color.White).borderRadius(15).onClick(() => this.navigate('account'))
      this.ProfileGroup(tr("画面与声音"))
      Column() {
        Row({ space: 8 }) {
          this.ProfilePreference(tr("默认画质"), tr("连接远程桌面时使用"))
          Button({ type: ButtonType.Normal }) {
            Row({ space: 5 }) {
              Text(this.defaultQualityTitle(this.state.defaultQuality)).fontSize(13).fontWeight(600).fontColor(MobileTheme.blue)
              MobileIcon({ name: 'qualityMenu', iconExtent: 15, color: MobileTheme.blue })
            }
          }.backgroundColor('#F1F5FF').height(38).constraintSize({ minWidth: 64 }).borderRadius(8)
            .padding({ left: 9, right: 9 }).bindMenu(this.WorkspaceQualityMenu())
        }.width('100%').constraintSize({ minHeight: 73 })
        Divider().color(MobileTheme.line).strokeWidth(0.5)
        Row({ space: 8 }) {
          this.ProfilePreference(tr("远程声音"), tr("播放远程电脑上的声音"))
          Toggle({ type: ToggleType.Switch, isOn: this.state.playRemoteAudio }).selectedColor(MobileTheme.blue)
            .width(42).height(24).accessibilityText(tr("远程声音"))
            .onChange((value: boolean) => this.controller?.setRemoteAudioDefault(value))
        }.width('100%').constraintSize({ minHeight: 73 })
      }.width('100%').padding({ left: 14, right: 14 }).borderRadius(18).backgroundColor(Color.White)
      this.ProfileGroup(tr("关于与数据"))
      Column() {
        this.ProfileEntry('help', tr("体验指南"), 'guide', '')
        Divider().color(MobileTheme.line).width('91%').strokeWidth(0.5)
        this.ProfileEntry('envelope', tr("通知公告"), 'announcements',
          this.state.unread > 0 ? this.state.unread > 99 ? '99+' : String(this.state.unread) : '')
        Divider().color(MobileTheme.line).width('91%').strokeWidth(0.5)
        this.ProfileEntry('settings', tr("设置"), 'settings', this.state.update ? '!' : '')
      }.width('100%').borderRadius(18).clip(true).backgroundColor(Color.White)
      Button({ type: ButtonType.Normal }) {
        Row({ space: 6 }) {
          MobileIcon({ name: 'refresh', color: MobileTheme.secondary, iconExtent: 15 })
          Text(this.state.signalText).fontSize(13).fontColor(this.state.signal === 1 ? MobileTheme.green : MobileTheme.secondary)
            .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        }
      }.padding(0).height(54).backgroundColor(Color.Transparent).onClick(() => this.controller?.reconnect())
    }.width('100%').constraintSize({ maxWidth: 680 })
  }
  @Builder
  WorkspaceTab(tab: WorkspaceSection, label: string, icon: string) {
    Button({ type: ButtonType.Normal }) {
      Column({ space: 5 }) {
        Stack({ alignContent: Alignment.TopEnd }) {
          MobileIcon({ name: icon, iconExtent: 22, color: tab === this.section ? MobileTheme.blue : MobileTheme.secondary })
          if (tab === WorkspaceSection.Profile && (this.state.unread > 0 || this.state.update)) {
            Row() {}.width(7).height(7).borderRadius(3.5).backgroundColor(MobileTheme.red).translate({ x: 5, y: -1 })
          }
        }
        Text(label).fontSize(11).fontWeight(600).fontColor(tab === this.section ? MobileTheme.blue : MobileTheme.secondary)
          .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      }
    }.padding(0).height('100%').layoutWeight(1).backgroundColor(Color.Transparent)
      .accessibilityText(label).accessibilitySelected(this.section === tab).onClick(() => this.selectSection(tab))
  }
  @Builder
  Home() {
    Column() {
      this.WorkspaceHeader()
      Scroll(this.homeScroller) {
        Column() {
          if (this.section === WorkspaceSection.Devices || this.section === WorkspaceSection.History) {
            if (this.section === WorkspaceSection.Devices && !this.searching && this.viewWidth >= workspaceWideWidth) {
              Row({ space: 24 }) {
                Column() { this.ConnectionCard() }.width(330)
                Column() { this.Recent() }.layoutWeight(1)
              }.alignItems(VerticalAlign.Top).width('100%')
            } else {
              Column({ space: 10 }) {
                if (this.section === WorkspaceSection.Devices && !this.searching) { this.ConnectionCard() }
                this.Recent()
              }.width('100%')
            }
          } else if (this.section === WorkspaceSection.Transfer) {
            this.WorkspaceTransfer()
          } else {
            this.WorkspaceProfile()
          }
        }.width('100%').constraintSize({ maxWidth: workspaceMaximumWidth })
          .padding({ left: workspaceInset, right: workspaceInset, bottom: 24 })
      }.layoutWeight(1).width('100%').align(Alignment.Top).scrollBar(BarState.Off)
      if (this.viewHeight >= 232) {
        Row() {
          this.WorkspaceTab(WorkspaceSection.Devices, tr("设备"), 'display')
          this.WorkspaceTab(WorkspaceSection.Transfer, tr("传输"), 'transfer')
          this.WorkspaceTab(WorkspaceSection.History, tr("记录"), 'history')
          this.WorkspaceTab(WorkspaceSection.Profile, tr("我的"), 'person')
        }.width('100%').height(64).padding({ left: 8, right: 8 }).backgroundColor(Color.White)
          .border({ width: { top: 0.5 }, color: MobileTheme.line })
      }
    }.width('100%').height('100%').backgroundColor(MobileTheme.background)
  }
  @Builder
  PreviewRow() {
    Row({ space: 12 }) {
      Text(tr("保存远程画面预览")).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
      Toggle({ type: ToggleType.Switch, isOn: this.previewToggle }).selectedColor(MobileTheme.green)
        .onChange((value: boolean) => {
          this.previewToggle = value;
          if (value && !this.state.previews) this.state.modal = 'previews';
          else if (!value) this.controller?.setPreviews(false);
        }).accessibilityText(tr("保存远程画面预览"))
    }.constraintSize({ minHeight: 52 }).padding({ left: 16, right: 16, top: 8, bottom: 8 }).width('100%')
  }
  private qualityLabels(): string[] {
    return [tr("低"), tr("中"), tr("高")].map((label: string, index: number) =>
      index === this.state.recommendedQuality ? tr("{0}（推荐）", [label]) : label);
  }
  @Builder
  SettingsToggle(title: string, value: boolean, help: string, changed: (value: boolean) => void) {
    Row() {
      Text(title).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
      Toggle({ type: ToggleType.Switch, isOn: value }).selectedColor(MobileTheme.green)
        .onChange(changed).accessibilityText(title).accessibilityDescription(help)
    }.width('100%').constraintSize({ minHeight: 44 })
      .gesture(LongPressGesture().onAction(() => { if (help) this.controller?.toast(help); }))
  }
  private profileLabel(device?: RecentDevice): string {
    if (!device) return tr("全局默认设置");
    const name = device.alias || device.name;
    return name && name !== device.id ? name + ' · ' + workspaceFormattedId(device.id) : workspaceFormattedId(device.id);
  }
  @Builder
  ProfileMenu() {
    Menu() {
      MenuItem({ content: tr("全局默认设置") }).selectIcon(true).selected(!this.state.profileDevice)
        .onClick(() => { this.controller?.selectProfile(''); })
      ForEach(this.state.recent, (device: RecentDevice) => {
        MenuItem({ content: this.profileLabel(device) }).selectIcon(true).selected(this.state.profileDevice === device.id)
          .onClick(() => { this.controller?.selectProfile(device.id); })
      }, (device: RecentDevice) => device.id)
    }
  }
  @Builder
  Settings() {
    Column() {
      this.SectionTitle(tr("会话设置"))
      Column() {
        Button(this.profileLabel(this.state.recent.find((d: RecentDevice) => d.id === this.state.profileDevice)) + ' ▾',
          { type: ButtonType.Normal }).width('100%').constraintSize({ minHeight: 44 })
          .fontSize(16).fontColor(MobileTheme.blue).backgroundColor(Color.Transparent).bindMenu(this.ProfileMenu())
        if (this.state.profileDevice) {
          this.Rule()
          this.SettingsToggle(tr("使用设备专属设置"), this.state.devicePreferencesEnabled, '',
            (value: boolean) => this.controller?.setDevicePreferencesEnabled(value))
        }
      }.padding(12).width('100%').backgroundColor(Color.White).borderRadius(26).border({ width: 0.5, color: MobileTheme.line })
      if (!this.state.profileDevice || this.state.devicePreferencesEnabled) { this.SessionSettings() }
      if (!this.state.profileDevice) { this.ApplicationSettings() }
    }.width('100%')
  }
  @Builder
  SessionSettings() {
    Column() {
      this.SectionTitle(tr("鼠标控制"))
      Column() {
        Text(tr("控制模式")).fontSize(14).fontColor(MobileTheme.ink).width('100%').margin({ bottom: 4 })
        MobileSegment({ labels: [tr("相对位置"), tr("绝对位置")], selection: this.state.relative ? 0 : 1,
          changed: (i: number) => this.controller?.setRelative(i === 0) })
        this.Footer(tr("单指轻点左击，滑动移动光标，长按后拖动。双指轻点右击，滑动滚动，捏合缩放。放大后三指平移画面。"))
        Text(tr("虚拟鼠标")).fontSize(14).fontColor(MobileTheme.ink).width('100%').margin({ top: 12, bottom: 4 })
        MobileSegment({ labels: [tr("显示"), tr("隐藏")], selection: this.state.virtualMouseVisible ? 0 : 1,
          changed: (i: number) => this.controller?.setVirtualMouseVisible(i === 0) })
        this.SettingsToggle(tr("固定虚拟鼠标指针"), this.state.fixedMousePointer, '',
          (value: boolean) => this.controller?.setFixedMousePointer(value))
        this.SettingsToggle(tr("游戏模式"), this.state.gameMode, '', (value: boolean) => this.controller?.setGameMode(value))
        this.SettingsToggle(tr("原生触控"), this.state.nativeTouch, '', (value: boolean) => this.controller?.setNativeTouch(value))
      }.padding(12).width('100%').backgroundColor(Color.White).borderRadius(26).border({ width: 0.5, color: MobileTheme.line })
      Column() {
        this.SectionTitle(tr("光标贴边时画面行为"))
      }.width('100%').accessibilityGroup(true).accessibilityDescription(tr("双指滚动远程页面。放大后可用三指拖动画面。"))
        .gesture(LongPressGesture().onAction(() => this.controller?.toast(tr("双指滚动远程页面。放大后可用三指拖动画面。"))))
      Column() {
        TabSegmentButtonV2({
          items: new SegmentButtonV2Items([{ text: tr("自动平移") }, { text: tr("保持原位") }]),
          selectedIndex: this.state.fixedPicture ? 1 : 0,
          $selectedIndex: (index: number) => this.controller?.setFixedPicture(index === 1),
          buttonMinHeight: LengthMetrics.vp(32), itemMinHeight: LengthMetrics.vp(28), buttonPadding: LengthMetrics.vp(2),
          buttonBorderRadius: LengthMetrics.vp(9), itemBorderRadius: LengthMetrics.vp(7),
          buttonBackgroundColor: ColorMetrics.resourceColor('#E9E9EE'), itemSelectedBackgroundColor: ColorMetrics.resourceColor(Color.White),
          itemFontSize: LengthMetrics.fp(12), itemSelectedFontSize: LengthMetrics.fp(12),
          itemFontColor: ColorMetrics.resourceColor(MobileTheme.ink), itemSelectedFontColor: ColorMetrics.resourceColor(MobileTheme.ink)
        }).width('100%')
      }.padding(12).width('100%').backgroundColor(Color.White).borderRadius(26).border({ width: 0.5, color: MobileTheme.line })
      this.SectionTitle(tr("画面偏好"))
      Column() {
        Text(tr("偏好模式")).fontSize(14).fontColor(MobileTheme.ink).width('100%').margin({ bottom: 4 })
        MobileSegment({ labels: [tr("帧率优先"), tr("画质优先"), tr("平衡")], selection: this.state.videoPreference,
          changed: (i: number) => this.controller?.setPreference(i) })
        Text(tr("画面质量")).fontSize(14).fontColor(MobileTheme.ink).width('100%').margin({ top: 12, bottom: 4 })
        MobileSegment({ labels: this.qualityLabels(), selection: this.state.defaultQuality >= 0 ? this.state.defaultQuality : this.state.recommendedQuality,
          changed: (i: number) => this.controller?.setDefaultQuality(i) })
        Text(tr("画面采集帧率")).fontSize(14).fontColor(MobileTheme.ink).width('100%').margin({ top: 12, bottom: 4 })
        MobileSegment({ labels: videoFrameRates.map((rate: number) => rate + ' fps'), selection: videoFrameRates.indexOf(this.state.defaultRate),
          changed: (i: number) => this.controller?.setDefaultRate(videoFrameRates[i]) })
      }.padding(12).width('100%').backgroundColor(Color.White).borderRadius(26).border({ width: 0.5, color: MobileTheme.line })
      this.SectionTitle(tr("屏幕方向"))
      Column() {
        this.SettingsToggle(tr("自动旋转屏幕"), this.state.autoRotate,
          tr("手机全屏会话中，开启后跟随手机方向，关闭后保持横屏。"),
          (value: boolean) => this.controller?.setAutoRotate(value))
      }.padding({ left: 16, right: 16, top: 4, bottom: 4 }).width('100%').backgroundColor(Color.White)
        .borderRadius(26).border({ width: 0.5, color: MobileTheme.line })
    }.width('100%')
  }
  @Builder
  ServerField(label: string, value: string, hint: string, type: InputType, changed: (value: string) => void) {
    Column({ space: 6 }) {
      Text(label).fontSize(14).fontColor(MobileTheme.ink).width('100%').textAlign(TextAlign.Start)
      TextInput({ text: value, placeholder: hint }).type(type).fontSize(17).height(48).width('100%')
        .padding({ left: 14, right: 14 }).borderRadius(12).backgroundColor(MobileTheme.background)
        .accessibilityText(label).onChange(changed)
    }.width('100%')
  }
  @Builder
  ServerSettings() {
    Column() {
      this.SettingsToggle(tr("强制中继连接"), this.state.forceRelay, '',
        (value: boolean) => this.controller?.setForceRelay(value))
      this.Rule()
      this.SettingsRowButton({
        label: tr("设置连接服务"), detail: !this.codeEnabled ? tr("未启用设备码") : this.customServer ? tr("自定义") : tr("千里目"), expanded: this.serverExpanded,
        action: () => { if (this.serverExpanded) this.saveServer(); else this.serverExpanded = true; }
      })
      if (this.serverExpanded) {
        this.Rule()
        Column() {
          Row({ space: 12 }) {
            Text(tr("启用设备码")).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
            Toggle({ type: ToggleType.Switch, isOn: this.codeEnabled }).selectedColor(MobileTheme.green)
              .margin(0).onChange((value: boolean) => {
                this.codeEnabled = value;
                if (value && !this.controller?.preset()) this.customServer = true;
              }).accessibilityText(tr("启用设备码"))
          }.constraintSize({ minHeight: 48 }).width('100%')
          if (this.codeEnabled && this.controller?.preset()) {
            Row({ space: 12 }) {
              Text(tr("使用自定义服务器")).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1)
              Toggle({ type: ToggleType.Switch, isOn: this.customServer }).selectedColor(MobileTheme.green)
                .margin(0).onChange((value: boolean) => {
                  this.customServer = value;
                  if (value && this.editingServer + ':' + this.editingPort === this.controller?.preset()) {
                    this.editingServer = ''; this.editingPort = '9099';
                  }
                }).accessibilityText(tr("使用自定义服务器"))
            }.constraintSize({ minHeight: 48 }).width('100%')
          }
          Column({ space: 12 }) {
            if (this.codeEnabled && this.customServer) {
              this.ServerField(tr("服务器地址"), this.editingServer, 'server.example.com', InputType.Normal,
                (value: string) => this.editingServer = value)
              this.ServerField(tr("服务器端口"), this.editingPort, '9099', InputType.Number,
                (value: string) => this.editingPort = value)
            }
            Row({ space: 12 }) {
              Text(tr("远控数据也使用代理")).layoutWeight(1)
              Toggle({ type: ToggleType.Switch, isOn: this.proxyRemoteSession })
                .onChange((value: boolean) => { this.proxyRemoteSession = value; }).accessibilityText(tr("远控数据也使用代理"))
            }.width('100%')
            this.ServerField(tr("网络代理"), this.editingProxy, 'proxy:8080', InputType.Normal,
              (value: string) => this.editingProxy = value)
          }.width('100%')
          Text(tr("留空时直接连接。")).fontSize(13).fontColor(MobileTheme.secondary)
            .width('100%').textAlign(TextAlign.Start).margin({ top: 6 })
        }.width('100%').padding({ left: 16, right: 16, bottom: 12 })
        this.Rule()
        this.Action(tr("完成"), () => { this.saveServer(); })
      }
    }.width('100%').backgroundColor(Color.White).borderRadius(26).clip(true)
      .border({ width: 0.5, color: MobileTheme.line }).margin({ top: 28 })
  }
  @Builder
  ApplicationSettings() {
    Column() {
      Column() {
        this.SettingsToggle(tr("切换应用时进入画中画"), this.state.autoPictureInPicture, '',
          (value: boolean) => this.controller?.setAutoPictureInPicture(value))
      }.padding({ left: 16, right: 16, top: 4, bottom: 4 }).width('100%').backgroundColor(Color.White)
        .borderRadius(26).border({ width: 0.5, color: MobileTheme.line }).margin({ top: 28 })
      this.ServerSettings()
      Text(this.state.identity ? tr("本机设备码  {0}", [String(workspaceFormattedId(this.state.identity))]) : this.state.signalText).fontSize(12).fontColor(MobileTheme.secondary)
        .textAlign(TextAlign.Center).padding({ left: 16, right: 16, top: 12 }).width('100%').copyOption(CopyOptions.LocalDevice)
      Text(tr("本设备仅作为控制端使用，无访问密码")).fontSize(12).fontColor(MobileTheme.secondary)
        .textAlign(TextAlign.Center).padding({ left: 16, right: 16, top: 4, bottom: 16 }).width('100%')
      this.SectionTitle(tr("本机配对信息"))
      Column() {
        this.SettingRow(tr("查看指纹"), '', () => this.controller?.pairingInfo(false))
        if (this.state.trustFingerprint) {
          Text(this.state.trustFingerprint).fontSize(14).fontFamily('monospace').fontColor(MobileTheme.secondary)
            .padding(16).width('100%').copyOption(CopyOptions.LocalDevice)
        }
        this.Rule()
        this.SettingRow(tr("复制配对信息"), '', () => this.controller?.pairingInfo(true))
      }.width('100%').backgroundColor(Color.White).borderRadius(26).clip(true).border({ width: 0.5, color: MobileTheme.line })
      Text(tr("将配对信息添加到被控端的可信设备列表，并核对指纹。"))
        .fontSize(12).fontColor(MobileTheme.secondary).width('100%').padding({ left: 16, right: 16, top: 8, bottom: 12 })
      this.SectionTitle(tr("隐私"))
      Column() {
        this.SettingRow(tr("隐私与授权"), this.state.consent ? tr("已授权") : tr("未授权"), () => this.navigate('privacy'))
        this.Rule()
        this.PreviewRow()
        this.Rule()
        Button({ type: ButtonType.Normal }) { Text(tr("清除预览图")).fontSize(16).fontColor(MobileTheme.red).width('100%').textAlign(TextAlign.Start) }
          .height(48).width('100%').padding({ left: 16 }).backgroundColor(Color.White)
          .onClick(() => this.state.modal = 'clearPreviews')
      }.width('100%').backgroundColor(Color.White).borderRadius(26).clip(true).border({ width: 0.5, color: MobileTheme.line })
      Column() { this.SettingRow(tr("关于"), this.state.update ? tr("新版本 ●") : '', () => this.navigate('about')) }
        .width('100%').backgroundColor(Color.White).borderRadius(26).clip(true).border({ width: 0.5, color: MobileTheme.line }).margin({ top: 28 })
    }.width('100%')
  }
  @Builder
  Privacy() {
    Column() {
      Column() {
        this.ValueRow(tr("授权状态"), this.state.consent ? tr("已授权") : tr("未授权"))
        this.Rule()
        this.SettingRow(tr("隐私政策"), '', () => this.controller?.document('PRIVACY.md', tr("隐私政策"), 'privacy'))
      }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
      this.Footer(tr("设备身份及选择保存的访问密码加密保存在本机。画面预览默认关闭，开启后从下一次连接起保存。剪贴板内容在结束会话时清除。离开应用后通过画中画或后台任务保持会话，可随时返回应用断开。"))
      if (this.state.consent) { this.Action(tr("撤回联网授权"), () => this.state.modal = 'revoke', true) }
      else { MobilePrimaryButton({ label: tr("阅读并授权"), action: () => this.state.modal = 'consent' }) }
    }.width('100%')
  }
  @Builder
  About() {
    Column() {
      Column() {
        this.ValueRow(tr("版本"), this.state.version)
        this.SettingRow(tr("复制诊断 ID"), '', () => this.controller?.copyDiagnostics(false))
        this.SettingRow(tr("复制最近故障信息"), '', () => this.controller?.copyDiagnostics(true))
        if (this.state.update) { this.Rule(); this.SettingRow(tr("新版本可用"), `v${this.state.update}`, () => this.controller?.platform.openLink('https://github.com/zoumh001207/qianlimu')) }
        if (this.state.updateStatus) { this.Footer(this.state.updateStatus) }
        if (this.controller?.platform.releaseUrl) {
          this.Rule()
          this.Action(tr("检查更新"), () => this.controller?.checkLocal(true))
        }
      }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
      Column() {
        this.SettingRow(tr("软件许可"), 'GPL-3.0-only', () => this.controller?.document('LICENSE', tr("软件许可")))
        this.Rule()
        this.SettingRow(tr("开源软件权利说明"), '', () => this.controller?.document('OPEN_SOURCE_NOTICE.txt', tr("开源软件权利说明")))
        this.Rule()
        this.SettingRow(tr("开源组件"), '', () => this.navigate('licenses'))
        this.Rule()
        this.SettingRow(tr("源码与构建说明"), '', () => this.navigate('source'))
      }.backgroundColor(Color.White).borderRadius(12).clip(true).width('100%').border({ width: 0.5, color: MobileTheme.line }).margin({ top: 28 })
      this.Footer(tr("许可与版权声明可离线查阅。"))
    }.width('100%')
  }
  @Builder
  Announcements() {
    Column({ space: 12 }) {
      if (!this.state.consent) { Text(tr("同意联网后可查看公告")).fontSize(14); this.Action(tr("查看联网说明"), () => this.state.modal = 'consent') }
      if (this.controller?.inbox.failed) { this.Action(tr("加载失败，点击重试"), () => this.controller?.inbox.refresh()) }
      if (this.controller?.inbox.loading) { LoadingProgress().width(28).height(28) }
      if (this.state.announcementSaveFailed) { Text(tr("已读或删除状态保存失败，请重试")).fontSize(12).fontColor(MobileTheme.red) }
      Row({ space: 8 }) {
        Text(tr("共 {0} 条 · {1} 条未读", [String(this.state.announcementTotal), String(this.state.unread)]))
          .fontSize(13).fontColor(MobileTheme.secondary).layoutWeight(1)
        if (this.state.unread > 0) {
          Button({ type: ButtonType.Normal }) {
            Text(tr("全部已读")).fontSize(14).fontWeight(500).fontColor(MobileTheme.blue).textAlign(TextAlign.End)
          }.constraintSize({ minWidth: 48, maxWidth: '50%', minHeight: 48 }).padding(0).backgroundColor(Color.Transparent)
            .accessibilityText(tr("全部已读")).onClick(() => this.controller?.inbox.markAllRead())
        }
      }.width('100%').constraintSize({ minHeight: 48 }).padding({ left: 16, right: 16 })
      if (!this.state.announcements.length && this.controller?.inbox.loaded && !this.controller?.inbox.loading) { Text(tr("暂无公告")).fontSize(16).fontColor(MobileTheme.secondary).padding(40) }
      ForEach(this.state.announcements, (item: AnnouncementItem) => {
        Column({ space: 8 }) {
          Row({ space: 8 }) { if (!item.read) { Row() {}.width(6).height(6).borderRadius(3).backgroundColor(MobileTheme.blue) } Text(item.title).fontSize(17).fontWeight(600).layoutWeight(1) }.width('100%')
          Text(new Date(item.updated_at * 1000).toLocaleDateString()).fontSize(12).fontColor(MobileTheme.secondary).width('100%')
          Text(item.body).fontSize(13).fontColor(MobileTheme.secondary).maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis }).width('100%')
        }.padding(18).width('100%').backgroundColor(Color.White).borderRadius(18).border({ width: 0.5, color: MobileTheme.line })
          .onClick(() => this.openAnnouncement(item)).gesture(LongPressGesture().onAction(() => { this.state.announcement = item; this.state.modal = 'deleteAnnouncement'; }))
      }, (item: AnnouncementItem) => `${item.id}:${item.revision}:${item.read}`)
      if (this.state.announcementTotal > this.state.announcements.length) { this.Action(tr("加载更多"), () => this.controller?.inbox.more()) }
    }.width('100%')
  }
  private openAccountSite(path: string): void {
    if (!this.state.consent || this.state.page !== 'account') return;
    this.controller?.platform.openLink(accountOrigin + path);
  }
  private resendCaption(): string {
    if (this.account.loading === 'sending') return tr("正在连接…");
    if (this.account.resend > 0) return String(this.account.resend) + ' s';
    return tr(this.account.remaining ? '重新发送' : '获取验证码');
  }
  private mailTime(): string {
    return String(Math.floor(this.account.remaining / 60)).padStart(2, '0') + ':' +
      String(this.account.remaining % 60).padStart(2, '0');
  }
  @Builder
  AccountReminder() {
    if (this.account.message) {
      Text(tr(this.account.message)).fontSize(14).lineHeight(21).fontColor('#B62920').width('100%')
    } else if (this.account.remaining > 0) {
      Text(tr("有效时间") + '  ' + this.mailTime()).fontSize(13).fontColor(MobileTheme.secondary).width('100%')
    }
  }
  @Builder
  AccountAgreement() {
    Row({ space: 7 }) {
      Checkbox({ name: 'accountTerms' }).width(20).height(20).margin(0)
        .select(this.account.agreed).selectedColor(MobileTheme.blue)
        .accessibilityText(tr("我已阅读并同意"))
        .onChange((checked: boolean) => this.controller?.account.agree(checked))
      Text(tr("我已阅读并同意")).fontSize(13).fontColor(MobileTheme.secondary).constraintSize({ minHeight: 44 })
        .onClick(() => this.controller?.account.agree(!this.account.agreed))
    }.constraintSize({ minHeight: 48 })
  }
  @Builder
  PolicyLinks() {
    Row({ space: 10 }) {
      Button(tr("用户协议"), { type: ButtonType.Normal }).fontSize(13).fontColor(MobileTheme.blue)
        .padding(0).height(44).layoutWeight(1).backgroundColor(Color.Transparent)
        .onClick(() => this.openAccountSite('/terms/'))
      Button(tr("隐私政策"), { type: ButtonType.Normal }).fontSize(13).fontColor(MobileTheme.blue)
        .padding(0).height(44).layoutWeight(1).backgroundColor(Color.Transparent)
        .onClick(() => this.openAccountSite('/privacy/'))
    }.width('100%')
  }
  @Builder
  MailForm() {
    Column({ space: 14 }) {
      Row({ space: 13 }) {
        Image($r('app.media.mobile_brand')).width(40).height(40).borderRadius(10).accessibilityLevel('no')
        Text(tr("邮箱登录")).fontSize(24).fontWeight(700).fontColor(MobileTheme.ink).layoutWeight(1)
      }.width('100%').margin({ top: 6 })
      Text(tr("首次登录自动注册。登录后可以查看我的电脑，使用设备码连接无需登录。")).width('100%')
        .fontSize(14).lineHeight(23).fontColor(MobileTheme.secondary).margin({ bottom: 8 })
      Column({ space: 8 }) {
        Text(tr("邮箱地址")).fontSize(14).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
        TextInput({ text: this.account.email, placeholder: tr("邮箱地址或 QQ 号") })
          .type(InputType.Email).fontSize(16).fontColor(MobileTheme.ink).placeholderColor(MobileTheme.secondary)
          .height(52).width('100%').backgroundColor(Color.White).borderRadius(10)
          .border({ width: 1, color: '#C3D4EB' }).enterKeyType(EnterKeyType.Next)
          .accessibilityText(tr("邮箱地址")).onChange((email: string) => this.controller?.account.editEmail(email))
      }.width('100%')
      Column({ space: 8 }) {
        Text(tr("邮箱验证码")).fontSize(14).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
        Row({ space: 10 }) {
          TextInput({ text: this.account.code, placeholder: tr("6 位验证码") })
            .type(InputType.Password).showPasswordIcon(false).enableAutoFill(false)
            .fontSize(16).fontColor(MobileTheme.ink).placeholderColor(MobileTheme.secondary)
            .height(52).layoutWeight(1).backgroundColor(Color.White).borderRadius(10)
            .border({ width: 1, color: '#C3D4EB' }).accessibilityText(tr("邮箱验证码"))
            .onChange((value: string) => { this.controller?.account.editCode(value); })
            .onSubmit(() => this.controller?.account.signIn())
          Button({ type: ButtonType.Normal }) {
            Text(this.resendCaption()).fontWeight(600).fontSize(14).minFontSize(11).maxFontSize(14)
              .maxLines(2).textAlign(TextAlign.Center)
              .fontColor(this.account.resend ? MobileTheme.secondary : MobileTheme.blue)
          }.enabled(!this.account.resend).width('36%').height(52).padding(6).backgroundColor('#E7EFFF')
            .borderRadius(10).onClick(() => this.controller?.account.sendCode())
        }.width('100%')
        this.AccountReminder()
      }.width('100%')
      if (this.viewWidth <= 365 || (currentLanguage() !== 0 && currentLanguage() !== 3)) {
        Column() {
          this.AccountAgreement()
          this.PolicyLinks()
         }.width('100%').alignItems(HorizontalAlign.Start)
      } else {
        Row({ space: 12 }) {
          this.AccountAgreement()
          Column() { this.PolicyLinks() }.layoutWeight(1)
        }.width('100%')
      }
      MobilePrimaryButton({ label: tr(this.account.loading === 'verifying' ? "正在确认登录…" : "登录 / 注册"),
        available: !this.account.loading && !this.account.limited, buttonHeight: 52,
        action: () => this.controller?.account.signIn() })
    }.width('100%').enabled(!this.account.loading).constraintSize({ maxWidth: 540 })
  }
  @Builder
  AccountDetail() {
    Column({ space: 14 }) {
      Row({ space: 14 }) {
        Stack() { MobileIcon({ name: 'person', iconExtent: 24, color: MobileTheme.blue }) }
          .width(48).height(48).backgroundColor('#E7EFFF').borderRadius(24)
        Column({ space: 6 }) {
          Text(this.account.nickname).fontSize(19).fontWeight(700).fontColor(MobileTheme.ink).width('100%')
          Text('ID  ' + this.account.userId).fontSize(13).fontColor(MobileTheme.secondary).width('100%')
        }.layoutWeight(1)
      }.width('100%').padding({ top: 10 })
      Text(tr("已登录千里目。账号登录不会授予远程控制权限。")).fontSize(14).lineHeight(22)
        .fontColor(MobileTheme.secondary).width('100%')
      this.AccountReminder()
      Row() {
        Text(tr("我的电脑")).fontSize(18).fontWeight(700).fontColor(MobileTheme.ink).layoutWeight(1)
        if (this.account.loading) { LoadingProgress().width(18).height(18) }
        Button(tr("刷新"), { type: ButtonType.Normal }).height(46).fontSize(14).fontColor(MobileTheme.blue)
          .backgroundColor(Color.Transparent).enabled(!this.account.loading && !this.account.limited)
          .onClick(() => this.controller?.account.refresh())
      }.width('100%')
      if (this.account.checked && !this.account.devices.length) {
        Text(tr("在目标电脑上用同一账号登录，选择「加入我的电脑」。")).fontSize(14).lineHeight(22)
          .width('100%').padding(18).fontColor(MobileTheme.secondary).backgroundColor(Color.White).borderRadius(14)
      } else if (this.account.devices.length && !this.controller?.canUseAccountDevices()) {
        Text(tr("账号设备仅支持千里目连接服务。请在设置中切换服务后重试。"))
          .fontSize(14).lineHeight(22).width('100%').fontColor(MobileTheme.secondary)
      }
      ForEach(this.account.devices, (device: AccountComputer) => {
        Row({ space: 12 }) {
          MobileIcon({ name: 'display', iconExtent: 22, color: MobileTheme.blue })
          Column({ space: 4 }) {
            Text(device.label).fontSize(16).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
            Row({ space: 6 }) {
              Text(device.platform).fontSize(13).fontColor(MobileTheme.secondary)
              Text(tr(accountStatus(device, this.state.networkTime))).fontSize(13)
                .fontColor(accountStatus(device, this.state.networkTime) === '在线' ? MobileTheme.green : MobileTheme.secondary)
            }.width('100%')
          }.layoutWeight(1)
          if (accountStatus(device, this.state.networkTime) === '在线' && this.controller?.canUseAccountDevices()) {
            Button(tr("连接"), { type: ButtonType.Normal }).height(44).borderRadius(10).fontSize(15)
              .fontColor(MobileTheme.blue).backgroundColor('#EAF1FF')
              .enabled(!this.account.loading && !this.account.limited)
              .onClick(() => { this.showPassword = false; this.controller?.connectComputer(device); })
          }
        }.width('100%').padding(15).backgroundColor(Color.White).borderRadius(12)
      }, (device: AccountComputer) => device.id + device.state + String(device.deadline) + device.label + device.platform)
      Button(tr("在网页管理账号"), { type: ButtonType.Normal }).width('100%').height(48)
        .fontSize(15).fontColor(MobileTheme.blue).backgroundColor(Color.Transparent)
        .onClick(() => this.openAccountSite('/account/#devices'))
      Button(tr("退出登录"), { type: ButtonType.Normal }).fontSize(16).fontColor('#B62920').borderRadius(12)
        .height(50).width('100%').backgroundColor(Color.White).onClick(() => this.controller?.account.signOut())
    }.width('100%').constraintSize({ maxWidth: 540 })
  }
  @Builder
  Content() {
    if (this.state.page === 'account') {
      if (this.account.userId) { this.AccountDetail() } else { this.MailForm() }
    }
    else if (this.state.page === 'settings') { this.Settings() }
    else if (this.state.page === 'privacy') { this.Privacy() }
    else if (this.state.page === 'about') { this.About() }
    else if (this.state.page === 'announcements') { this.Announcements() }
    else if (this.state.page === 'announcement') {
      Column({ space: 16 }) {
        Text(this.state.announcement?.title ?? '').fontSize(24).fontWeight(600).width('100%').copyOption(CopyOptions.LocalDevice)
        if (this.state.announcement && !this.state.announcement.body) {
          if (this.controller?.inbox.loading) { LoadingProgress().width(24).height(24) }
          else if (this.controller?.inbox.connected) {
            this.Action(tr("重试"), () => {
              if (this.state.announcement) this.controller?.inbox.markRead(this.state.announcement)
            })
          }
        }
        Text() {
          ForEach(announcementSpans(this.state.announcement?.body ?? ''), (part: AnnouncementSpan) => {
            if (part.url) {
              Span(part.text).fontColor(MobileTheme.blue).onClick(() => this.controller?.platform.openLink(part.url))
            } else { Span(part.text) }
          })
        }.fontSize(16).lineHeight(25).width('100%').copyOption(CopyOptions.LocalDevice)
        this.Action(tr("删除公告"), () => this.state.modal = 'deleteAnnouncement', true)
      }.width('100%')
    } else if (this.state.page === 'document') {
      if (this.state.documentTitle === tr("隐私政策")) { this.PolicyText(this.state.documentText) }
      else {
      Column({ space: 12 }) {
        ForEach(this.state.documentText.match(/[\s\S]{1,4000}/g) ?? [], (paragraph: string) => {
          Text(paragraph).fontSize(15).lineHeight(24).width('100%').copyOption(CopyOptions.LocalDevice)
        })
      }.width('100%')
      }
    } else if (this.state.page === 'licenses') {
      Column() {
        this.SectionTitle(tr("OpenFEC 告知"))
        Column() { this.Footer(tr("OpenFEC 提供前向纠错能力，遵循 CeCILL-C 1.0 许可。其许可规定了有限保证及责任限制，请阅读组件详情。")) }
          .width('100%').backgroundColor(Color.White).borderRadius(12).border({ width: 0.5, color: MobileTheme.line })
        Column() {
          ForEach(this.licenses, (component: LicenseComponent, index: number) => {
            if (index > 0) { this.Rule() }
            Button({ type: ButtonType.Normal }) {
              Row({ space: 12 }) {
                Column({ space: 4 }) {
                  Text(component.name).fontSize(16).fontColor(MobileTheme.ink).width('100%')
                  Text(component.license).fontSize(12).fontColor(MobileTheme.secondary).width('100%')
                }.layoutWeight(1).alignItems(HorizontalAlign.Start)
                MobileIcon({ name: 'chevron', iconExtent: 16, color: '#B7B7BD' })
              }.width('100%').padding({ left: 16, right: 12, top: 12, bottom: 12 })
            }.width('100%').padding(0).backgroundColor(Color.White).onClick(() => { this.component = component; this.navigate('component'); })
          }, (component: LicenseComponent) => component.id)
        }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line }).margin({ top: 28 })
        this.Footer(tr("各组件遵循所列开源许可证。许可与版权声明可离线查阅，查看源码需要网络连接。"))
      }.width('100%')
    } else if (this.state.page === 'component') {
      Column() {
        Column() {
          this.ValueRow(tr("版本"), this.component?.version ?? '')
          this.Rule()
          this.ValueRow(tr("许可"), this.component?.license ?? '')
          this.Rule()
          this.SettingRow(tr("查看源码"), '', () => this.controller?.platform.openLink(this.component?.sourceURL ?? ''))
        }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
        this.SectionTitle(tr("许可与版权声明"))
        Column() {
          ForEach(this.component?.documents ?? [], (document: LicenseDocument, index: number) => {
            if (index > 0) { this.Rule() }
            this.SettingRow(document.title, '', () => this.controller?.document(document.asset, document.title, 'component'))
          })
        }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
      }.width('100%')
    } else if (this.state.page === 'source') {
      Column() {
        this.SectionTitle(tr("本版本源码与构建说明"))
        Column() {
          this.ValueRow(tr("源码版本"), (this.source?.revision ?? '').substring(0, 12))
          this.Rule()
          this.ValueRow('MiniRTC', (this.source?.miniRTCRevision ?? '').substring(0, 12))
          if (this.source?.isModified) { this.Rule(); this.Footer(tr("开发版本包含尚未发布的修改，以下链接为基础版本源码。")) }
          this.Rule()
          this.SettingRow(tr("查看源码"), '', () => this.controller?.platform.openLink(this.source?.sourceURL ?? ''))
        }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
        this.SectionTitle(tr("构建文档"))
        Column() {
          ForEach(this.source?.buildDocuments ?? [], (document: LicenseDocument, index: number) => {
            if (index > 0) { this.Rule() }
            this.SettingRow(document.title, '', () => this.controller?.document(document.asset, document.title, 'source'))
          })
        }.width('100%').backgroundColor(Color.White).borderRadius(12).clip(true).border({ width: 0.5, color: MobileTheme.line })
      }.width('100%')
    }
  }
  @Builder
  SheetHeader(title: string, subtitle: string = '') {
    Row({ space: 12 }) {
      Column({ space: 5 }) {
        Text(title).fontSize(22).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
        if (subtitle) { Text(subtitle).fontSize(15).fontColor(MobileTheme.secondary).width('100%') }
      }.layoutWeight(1)
      MobileIconButton({ icon: 'close', label: tr("关闭"), iconExtent: 36, iconSize: 20, action: () => this.dismissModal() })
    }.width('100%')
  }
  @Builder
  PasswordSheet() {
    Scroll() {
      Column() {
        Row() {}.width(36).height(5).backgroundColor('#C6C6CB').borderRadius(3).margin({ bottom: 20 })
        this.SheetHeader(tr("连接远程桌面"), tr("设备码  {0}", [String(workspaceFormattedId(this.state.remote))]))
        Row() {
          TextInput({ text: this.state.password, placeholder: tr("访问密码") }).type(this.showPassword ? InputType.Normal : InputType.Password)
            .showPasswordIcon(false).enableAutoFill(false).maxLength(128).fontSize(17).height(50).layoutWeight(1).backgroundColor(Color.Transparent)
            .padding({ left: 14, right: 4 }).onChange((value: string) => this.state.password = value).onSubmit(() => this.controller?.begin(this.state.password))
          MobileIconButton({ icon: this.showPassword ? 'eye_off' : 'eye', label: this.showPassword ? tr("隐藏密码") : tr("显示密码"), iconExtent: 44,
            action: () => this.showPassword = !this.showPassword })
        }.width('100%').backgroundColor(Color.White).borderRadius(10).border({ width: 0.5, color: MobileTheme.line }).margin({ top: 18 })
        if (this.state.notice) {
          this.Action(tr("复制最近故障信息"), () => this.controller?.copyDiagnostics(true))
        }
        if (this.state.notice) { Text(this.state.notice).fontSize(13).fontColor(MobileTheme.red).width('100%').copyOption(CopyOptions.LocalDevice).margin({ top: 8 }) }
        Row({ space: 12 }) {
          Column({ space: 3 }) {
            Text(tr("保存密码")).fontSize(15).fontWeight(600).fontColor(MobileTheme.ink).width('100%')
            Text(tr("密码将加密保存在此设备上")).fontSize(11).fontColor(MobileTheme.secondary).width('100%')
          }.layoutWeight(1)
          Toggle({ type: ToggleType.Switch, isOn: this.state.remember }).selectedColor(MobileTheme.green)
            .onChange((value: boolean) => this.state.remember = value).accessibilityText(tr("保存密码"))
        }.width('100%').margin({ top: 18, bottom: 18 })
        MobilePrimaryButton({ label: tr("连接"), available: this.state.password.length > 0, action: () => this.controller?.begin(this.state.password) })
      }.padding({ left: 22, right: 22, top: 10, bottom: 22 }).width('100%')
    }.width(this.viewWidth < 600 ? '100%' : Math.min(520, this.viewWidth - 48)).constraintSize({ maxHeight: this.viewHeight * 0.92 })
      .backgroundColor(MobileTheme.background).borderRadius(24).scrollBar(BarState.Off)
      .shadow({ radius: 28, color: '#18000000', offsetY: 8 })
      .onAppear(() => { this.showPassword = false; this.section = WorkspaceSection.Devices; })
      .onDisAppear(() => { this.showPassword = false; })
  }
  @Builder
  PolicyText(body: string) {
    Column({ space: 14 }) {
      ForEach(this.policyParagraphs(body), (paragraph: string) => {
        Text(paragraph.replace(/^#+\s*/, '').replace(/\*\*/g, '')).fontSize(paragraph.startsWith('更新日期：') ? 12 : 16)
          .fontWeight(paragraph.startsWith('#') ? 600 : 400).lineHeight(24)
          .fontColor(paragraph.startsWith('更新日期：') ? MobileTheme.secondary : MobileTheme.ink).width('100%').copyOption(CopyOptions.LocalDevice)
      })
    }.width('100%')
  }
  @Builder
  ConsentSheet() {
    Column() {
      Text(tr("隐私政策")).fontSize(17).fontWeight(600).fontColor(MobileTheme.ink).height(56).width('100%').textAlign(TextAlign.Center)
      this.Rule()
      Scroll() {
        Column({ space: 12 }) {
          if (!this.state.privacyAvailable) { Text(tr("隐私政策无法读取，请重新安装应用")).fontSize(14).fontColor(MobileTheme.red) }
          this.PolicyText(this.privacyText)
        }.padding(20).width('100%')
      }.layoutWeight(1).width('100%').align(Alignment.Top).scrollBar(BarState.Off)
      this.Rule()
      Column({ space: 12 }) {
        Row({ space: 8 }) {
          Checkbox({ name: 'consent' }).width(20).height(20).margin(0).select(this.accepted).selectedColor(MobileTheme.blue)
            .onChange((value: boolean) => this.accepted = value).accessibilityText(tr("我已阅读并同意隐私政策"))
          Text(tr("我已阅读并同意《隐私政策》")).fontSize(14).fontColor(MobileTheme.ink).layoutWeight(1).onClick(() => this.accepted = !this.accepted)
        }.width('100%').constraintSize({ minHeight: 44 })
        MobilePrimaryButton({ label: tr("同意并继续"), available: this.accepted && this.state.privacyAvailable, action: () => this.controller?.consent() })
        Button(tr("暂不同意"), { type: ButtonType.Normal }).fontSize(16).fontColor(MobileTheme.secondary).height(44).width('100%')
          .backgroundColor(Color.Transparent).onClick(() => this.dismissModal())
      }.padding({ left: 20, right: 20, top: 12, bottom: 12 }).width('100%')
    }.width(this.viewWidth < 600 ? '100%' : Math.min(640, this.viewWidth - 48)).height(Math.min(760, this.viewHeight * 0.9))
      .backgroundColor(Color.White).borderRadius(20).clip(true)
  }
  private disconnectMessage(): string {
    if (this.state.disconnectLockRequest !== 0) return tr("正在请求锁屏…");
    if (this.state.disconnectLockFailed) return tr("未能确认锁屏，连接已保留。");
    if (this.state.lockOnDisconnect === true) return tr("所有控制端断开后锁屏");
    if (this.state.lockOnDisconnect === false && !this.state.viewOnly && this.state.otherControllersConnected)
      return tr("其他控制端正在使用此设备");
    return tr("断开后将返回首页。");
  }
  @Builder
  DisconnectDialog() {
    Column({ space: 6 }) {
      Text(tr("断开远程连接？")).fontSize(20).fontWeight(600).fontColor(MobileTheme.ink)
      Text(this.disconnectMessage()).fontSize(15).fontColor(MobileTheme.secondary).textAlign(TextAlign.Center)
    }.padding(20).width('100%')
    this.Rule()
    Column() {
      this.Action(tr("断开连接"), () => this.controller?.end(''), true)
      if (this.state.lockOnDisconnect === false && !this.state.viewOnly) {
        this.Rule()
        Button(tr("锁屏并断开"), { type: ButtonType.Normal }).fontSize(16).fontWeight(500)
          .fontColor(MobileTheme.blue).backgroundColor(Color.White).height(48).width('100%')
          .enabled(!this.state.otherControllersConnected).onClick(() => this.controller?.requestDisconnectLock())
      }
      this.Rule()
      this.Action(tr("取消"), () => this.dismissModal())
    }.width('100%').enabled(this.state.disconnectLockRequest === 0)
  }
  @Builder
  DialogBody() {
    if (this.state.modal === 'connecting') {
      Column({ space: 14 }) {
        LoadingProgress().width(34).height(34).color(MobileTheme.blue)
        Text(tr("正在连接")).fontSize(20).fontWeight(600).fontColor(MobileTheme.ink)
        Text(this.state.deliveryStatus === 'checking' ? tr("正在确认设备状态…") : this.state.deliveryStatus === 'received' ? tr("正在建立远程连接") : this.state.signal === 1 ? tr("正在建立安全连接…") : this.state.signalText).fontSize(14).fontColor(MobileTheme.secondary).textAlign(TextAlign.Center).constraintSize({ minHeight: 36 })
      }.padding({ left: 26, right: 26, top: 24, bottom: 20 }).width('100%')
      this.Rule()
      this.Action(tr("取消连接"), () => this.controller?.end(''), true)
    } else if (this.state.modal === 'privacyUnlock') {
      Column({ space: 12 }) {
        Text(tr("隐私屏已被解锁")).fontSize(20).fontWeight(600).fontColor(MobileTheme.ink)
        Text(tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。"))
          .fontSize(14).lineHeight(21).fontColor(MobileTheme.secondary).width('100%')
        if (this.state.privacyFeedback) { Text(this.state.privacyFeedback).fontSize(12).fontColor(MobileTheme.secondary) }
      }.padding(24).width('100%')
      this.Rule()
      Row() {
        Button(tr("确认"), { type: ButtonType.Normal }).fontSize(16).fontColor(MobileTheme.blue).height(50).layoutWeight(1)
          .backgroundColor(Color.White).onClick(() => this.dismissModal())
        Divider().vertical(true).height(50).strokeWidth(0.5).color(MobileTheme.line)
        Button(tr("锁定"), { type: ButtonType.Normal }).fontSize(16).fontWeight(600).fontColor(MobileTheme.blue).height(50).layoutWeight(1)
          .backgroundColor(Color.White).enabled(this.state.privacyCanLock).onClick(() => this.controller?.lockPrivacy())
      }.width('100%')
    } else if (this.state.modal === 'clipboard') {
      Column({ space: 16 }) {
        this.SheetHeader(tr("剪贴板"))
        Text(tr("发送文本后，点击“粘贴到远端”使用。")).fontSize(13).fontColor(MobileTheme.secondary).width('100%')
        TextArea({ text: this.state.clipboardText, placeholder: tr("要发送到远端的文本") }).fontSize(15).height(120).borderRadius(12).barState(BarState.Off)
          .backgroundColor(MobileTheme.background).onChange((value: string) => this.state.clipboardText = value)
        Row({ space: 12 }) {
          Column() {
            Text(tr("从本机粘贴")).fontSize(12)
            PasteButton().onClick((_event: ClickEvent, result: PasteButtonOnClickResult) => {
            if (result === PasteButtonOnClickResult.SUCCESS) this.controller?.pasteLocalClipboard();
            else this.state.clipboardStatus = tr("无法访问剪贴板，请重试。");
            })
          }
          Column() {
            MobilePrimaryButton({ label: tr("发送文本"), available: this.state.ready,
              action: () => this.controller?.clipboard() })
          }.layoutWeight(1)
        }.width('100%')
        Row({ space: 8 }) {
          Column() { this.Action(tr("粘贴到远端"), () => this.controller?.shortcut(86)) }.layoutWeight(1)
          Column() { this.Action(tr("复制到本机"), () => this.controller?.copyRemote()) }.layoutWeight(1)
        }.width('100%')
        if (this.state.clipboardStatus) { this.Footer(this.state.clipboardStatus) }
      }.padding(20).width('100%')
    } else if (this.state.modal === 'displays') {
      Column({ space: 12 }) {
        this.SheetHeader(tr("显示器"))
        if (!this.state.displays.length) { this.Footer(tr("等待远端屏幕信息")) }
        ForEach(this.state.displays, (screen: RemoteDisplay, index: number) => {
          Button({ type: ButtonType.Normal }) {
            Row({ space: 12 }) {
              MobileIcon({ name: 'display', iconExtent: 22, color: index === this.state.selectedDisplay ? MobileTheme.blue : MobileTheme.secondary })
              Text(`${index + 1} · ${screen.name || '显示器'}`).fontSize(16).fontColor(MobileTheme.ink).layoutWeight(1).textAlign(TextAlign.Start)
              if (index === this.state.selectedDisplay) { MobileIcon({ name: 'check', iconExtent: 20, color: MobileTheme.blue }) }
            }.padding(14).width('100%')
          }.width('100%').padding(0).backgroundColor(index === this.state.selectedDisplay ? '#EDF4FC' : MobileTheme.background).borderRadius(12)
            .onClick(() => this.controller?.selectDisplay(index))
        })
      }.padding(20).width('100%')
    } else if (this.state.modal === 'recentActions') {
      Text(this.recentTitle())
        .fontSize(17).fontWeight(600).fontColor(MobileTheme.ink).padding(20).width('100%').textAlign(TextAlign.Center)
      this.Rule()
      this.Action(tr("仅观看"), () => { this.dismissModal(); this.controller?.requestConnection(this.recentId, true); })
      this.Rule()
      this.Action(tr("修改名称"), () => this.editRecent(false))
      this.Rule()
      this.Action(tr("修改分组"), () => this.editRecent(true))
      this.Rule()
      this.Action(tr("删除记录"), () => this.state.modal = 'delete', true)
      this.Rule()
      this.Action(tr("取消"), () => this.dismissModal())
    } else if (this.state.modal === 'disconnect') {
      this.DisconnectDialog()
    } else if (this.state.modal === 'recentGroups' || this.state.modal === 'recentName') {
      Column({ space: 12 }) {
        this.SheetHeader(this.state.modal === 'recentGroups' ? tr("修改分组") : tr("修改名称"), this.recentTitle() + ' · ID ' + this.recentId)
        if (this.state.modal === 'recentGroups') {
          ForEach(['', ...this.state.recentGroups], (group: string) => {
            Button({ type: ButtonType.Normal }) {
              Row({ space: 10 }) {
                Text(group || tr("未分组")).fontSize(15).fontColor(MobileTheme.ink).layoutWeight(1).textAlign(TextAlign.Start)
                if (group ? this.selectedGroups.includes(group) : !this.selectedGroups.length && !this.recentDraft.trim()) {
                  MobileIcon({ name: 'check', iconExtent: 20, color: MobileTheme.blue })
                }
              }.width('100%')
            }.width('100%').height(44).borderRadius(10).backgroundColor(MobileTheme.background).onClick(() => this.toggleGroup(group))
          }, (group: string) => group)
        }
        TextInput({ text: this.recentDraft, placeholder: this.state.modal === 'recentGroups' ? tr("新建分组（可选）") : tr("修改名称") })
          .height(48).onChange((value: string) => this.recentDraft = value)
        MobilePrimaryButton({ label: tr("保存"), action: () => this.saveRecentEdit() })
      }.padding(20).width('100%')
    } else {
      Column({ space: 12 }) {
        Text(this.state.modal === 'enableDeviceCode' ? tr("联网获取设备码") :
          this.state.modal === 'setupService' ? tr("设置连接服务") :
          this.state.modal === 'clearHistory' ? tr("清空记录") :
          this.state.modal === 'workspaceHelp' ? tr("使用帮助") :
          this.state.modal === 'deleteGroup' ? tr("删除分组") + ' · ' + this.groupToDelete :
          this.state.modal === 'notice' ? tr("连接提示") : this.state.modal === 'upgrade' ? tr("升级提示") :
          this.state.modal === 'revoke' ? tr("撤回联网授权？") : this.state.modal === 'previews' ? tr("保存远程画面预览？") : this.state.modal === 'clearPreviews' ? tr("清除预览图？") : this.state.modal === 'deleteAnnouncement' ? tr("删除公告？") : tr("删除记录？"))
          .fontSize(20).fontWeight(600).fontColor(MobileTheme.ink).textAlign(TextAlign.Center).width('100%')
        Text(this.state.modal === 'enableDeviceCode' ? tr("启用后将连接千里目服务。连接电脑仍需对方的访问密码。") :
          this.state.modal === 'setupService' ? tr("请先配置可信的连接服务，再启用设备码。") :
          this.state.modal === 'clearHistory' ? tr("清空此服务器的连接记录？设备、分组和已保存的设置会保留。") :
          this.state.modal === 'workspaceHelp' ? tr("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。") :
          this.state.modal === 'deleteGroup' ? tr("组内设备和连接记录将保留。") :
          this.state.modal === 'notice' || this.state.modal === 'upgrade' ? this.state.notice :
          this.state.modal === 'previews' ? tr("预览可能包含远程设备上的敏感内容。仅保存在本机，从下一次连接起生效，可随时关闭并清除。") :
          this.state.modal === 'clearPreviews' ? tr("将清除此设备保存的所有远程画面预览，保留连接记录和访问密码。") :
          this.state.modal === 'revoke' ? tr("将停止远程连接、关闭画面预览保存并清除已有预览。连接记录和密码会保留，重新连接前需再次授权。") :
          this.state.modal === 'delete' ? tr("同时删除该设备保存的密码和预览。") : tr("此公告将从列表中移除。"))
          .fontSize(14).lineHeight(21).fontColor(MobileTheme.secondary).textAlign(TextAlign.Center).width('100%')
      }.padding(24).width('100%')
      this.Rule()
      if (this.state.modal === 'notice') {
        this.Action(tr("复制最近故障信息"), () => this.controller?.copyDiagnostics(true))
      }
      if (this.state.modal === 'notice' || this.state.modal === 'upgrade' || this.state.modal === 'workspaceHelp') { this.Action(tr("知道了"), () => this.dismissModal()) }
      else {
        Row() {
          Button(tr("取消"), { type: ButtonType.Normal }).fontSize(16).fontColor(MobileTheme.blue).height(50).layoutWeight(1)
            .backgroundColor(Color.White).onClick(() => this.dismissModal())
          Divider().vertical(true).height(50).strokeWidth(0.5).color(MobileTheme.line)
          Button(this.state.modal === 'enableDeviceCode' ? tr("启用设备码") : this.state.modal === 'setupService' ? tr("设置连接服务") :
            this.state.modal === 'previews' ? tr("开启") : this.state.modal === 'revoke' ? tr("撤回授权") : (this.state.modal === 'clearPreviews' || this.state.modal === 'clearHistory') ? tr("清除") : tr("删除"), { type: ButtonType.Normal })
            .fontSize(16).fontWeight(600).fontColor(this.state.modal === 'enableDeviceCode' || this.state.modal === 'setupService' || this.state.modal === 'previews' ? MobileTheme.blue : MobileTheme.red).height(50).layoutWeight(1)
            .backgroundColor(Color.White).onClick(() => this.confirmModal())
        }.width('100%')
      }
    }
  }
  @Builder
  Modal() {
    Stack({ alignContent: this.viewWidth < 600 && (this.state.modal === 'password' || this.state.modal === 'consent' ||
      this.state.modal === 'addDevice' || this.state.modal === 'quickOptions') ? Alignment.Bottom : Alignment.Center }) {
      Column() {}.width('100%').height('100%').backgroundColor(this.state.modal === 'connecting' ? '#14000000' : '#38000000')
        .onClick(() => { if (this.state.modal !== 'consent' && this.state.modal !== 'connecting') this.dismissModal(); })
      if (this.state.modal === 'addDevice' || this.state.modal === 'quickOptions') { this.TargetSheet() }
      else if (this.state.modal === 'password') { this.PasswordSheet() }
      else if (this.state.modal === 'consent') { this.ConsentSheet() }
      else {
        Scroll() { Column() { this.DialogBody() }.width('100%') }
          .width(Math.min(this.state.modal === 'connecting' ? 292 : 420, this.viewWidth - 40)).constraintSize({ maxHeight: this.viewHeight * 0.9 })
          .backgroundColor(Color.White).borderRadius(24).clip(true).scrollBar(BarState.Off).shadow({ radius: 28, color: '#18000000', offsetY: 8 })
      }
    }.width('100%').height('100%').transition(TransitionEffect.OPACITY.animation({ duration: 160 }))
  }
  build() {
    Stack({ alignContent: Alignment.Center }) {
      if (this.state.page === 'session' && this.state.ready) {
        MobileRemoteView({ state: this.state, controller: this.controller }).transition(TransitionEffect.OPACITY.animation({ duration: 200 }))
      } else if (this.state.page === 'home') { this.Home() }
      else {
        Column() {
          Row({ space: 0 }) {
            MobileIconButton({ icon: 'back', label: tr("返回"), iconExtent: 44, iconSize: 22, action: () => this.back() })
            Text(this.title()).fontSize(17).fontWeight(600).fontColor(MobileTheme.ink).layoutWeight(1).textAlign(TextAlign.Center)
              .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
            if (this.state.page === 'announcements') {
              MobileIconButton({ icon: 'refresh', label: tr("刷新公告"), iconExtent: 44, iconSize: 22, action: () => this.controller?.inbox.refresh() })
            } else { Blank().width(44) }
          }.width('100%').constraintSize({ maxWidth: 720 }).height(56).padding({ left: 12, right: 12 })
          if (this.state.page === 'announcements') {
            Refresh({ refreshing: this.refreshing }) {
              Scroll() { Column() { this.Content() }.width('100%').constraintSize({ maxWidth: 720 }).padding({ left: 20, right: 20, top: 16, bottom: 28 }) }
                .width('100%').height('100%').align(Alignment.Top).scrollBar(BarState.Off)
            }.layoutWeight(1).width('100%').onRefreshing(() => { this.controller?.inbox.refresh(); this.refreshing = false; })
          } else {
            Scroll() { Column() { this.Content() }.width('100%').constraintSize({ maxWidth: 720 }).padding({ left: 20, right: 20, top: 16, bottom: 28 }) }
              .layoutWeight(1).width('100%').align(Alignment.Top).scrollBar(BarState.Off)
          }
        }.width('100%').height('100%').transition(TransitionEffect.asymmetric(TransitionEffect.move(TransitionEdge.END), TransitionEffect.move(TransitionEdge.END)).animation({ duration: 200 }))
      }
      if (this.state.modal) { this.Modal() }
    }.width('100%').height('100%').backgroundColor(MobileTheme.background)
      .onAreaChange((_old: Area, next: Area) => { this.viewWidth = Number(next.width); this.viewHeight = Number(next.height); })
  }
}
