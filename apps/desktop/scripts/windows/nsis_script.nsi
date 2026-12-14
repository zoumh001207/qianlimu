; Set search path
!addincludedir "${__FILEDIR__}"
!addplugindir /x86-unicode "${__FILEDIR__}"
!define /ifndef TARGET_ARCH x64
!define /ifndef APP_BUILD_DIR "..\..\..\..\build\windows\${TARGET_ARCH}\release"
!ifndef SERVICE_BUILD_ID
    !error "Package the installer with pkg.ps1 to supply the expected service build."
!endif

; Installer initial constants
!define PRODUCT_NAME "千里目远程桌面"
!define PRODUCT_VERSION "${VERSION}"
!define PRODUCT_VERSION_NUMERIC "${VERSION_NUMERIC}"
!define PRODUCT_PUBLISHER "QianLiMu"
!define PRODUCT_WEB_SITE "https://github.com/zoumh001207/qianlimu"
!define APP_NAME "QianLiMu"
!define UNINSTALL_REG_KEY "QianLiMu"
!define UNLOCK_CLSID "{12D4543E-722D-477F-BC2C-B111F9EFCE02}"
!define UNLOCK_PROVIDER "Software\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\${UNLOCK_CLSID}"
!define UNLOCK_COM "Software\Classes\CLSID\${UNLOCK_CLSID}"
!define PRODUCT_SERVICE_NAME "QianLiMuService"
!define REPAIR_FILENAME "Repair-QianLiMu-Service.cmd"
!define REPAIR_SHORTCUT "千里目 服务修复.lnk"

; Installer icon path
!define MUI_ICON "${__FILEDIR__}\..\..\resources\windows\crossdesk.ico"

; Compression settings
SetCompressor /FINAL lzma

; Request admin privileges (needed to write HKLM)
RequestExecutionLevel admin

; ------ MUI Modern UI Definition ------
!include "MUI.nsh"
!include "nsDialogs.nsh"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TEXT "安装程序将安装千里目远程桌面，并准备 Amyuni 虚拟显示驱动和 VB-Audio 的 VB-CABLE 虚拟声卡。已有驱动将直接复用。$\r$\n$\r$\nVB-CABLE 是捐赠软件，欢迎在 www.vb-cable.com 支持作者或购买许可。"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES

; Add run-after-install option
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Run ${PRODUCT_NAME}"
!define MUI_FINISHPAGE_RUN_FUNCTION LaunchApp
!define MUI_FINISHPAGE_NOREBOOTSUPPORT

!insertmacro MUI_PAGE_FINISH
UninstPage custom un.DataPage un.LeaveDataPage
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"
!insertmacro MUI_RESERVEFILE_INSTALLOPTIONS
; ------ End of MUI Definition ------

; Include LogicLib for process handling
!include "LogicLib.nsh"
!include "WinVer.nsh"
!include "x64.nsh"
!include "FileFunc.nsh"
Var UpdateMode
Var DriverSetupResult
Var UnattendedBeforeInstall
Var InstallFailureCode
Var PurgeCheckbox
Var PurgeLocalData

Function .onInit
    StrCpy $InstallFailureCode 1
    ${IfNot} ${AtLeastWin10}
        MessageBox MB_ICONSTOP|MB_OK "QianLiMu 需要 Windows 10 或更高版本。" /SD IDOK
        SetErrorLevel 1
        Abort
    ${EndIf}
    !if "${TARGET_ARCH}" == "x64"
        ${IfNot} ${RunningX64}
            MessageBox MB_ICONSTOP|MB_OK "For 32-bit Windows, use the QianLiMu x86 installer." /SD IDOK
            SetErrorLevel 1
            Abort
        ${EndIf}
    !endif
    ${GetParameters} $0
    ClearErrors
    ${GetOptions} $0 "/CROSSDESK_UPDATE" $1
    StrCpy $UpdateMode 0
    ${IfNot} ${Errors}
        StrCpy $UpdateMode 1
    ${EndIf}
FunctionEnd

Name "${PRODUCT_NAME} ${PRODUCT_VERSION}"
OutFile "qianlimu-win-${TARGET_ARCH}-${PRODUCT_VERSION}.exe"
VIProductVersion "${PRODUCT_VERSION_NUMERIC}"
VIAddVersionKey /LANG=2052 "CompanyName" "QianLiMu"
VIAddVersionKey /LANG=2052 "FileDescription" "QianLiMu Installer"
VIAddVersionKey /LANG=2052 "FileVersion" "${PRODUCT_VERSION}"
VIAddVersionKey /LANG=2052 "LegalCopyright" "Copyright (C) CrossDesk contributors"
VIAddVersionKey /LANG=2052 "OriginalFilename" "qianlimu-win-${TARGET_ARCH}-${PRODUCT_VERSION}.exe"
VIAddVersionKey /LANG=2052 "ProductName" "${PRODUCT_NAME}"
VIAddVersionKey /LANG=2052 "ProductVersion" "${PRODUCT_VERSION}"
!if "${TARGET_ARCH}" == "x64"
    InstallDir "$PROGRAMFILES64\QianLiMu"
!else
    InstallDir "$PROGRAMFILES\QianLiMu"
!endif
InstallDirRegKey HKCU "Software\${APP_NAME}" "InstallDir"
ShowInstDetails show

Section "MainSection"
    ; The updater has already coordinated shutdown. Never kill unrelated
    ; instances by name during an unattended upgrade.
    ${If} $UpdateMode = 1
        Goto installApp
    ${EndIf}
    ; 检查千里目是否正在运行。
    StrCpy $1 "QianLiMu.exe"
    
    nsProcess::_FindProcess "$1"
    Pop $R0
    ${If} $R0 = 0  ;
        MessageBox MB_ICONQUESTION|MB_YESNO "QianLiMu is running. Do you want to close it and continue the installation?" IDYES closeApp IDNO cancelInstall
    ${Else}
        Goto installApp
    ${EndIf}

closeApp:
    nsProcess::_KillProcess "$1"
    Pop $R0
    Sleep 500
    Goto installApp

cancelInstall:
    SetDetailsPrint both
    MessageBox MB_ICONEXCLAMATION|MB_OK "Installation has been aborted."
    Abort

installApp:
    ${If} ${RunningX64}
        SetRegView 64
    ${EndIf}
    ReadRegDWORD $UnattendedBeforeInstall HKLM "Software\QianLiMu\Unattended" "Enabled"
    SetRegView 32
    Call StopInstalledService

    SetOutPath "$INSTDIR"
    ; The signed release determines file versions, not filesystem timestamps.
    SetOverwrite on

    ; Main application executable path
    File /oname=QianLiMu.exe "${APP_BUILD_DIR}\QianLiMu.exe"
    File "${APP_BUILD_DIR}\qianlimu_updater.exe"
    ; Bundle service-side binaries required by the Windows service flow
    File "${APP_BUILD_DIR}\qianlimu_service.exe"
    File "${APP_BUILD_DIR}\qianlimu_session_helper.exe"
    ; Publish the repair entry before service registration or verification can fail.
    File "/oname=${REPAIR_FILENAME}" "${REPAIR_SCRIPT}"
    SetShellVarContext all
    CreateShortCut "$SMPROGRAMS\${REPAIR_SHORTCUT}" "$INSTDIR\${REPAIR_FILENAME}" "" "$INSTDIR\QianLiMu.exe"
    SetShellVarContext current
    File "${APP_BUILD_DIR}\qianlimu_privacy_cursor_helper.exe"
    File "${APP_BUILD_DIR}\qianlimu_privacy_window.dll"
    ; Require the Slint runtime so an incomplete build cannot be packaged.
    File "${APP_BUILD_DIR}\slint_cpp.dll"
    ; Bundle the remaining runtime DLLs from the release output directory
    File /x qianlimu_unlock.dll /x qianlimu_privacy_window.dll /x slint_cpp.dll "${APP_BUILD_DIR}\*.dll"
    ; Amyuni usbmmidd_v2 virtual display driver for headless hosts. xmake
    ; copies apps\desktop\resources\windows\usbmmidd_v2 into the release
    ; output directory after building crossdesk; its License.txt ships with it.
    File /r "${APP_BUILD_DIR}\usbmmidd_v2"
    File "${APP_BUILD_DIR}\VBCABLE_Driver_Pack46.zip"


    ; LogonUI loads this DLL as SYSTEM. Always use the native, protected
    ; system directory even when the user chooses a custom application folder.
    !if "${TARGET_ARCH}" == "x64"
        SetRegView 64
        ${DisableX64FSRedirection}
    !else
        ${IfNot} ${RunningX64}
    !endif
        SetOutPath "$SYSDIR"
        File "${APP_BUILD_DIR}\qianlimu_unlock.dll"
        WriteRegStr HKLM "${UNLOCK_COM}\InprocServer32" "" "$SYSDIR\qianlimu_unlock.dll"
        WriteRegStr HKLM "${UNLOCK_COM}\InprocServer32" "ThreadingModel" "Apartment"
        WriteRegStr HKLM "${UNLOCK_PROVIDER}" "" "QianLiMu"
        SetOutPath "$INSTDIR"
    !if "${TARGET_ARCH}" == "x64"
        ${EnableX64FSRedirection}
        SetRegView 32
    !else
        ${EndIf}
    !endif

    Call PrepareBundledDrivers
    Call RegisterInstalledService

    ; Import the previous user's startup preference after installing service
    ; binaries. The migration CLI also runs during a silent updater install.
    ClearErrors
    ExecWait '"$INSTDIR\QianLiMu.exe" --autostart-migrate' $0
    ${If} ${Errors}
    ${OrIf} $0 != 0
        DetailPrint "QianLiMu will retry auto-start migration on the next launch."
        IfSilent +2
        MessageBox MB_ICONEXCLAMATION|MB_OK "QianLiMu will retry auto-start migration when you next open it."
    ${EndIf}

    ; Write uninstall information
    WriteUninstaller "$INSTDIR\uninstall.exe"

    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "DisplayName" "${PRODUCT_NAME}"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "UninstallString" "$INSTDIR\uninstall.exe"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "DisplayVersion" "${PRODUCT_VERSION}"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "InstallLocation" "$INSTDIR"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "Publisher" "${PRODUCT_PUBLISHER}"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "URLInfoAbout" "${PRODUCT_WEB_SITE}"
    WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "DisplayIcon" "$INSTDIR\QianLiMu.exe"
    WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "NoModify" 1
    WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}" "NoRepair" 1
    WriteRegStr HKCU "Software\${APP_NAME}" "InstallDir" "$INSTDIR"
    Call VerifyUnattendedUpgrade
SectionEnd

Section -AdditionalIcons
    ; Desktop shortcut
    CreateShortCut "$DESKTOP\${PRODUCT_NAME}.lnk" "$INSTDIR\QianLiMu.exe" "" "$INSTDIR\QianLiMu.exe"

    ; Start menu shortcut
    CreateShortCut "$SMPROGRAMS\${PRODUCT_NAME}.lnk" "$INSTDIR\QianLiMu.exe" "" "$INSTDIR\QianLiMu.exe"
SectionEnd

Section "Uninstall"
    ; 检查千里目是否正在运行。
    StrCpy $1 "QianLiMu.exe"
    
    nsProcess::_FindProcess "$1"
    Pop $R0
    ${If} $R0 = 0
        MessageBox MB_ICONQUESTION|MB_YESNO "QianLiMu is running. Do you want to close it and uninstall?" IDYES closeApp IDNO cancelUninstall
    ${Else}
        Goto uninstallApp
    ${EndIf}

closeApp:
    nsProcess::_KillProcess "$1"
    Pop $R0
    Sleep 500
    Goto uninstallApp

cancelUninstall:
    SetDetailsPrint both
    MessageBox MB_ICONEXCLAMATION|MB_OK "Uninstallation has been aborted."
    Abort

uninstallApp:
    ClearErrors
    ExecWait '"$INSTDIR\QianLiMu.exe" --autostart-uninstall' $0
    ${If} ${Errors}
    ${OrIf} $0 != 0
        MessageBox MB_ICONEXCLAMATION|MB_OK "Could not remove QianLiMu auto-start. Remove any remaining QianLiMu Autostart tasks in Task Scheduler."
    ${EndIf}

    ; LogonUI loads this DLL as SYSTEM. Always use the native, protected
    ; system directory even when the user chooses a custom application folder.
    !if "${TARGET_ARCH}" == "x64"
        SetRegView 64
        ${DisableX64FSRedirection}
    !else
        ${IfNot} ${RunningX64}
    !endif
        DeleteRegKey HKLM "${UNLOCK_PROVIDER}"
        DeleteRegKey HKLM "${UNLOCK_COM}"
        Delete /REBOOTOK "$SYSDIR\qianlimu_unlock.dll"
    !if "${TARGET_ARCH}" == "x64"
        ${EnableX64FSRedirection}
        SetRegView 32
    !else
        ${EndIf}
    !endif

    Call un.UnregisterInstalledService
    ${If} $PurgeLocalData == ${BST_CHECKED}
        ClearErrors
        ExecWait '"$INSTDIR\QianLiMu.exe" --purge-local-data' $0
        ${If} ${Errors}
        ${OrIf} $0 != 0
            MessageBox MB_ICONSTOP|MB_OK "未能清除全部 QianLiMu 数据。请关闭占用这些文件的程序，然后重新运行卸载。" /SD IDOK
            SetErrorLevel 1
            Quit
        ${EndIf}
    ${EndIf}
    Call un.RemoveUsbmmiddDriver

    ; Delete main executable and uninstaller
    Delete "$INSTDIR\QianLiMu.exe"
    Delete "$INSTDIR\qianlimu_updater.exe"
    Delete "$INSTDIR\qianlimu_service.exe"
    Delete "$INSTDIR\qianlimu_session_helper.exe"
    Delete "$INSTDIR\qianlimu_privacy_cursor_helper.exe"
    Delete "$INSTDIR\qianlimu_privacy_window.dll"
    Delete "$INSTDIR\uninstall.exe"

    ; Leave the install directory before removing it
    SetOutPath "$TEMP"

    ; Recursively delete installation directory
    RMDir /r "$INSTDIR"

    ; Delete desktop and start menu shortcuts
    Delete "$DESKTOP\${PRODUCT_NAME}.lnk"
    Delete "$SMPROGRAMS\${PRODUCT_NAME}.lnk"
    SetShellVarContext all
    Delete "$SMPROGRAMS\${REPAIR_SHORTCUT}"
    SetShellVarContext current

    ; Delete registry uninstall entry
    DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\${UNINSTALL_REG_KEY}"

    ; Delete remembered install dir
    DeleteRegKey HKCU "Software\${APP_NAME}"
SectionEnd

; ------ Functions ------
!macro PrepareDriver name argument
    DetailPrint "正在准备 ${name}"
    ClearErrors
    ExecWait '"$INSTDIR\QianLiMu.exe" ${argument}' $0
    ${If} ${Errors}
        StrCpy $0 1603
    ${EndIf}
    ${If} $0 = 3010
        DetailPrint "${name} 驱动已安装，等待 Windows 完成设备初始化（3010）。"
        ${If} $DriverSetupResult = 0
            StrCpy $DriverSetupResult 3010
        ${EndIf}
    ${ElseIf} $0 = 3017
        ${If} $DriverSetupResult != 1603
            StrCpy $DriverSetupResult 3017
        ${EndIf}
        DetailPrint "${name} 旧驱动尚未完成卸载，本次已暂缓安装（3017）。"
    ${ElseIf} $0 != 0
        StrCpy $DriverSetupResult 1603
        DetailPrint "${name} 驱动准备失败，错误码 $0。"
        MessageBox MB_ICONEXCLAMATION|MB_OK "${name} 驱动准备失败（错误码 $0）。QianLiMu 将继续安装。可以重新运行安装包重试。" /SD IDOK
    ${Else}
        DetailPrint "${name} 驱动已安装。"
    ${EndIf}
!macroend

Function PrepareBundledDrivers
    StrCpy $DriverSetupResult 0
    !insertmacro PrepareDriver "Amyuni 虚拟显示" "--install-display-driver"
    !insertmacro PrepareDriver "VB-CABLE" "--install-audio-driver"
FunctionEnd

Function .onInstSuccess
    ; Released CrossDesk updaters require zero after a successful app upgrade.
    ${If} $UpdateMode = 0
        IfSilent 0 +2
        SetErrorLevel $DriverSetupResult
    ${EndIf}
FunctionEnd

Function un.DataPage
    !insertmacro MUI_HEADER_TEXT "卸载千里目远程桌面" "默认保留本地数据，供重新安装时使用。"
    nsDialogs::Create 1018
    Pop $0
    ${If} $0 == error
        Abort
    ${EndIf}
    ${NSD_CreateCheckbox} 0 4u 100% 14u "同时删除 QianLiMu 本地数据"
    Pop $PurgeCheckbox
    ${NSD_CreateLabel} 12u 23u 94% 42u "删除本机设备 ID、保存的密码、可信设备、当前用户的设置和连接记录，以及应用和服务日志。删除后无法恢复。"
    Pop $0
    nsDialogs::Show
FunctionEnd

Function un.LeaveDataPage
    ${NSD_GetState} $PurgeCheckbox $PurgeLocalData
FunctionEnd

Function LaunchApp
    ${If} $UpdateMode = 1
        Return
    ${EndIf}
    Exec "$INSTDIR\QianLiMu.exe"
FunctionEnd

Function .onInstFailed
    SetErrorLevel $InstallFailureCode
FunctionEnd

Function StopInstalledService
    IfFileExists "$INSTDIR\QianLiMu.exe" 0 stop_with_sc
    IfFileExists "$INSTDIR\qianlimu_service.exe" 0 stop_with_sc

    DetailPrint "Stopping existing QianLiMu service"
    ClearErrors
    ExecWait '"$INSTDIR\QianLiMu.exe" --service-stop' $0
    ${IfNot} ${Errors}
    ${AndIf} $0 = 0
        Return
    ${EndIf}

stop_with_sc:
    DetailPrint "Stopping existing QianLiMu service via Service Control Manager"
    ClearErrors
    ExecWait '"$SYSDIR\sc.exe" stop ${PRODUCT_SERVICE_NAME}' $0
    ${If} ${Errors}
        StrCpy $0 -1
    ${EndIf}
    ${If} $0 != 0
    ${AndIf} $0 != 1060
    ${AndIf} $0 != 1062
        MessageBox MB_ICONSTOP|MB_OK "Failed to stop the existing QianLiMu service. The installation will be aborted." /SD IDOK
        Abort
    ${EndIf}
    Sleep 1500
FunctionEnd

Function RegisterInstalledService
    IfFileExists "$INSTDIR\QianLiMu.exe" 0 missing_service_binary
    IfFileExists "$INSTDIR\qianlimu_service.exe" 0 missing_service_binary
    IfFileExists "$INSTDIR\qianlimu_session_helper.exe" 0 missing_service_binary

    DetailPrint "Registering QianLiMu service"
    ClearErrors
    ExecWait '"$INSTDIR\QianLiMu.exe" --service-install' $0
    ${If} ${Errors}
    ${OrIf} $0 != 0
        DetailPrint "Failed to register the QianLiMu service."
        ${If} $UnattendedBeforeInstall = 1
            Call FailUnattendedUpgrade
        ${EndIf}
        MessageBox MB_ICONSTOP|MB_OK "Failed to register the QianLiMu service. The installation will be aborted." /SD IDOK
        Abort
    ${EndIf}

    DetailPrint "QianLiMu service registered"
    Return

missing_service_binary:
    MessageBox MB_ICONSTOP|MB_OK "QianLiMu service files are missing from the installer package. The installation will be aborted." /SD IDOK
    Abort
FunctionEnd

Function FailUnattendedUpgrade
    DetailPrint "服务升级未完成。请从开始菜单打开“千里目 服务修复”，或双击 $INSTDIR\${REPAIR_FILENAME}。"
    MessageBox MB_ICONSTOP|MB_OK "服务升级未完成。请从开始菜单打开“千里目 服务修复”，并允许管理员授权。也可以双击以下文件：$\r$\n$INSTDIR\${REPAIR_FILENAME}" /SD IDOK
    StrCpy $InstallFailureCode 42
    SetErrorLevel 42
    Abort
FunctionEnd

Function VerifyUnattendedUpgrade
    ; Migration can enable a legacy installation. An existing opt-in must also
    ; be verified if the migration unexpectedly lost that preference.
    ${If} ${RunningX64}
        SetRegView 64
    ${EndIf}
    ReadRegDWORD $1 HKLM "Software\QianLiMu\Unattended" "Enabled"
    SetRegView 32
    ${If} $1 = 1
    ${OrIf} $UnattendedBeforeInstall = 1
        ClearErrors
        ExecWait '"$INSTDIR\QianLiMu.exe" --service-start' $0
        ${IfNot} ${Errors}
        ${AndIf} $0 = 0
            nsExec::ExecToLog '"$INSTDIR\qianlimu_service.exe" --verify-upgrade "${SERVICE_BUILD_ID}"'
            Pop $0
            StrCmp $0 "0" verified_upgrade
        ${EndIf}
        Call FailUnattendedUpgrade
    ${EndIf}
verified_upgrade:
FunctionEnd

Function un.UnregisterInstalledService
    ; Also disarm unattended startup when removal must fall back to sc.exe.
    ${If} ${RunningX64}
        SetRegView 64
    ${EndIf}
    DeleteRegKey HKLM "Software\QianLiMu\Unattended"
    SetRegView 32
    IfFileExists "$INSTDIR\QianLiMu.exe" 0 unregister_with_sc

    DetailPrint "Stopping QianLiMu service"
    ExecWait '"$INSTDIR\QianLiMu.exe" --service-stop' $0
    ${If} $0 = 0
        DetailPrint "Removing QianLiMu service"
        ExecWait '"$INSTDIR\QianLiMu.exe" --service-uninstall' $0
        ${If} $0 = 0
            Return
        ${EndIf}
    ${EndIf}

unregister_with_sc:
    DetailPrint "Removing QianLiMu service via Service Control Manager"
    ExecWait '"$SYSDIR\sc.exe" stop ${PRODUCT_SERVICE_NAME}' $0
    ${If} $0 != 0
    ${AndIf} $0 != 1060
    ${AndIf} $0 != 1062
        MessageBox MB_ICONSTOP|MB_OK "Failed to stop the QianLiMu service. Uninstall will be aborted."
        Abort
    ${EndIf}
    Sleep 1500

    ExecWait '"$SYSDIR\sc.exe" delete ${PRODUCT_SERVICE_NAME}' $0
    ${If} $0 != 0
    ${AndIf} $0 != 1060
        MessageBox MB_ICONSTOP|MB_OK "Failed to remove the QianLiMu service. Uninstall will be aborted."
        Abort
    ${EndIf}
FunctionEnd

; 安装器和首次无界面启动共用千里目注册表项中的驱动安装标记。
; 仅处理本程序安装的驱动，保留原有驱动。
; The native driver installer resolves usbmmIdd.dll relative to the working
; directory, so run it from the driver folder. Failures are logged, not fatal:
; the driver can still be removed from Device Manager.
Function un.RemoveUsbmmiddDriver
    ${If} ${RunningX64}
        StrCpy $3 "$INSTDIR\usbmmidd_v2\deviceinstaller64.exe"
        SetRegView 64
    ${Else}
        StrCpy $3 "$INSTDIR\usbmmidd_v2\deviceinstaller.exe"
    ${EndIf}
    ClearErrors
    ReadRegDWORD $0 HKLM "Software\${APP_NAME}" "UsbmmiddDriverInstalled"
    ${If} ${Errors}
        Goto done
    ${EndIf}

    ; 1 表示由千里目安装，2 表示已尝试移除或等待移除。
    ; A device with the same hardware ID may have been installed since the
    ; last uninstall. A pending marker permits only a read-only query.
    ${If} $0 == 1
        ; Record the attempt first so interruption cannot authorize another removal.
        ClearErrors
        WriteRegDWORD HKLM "Software\${APP_NAME}" "UsbmmiddDriverInstalled" 2
        ${If} ${Errors}
            DetailPrint "Could not record pending usbmmidd removal; leaving the driver untouched"
            Goto done
        ${EndIf}
    ${ElseIf} $0 != 2
        Goto done
    ${EndIf}

    IfFileExists "$3" 0 done
    SetOutPath "$INSTDIR\usbmmidd_v2"
    ${If} $0 == 2
        Goto confirm_absence
    ${EndIf}

    DetailPrint "Removing the usbmmidd virtual display driver installed by QianLiMu"
    ; Unplug every virtual monitor first (the driver allows up to four).
    StrCpy $1 0
unplug_loop:
    nsExec::ExecToLog '"$3" enableidd 0'
    Pop $2
    IntOp $1 $1 + 1
    ${If} $2 = 0
    ${AndIf} $1 < 4
        Goto unplug_loop
    ${EndIf}
    nsExec::ExecToLog '"$3" stop usbmmidd'
    Pop $2
    nsExec::ExecToLog '"$3" remove usbmmidd'
    Pop $2
    ${If} $2 = 1
        DetailPrint "usbmmidd driver removal requires a restart; keeping its installation marker"
        Goto leave_driver_dir
    ${ElseIf} $2 != 0
        DetailPrint "usbmmidd driver removal returned $2; keeping its installation marker. Remove 'USB Mobile Monitor Virtual Display' from Device Manager if it remains"
        Goto leave_driver_dir
    ${EndIf}

confirm_absence:
    ; DevCon may return zero even when a per-device removal failed. Check all
    ; devices (including non-present ones) and require the bundled tool's exact
    ; absence message; errors, unknown or truncated output must keep ownership.
    nsExec::ExecToStack '"$3" findall usbmmidd'
    Pop $2
    Pop $4
    ${If} $2 != 0
    ${OrIf} $4 S!= "No matching devices found.$\r$\n"
        DetailPrint "Could not confirm usbmmidd removal (query returned $2); keeping its installation marker"
        DetailPrint "$4"
        Goto leave_driver_dir
    ${EndIf}

    DeleteRegValue HKLM "Software\${APP_NAME}" "UsbmmiddDriverInstalled"
    DeleteRegKey /ifempty HKLM "Software\${APP_NAME}"

leave_driver_dir:
    SetOutPath "$TEMP"
done:
    SetRegView 32
FunctionEnd
