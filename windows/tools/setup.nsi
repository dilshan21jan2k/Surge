; The installer. makensis -DVERSION=1.0.0 -DFROM=folder -DOUT=file -DICON=surge.ico -DSIDE=side.bmp setup.nsi
Unicode true
ManifestDPIAware true
ManifestSupportedOS Win10
SetCompressor /SOLID lzma
SetCompressorDictSize 64
RequestExecutionLevel user
!include MUI2.nsh
!include WinVer.nsh
!include x64.nsh
!include LogicLib.nsh
!include FileFunc.nsh

Name "Surge"
OutFile "${OUT}"
; Only for this user: no administrator is needed.
InstallDir "$LOCALAPPDATA\Programs\Surge"
VIProductVersion "${VERSION}.0"
VIAddVersionKey ProductName "Surge"
VIAddVersionKey FileDescription "Installs Surge"
VIAddVersionKey FileVersion "${VERSION}"
VIAddVersionKey ProductVersion "${VERSION}"
VIAddVersionKey LegalCopyright " "

!define GONE "Software\Microsoft\Windows\CurrentVersion\Uninstall\Surge"
!define MUI_ICON "${ICON}"
!define MUI_UNICON "${ICON}"
!define MUI_WELCOMEFINISHPAGE_BITMAP "${SIDE}"
!define MUI_UNWELCOMEFINISHPAGE_BITMAP "${SIDE}"
BrandingText "Surge ${VERSION}"
!define MUI_ABORTWARNING
!define MUI_ABORTWARNING_TEXT "Stop installing Surge?"
!define MUI_WELCOMEPAGE_TITLE "Install Surge ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT "Fast downloads, torrents, and videos and music from links.$\r$\n$\r$\nSurge is installed for you only. If it is installed already, this updates it: your downloads and settings stay, and what was running goes on afterwards.$\r$\n$\r$\nClick Install to start."
!define MUI_FINISHPAGE_TITLE "Surge is installed"
!define MUI_FINISHPAGE_TEXT "You find it in the Start menu."
!define MUI_FINISHPAGE_RUN "$INSTDIR\Surge.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Open Surge"
!define MUI_FINISHPAGE_SHOWREADME
!define MUI_FINISHPAGE_SHOWREADME_TEXT "Put Surge on the desktop"
!define MUI_FINISHPAGE_SHOWREADME_FUNCTION OnDesktop
!define MUI_FINISHPAGE_SHOWREADME_NOTCHECKED
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Function OnDesktop
  CreateShortcut "$DESKTOP\Surge.lnk" "$INSTDIR\Surge.exe"
FunctionEnd

; Surge started this to update itself (/S /UPDATE): nothing is asked, and Surge is opened again.
Var Update

Function .onInstSuccess
  ${If} $Update == 1
    Exec '"$INSTDIR\Surge.exe" --updated'
  ${EndIf}
FunctionEnd

; It didn't work without questions, so now with them. The user sees what is wrong and can try again.
Function .onInstFailed
  ${If} $Update == 1
    Exec '"$EXEPATH"'
  ${EndIf}
FunctionEnd

Function .onInit
  StrCpy $Update 0
  ${GetParameters} $0
  ClearErrors
  ${GetOptions} $0 "/UPDATE" $1
  ${IfNot} ${Errors}
    StrCpy $Update 1
  ${EndIf}
  ClearErrors
  ${IfNot} ${AtLeastWin10}
  ${OrIfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Surge needs Windows 10 or 11, 64-bit." /SD IDOK
    Abort
  ${EndIf}
FunctionEnd

; Surge saves everything and ends. What was running goes on the next time it is opened.
!macro CLOSE_SURGE UN
Function ${UN}CloseSurge
  ${IfNot} ${FileExists} "$INSTDIR\Surge.exe"
    Return
  ${EndIf}
  again:
  DetailPrint "Closing Surge"
  ClearErrors
  ExecWait '"$INSTDIR\Surge.exe" --quit' $0
  ${If} ${Errors}
  ${OrIf} $0 <> 0
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Surge is still open. Please close it, then try again." /SD IDCANCEL IDRETRY again
    Abort "Surge is still open."
  ${EndIf}
FunctionEnd
!macroend
!insertmacro CLOSE_SURGE ""
!insertmacro CLOSE_SURGE "un."

Section
  Call CloseSurge
  ; Only what an earlier Surge put there.
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\native"
  RMDir /r "$INSTDIR\tools"
  SetOutPath "$INSTDIR"
  ClearErrors
  File /r "${FROM}/*"
  IfErrors 0 +2
    Abort "Some files could not be written. Please restart the computer and try again."
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Surge.lnk" "$INSTDIR\Surge.exe"
  WriteRegStr HKCU "${GONE}" DisplayName "Surge"
  WriteRegStr HKCU "${GONE}" DisplayVersion "${VERSION}"
  WriteRegStr HKCU "${GONE}" DisplayIcon "$INSTDIR\Surge.exe"
  WriteRegStr HKCU "${GONE}" InstallLocation "$INSTDIR"
  WriteRegStr HKCU "${GONE}" UninstallString '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "${GONE}" QuietUninstallString '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKCU "${GONE}" NoModify 1
  WriteRegDWORD HKCU "${GONE}" NoRepair 1
  SectionGetSize 0 $0
  WriteRegDWORD HKCU "${GONE}" EstimatedSize $0
SectionEnd

Section "Uninstall"
  Call un.CloseSurge
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\native"
  RMDir /r "$INSTDIR\tools"
  Delete "$INSTDIR\Surge.exe"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\Surge.lnk"
  Delete "$DESKTOP\Surge.lnk"

  ; What platform/Links.kt wrote.
  DeleteRegKey HKCU "Software\Classes\Surge.Magnet"
  DeleteRegKey HKCU "Software\Classes\Surge.Torrent"
  DeleteRegKey HKCU "Software\Surge\Capabilities"
  DeleteRegKey /ifempty HKCU "Software\Surge"
  DeleteRegValue HKCU "Software\RegisteredApplications" "Surge"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "Surge"
  DeleteRegValue HKCU "Software\Classes\.torrent\OpenWithProgids" "Surge.Torrent"
  ReadRegStr $0 HKCU "Software\Classes\.torrent" ""
  StrCmp $0 "Surge.Torrent" 0 +2
    DeleteRegValue HKCU "Software\Classes\.torrent" ""
  ReadRegStr $0 HKCU "Software\Classes\magnet\shell\open\command" ""
  StrCmp $0 '"$INSTDIR\Surge.exe" "%1"' 0 +2
    DeleteRegKey HKCU "Software\Classes\magnet"
  DeleteRegKey HKCU "${GONE}"
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
  nsExec::Exec 'schtasks.exe /Delete /F /TN "Surge scheduled start"'
  Pop $0

  ; The files that were downloaded are never touched.
  MessageBox MB_YESNO|MB_ICONQUESTION|MB_DEFBUTTON2 "Also delete Surge's list of downloads and its settings?$\r$\n$\r$\nThe files you downloaded stay either way. With No, everything is there again if you install Surge later." /SD IDNO IDNO keep
    RMDir /r "$LOCALAPPDATA\Surge\data"
    RMDir /r "$LOCALAPPDATA\Surge\cache"
    RMDir "$LOCALAPPDATA\Surge"
  keep:
SectionEnd
